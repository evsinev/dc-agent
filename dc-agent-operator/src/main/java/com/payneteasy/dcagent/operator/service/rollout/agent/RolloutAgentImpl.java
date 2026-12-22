package com.payneteasy.dcagent.operator.service.rollout.agent;

import com.payneteasy.dcagent.core.config.model.TaskType;
import com.payneteasy.dcagent.core.remote.agent.controlplane.messages.ServiceActionRequest;
import com.payneteasy.dcagent.core.remote.agent.controlplane.messages.ServiceViewRequest;
import com.payneteasy.dcagent.core.remote.agent.controlplane.messages.ServiceViewResponse;
import com.payneteasy.dcagent.core.remote.agent.controlplane.model.ServiceActionType;
import com.payneteasy.dcagent.core.remote.agent.controlplane.model.ServiceStatus;
import com.payneteasy.dcagent.core.remote.agent.controlplane.model.SuperviseState;
import com.payneteasy.dcagent.core.task.send.ISendTaskService;
import com.payneteasy.dcagent.core.task.send.SendTaskParam;
import com.payneteasy.dcagent.core.task.send.SendTaskResult;
import com.payneteasy.dcagent.operator.service.checktext.CheckReport;
import com.payneteasy.dcagent.operator.service.checktext.CheckTextParser;
import com.payneteasy.dcagent.operator.service.config.IOperatorConfigService;
import com.payneteasy.dcagent.operator.service.config.model.TAgentHost;
import com.payneteasy.dcagent.operator.service.error.ReadableException;
import com.payneteasy.dcagent.operator.service.rollout.resolve.AppTarget;
import com.payneteasy.dcagent.operator.service.rollout.resolve.HostLookup;
import com.payneteasy.dcagent.operator.service.rollout.resolve.ServiceAddress;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Objects;
import java.util.function.Function;

public class RolloutAgentImpl implements IRolloutAgent {

    private static final int MAX_ERROR_TEXT = 2000;

    private final ISendTaskService       sendTaskService;
    private final IOperatorConfigService configService;
    private final HostLookup             hosts;
    private final CheckTextParser        checkTextParser = new CheckTextParser();

    public RolloutAgentImpl(ISendTaskService aSendTaskService, IOperatorConfigService aConfigService) {
        sendTaskService = aSendTaskService;
        configService   = aConfigService;
        hosts           = new HostLookup(aConfigService);
    }

    @Override
    public CheckReport check(AppTarget aTarget) {
        return checkTextParser.parse(send(aTarget, TaskType.DOCKER_CHECK));
    }

    @Override
    public void push(AppTarget aTarget) {
        send(aTarget, TaskType.DOCKER_PUSH);
    }

    private String send(AppTarget aTarget, TaskType aType) {
        return call(aTarget.address(), agent -> {
            SendTaskResult result = sendTaskService.sendTask(SendTaskParam.builder()
                    .taskName     ( aTarget.taskName()        )
                    .agentBaseUrl ( agent.getUrl()            )
                    .taskBytes    ( aTarget.archive().bytes() )
                    .taskType     ( aType                     )
                    .accessToken  ( agent.getToken()          )
                    .build());
            if (result.getStatusCode() != 200) {
                throw new RolloutAgentException(aTarget.host() + " answered " + result.getStatusCode() + " to " + aType + ": "
                        + shorten(withoutTokens(result.getText(), agent)));
            }
            return withoutTokens(result.getText(), agent);
        });
    }

    @Override
    public ServiceSnapshot view(ServiceAddress aService) {
        return call(aService, agent -> {
            ServiceViewResponse response = configService.agentClient(agent).viewService(ServiceViewRequest.builder()
                    .serviceName(aService.serviceName())
                    .build());
            ServiceStatus status = response.getServiceInfo() == null ? null : response.getServiceInfo().getStatus();
            if (status == null) {
                throw new RolloutAgentException(aService.host() + " did not tell the status of " + aService.serviceName());
            }
            return new ServiceSnapshot(
                      status.getState()
                    , status.getError()
                    , status.getSuperviseState() == SuperviseState.SUPERVISE_RUNNING
                    , status.getPid()
                    , status.getWhen() == null ? 0 : status.getWhen().getTime()
                    // it stays in the history of runs
                    , withoutTokens(response.getLastLogLines(), agent)
            );
        });
    }

    @Override
    public void signal(ServiceAddress aService, ServiceActionType aAction) {
        call(aService, agent -> configService.agentClient(agent).sendAction(ServiceActionRequest.builder()
                .serviceName(aService.serviceName())
                .serviceAction(aAction)
                .build()));
    }

    /**
     * The config is read once per call: tokens may be new, but the address must be the one the user
     * has seen, and the call goes exactly there.
     */
    private <T> T call(ServiceAddress aService, Function<TAgentHost, T> aCall) {
        TAgentHost agent = agent(aService.host());
        if (!Objects.equals(agent.getUrl(), aService.agentUrl())) {
            throw new RolloutAgentException("The address of '" + aService.host() + "' has changed in the operator config; a new preview is needed");
        }
        try {
            return aCall.apply(agent);
        } catch (RolloutAgentException e) {
            throw e;
        } catch (RuntimeException e) {
            String cause   = e.getCause() == null ? "" : " (" + e.getCause().getMessage() + ")";
            String message = aService.host() + ": " + shorten(withoutTokens(e.getMessage() + cause, agent));
            // the cause gets into the log with its own message
            String trace   = stackTrace(e);
            throw trace.equals(withoutTokens(trace, agent)) ? new RolloutAgentException(message, e) : new RolloutAgentException(message);
        }
    }

    private TAgentHost agent(String aHost) {
        try {
            return hosts.apply(aHost).orElseThrow(() -> new RolloutAgentException("The host '" + aHost + "' is not in the operator config any more"));
        } catch (ReadableException e) {
            throw new RolloutAgentException(e.getMessage(), e);
        }
    }

    private static String stackTrace(Throwable aError) {
        StringWriter text = new StringWriter();
        aError.printStackTrace(new PrintWriter(text));
        return text.toString();
    }

    /** An HTTP client may quote a header it does not like. */
    private static String withoutTokens(String aText, TAgentHost aAgent) {
        String text = aText == null ? "" : aText;
        for (String token : new String[]{aAgent.getToken(), aAgent.getCpToken(), aAgent.getAppStatusToken()}) {
            if (token != null && !token.isBlank()) {
                text = text.replace(token, "***").replace(token.strip(), "***");
            }
        }
        return text;
    }

    private static String shorten(String aText) {
        String text = aText == null ? "" : aText.strip();
        return text.length() <= MAX_ERROR_TEXT ? text : text.substring(0, MAX_ERROR_TEXT) + "…";
    }
}
