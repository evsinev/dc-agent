package com.payneteasy.dcagent.operator.service.appview.impl;

import com.payneteasy.dcagent.core.config.model.TaskType;
import com.payneteasy.dcagent.core.exception.DcProblem;
import com.payneteasy.dcagent.core.modules.zipachive.TempFile;
import com.payneteasy.dcagent.core.task.send.ISendTaskService;
import com.payneteasy.dcagent.core.task.send.SendTaskParam;
import com.payneteasy.dcagent.core.task.send.SendTaskResult;
import com.payneteasy.dcagent.core.util.zip.UnreadableTaskFilesException;
import com.payneteasy.dcagent.operator.service.app.IAppService;
import com.payneteasy.dcagent.operator.service.app.model.TApp;
import com.payneteasy.dcagent.operator.service.appview.IAppViewService;
import com.payneteasy.dcagent.operator.service.appview.messages.AppPushRequest;
import com.payneteasy.dcagent.operator.service.appview.messages.AppStatusResponse;
import com.payneteasy.dcagent.operator.service.appview.messages.AppViewRequest;
import com.payneteasy.dcagent.operator.service.appview.model.AppStatusType;
import com.payneteasy.dcagent.operator.service.appview.model.AppViewResult;
import com.payneteasy.dcagent.operator.service.checktext.CheckTextParser;
import com.payneteasy.dcagent.operator.service.config.IOperatorConfigService;
import com.payneteasy.dcagent.operator.service.config.model.TAgentHost;
import com.payneteasy.dcagent.operator.service.gate.OperatorGate;
import com.payneteasy.dcagent.operator.service.rollout.manual.ManualChanges;
import com.payneteasy.dcagent.operator.service.rollout.resolve.AppTarget;
import com.payneteasy.dcagent.operator.service.rollout.resolve.TaskArchive;
import com.payneteasy.dcagent.operator.service.taskcreate.ITaskCreateService;
import com.payneteasy.mini.core.error.exception.ApiErrorException;
import lombok.Value;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.function.Supplier;

import static com.payneteasy.dcagent.core.exception.HttpProblemBuilder.problem;
import static com.payneteasy.jetty.util.Strings.isEmpty;
import static java.nio.file.Files.readAllBytes;

public class AppViewServiceImpl implements IAppViewService {

    private static final Logger LOG = LoggerFactory.getLogger( AppViewServiceImpl.class );

    private final ISendTaskService       sendTaskService;
    private final IOperatorConfigService configService;
    private final IAppService            appService;
    private final ITaskCreateService     taskCreateService;
    private final ManualChanges          manualChanges;
    private final OperatorGate           gate;
    private final CheckTextParser        checkTextParser = new CheckTextParser();

    public AppViewServiceImpl(ISendTaskService sendTaskService, IOperatorConfigService configService, IAppService appService, ITaskCreateService taskCreateService, ManualChanges manualChanges, OperatorGate gate) {
        this.sendTaskService   = sendTaskService;
        this.configService     = configService;
        this.appService        = appService;
        this.taskCreateService = taskCreateService;
        this.manualChanges     = manualChanges;
        this.gate              = gate;
    }

    @Override
    public AppViewResult viewApp(AppViewRequest aRequest) {
        return send(pack(aRequest.getAppName()), TaskType.DOCKER_CHECK);
    }

    @Override
    public AppViewResult pushApp(AppPushRequest aRequest) {
        // the address and the files are of one commit: a pull waits until both are read
        PackedApp packed = gate.readRepository(() -> pack(aRequest.getAppName()));
        return send(packed, TaskType.DOCKER_PUSH);
    }


    @Value
    private static class PackedApp {
        String appName;
        TApp   app;
        byte[] task;
        /** Why there are no files to send, or null. */
        String problem;
    }

    private PackedApp pack(String aAppName) {
        TApp app = appService.getApp(aAppName);
        try (TempFile taskFile = taskCreateService.createTaskZipFile(app.getTaskName())) {
            return new PackedApp(aAppName, app, readAllBytes(taskFile.getFile().toPath()), null);
        } catch (UnreadableTaskFilesException e) {
            // shown like a failed agent call: red text in the app view, ERROR in the app list
            LOG.error("Cannot pack task {}", app.getTaskName(), e);
            return new PackedApp(aAppName, app, null, e.getMessage());
        } catch (IOException e) {
            throw problem(DcProblem.CANNOT_CREATE_TASK_ZIP_FILE)
                    .exception(e);
        }
    }

    private AppViewResult send(PackedApp aPacked, TaskType aTaskType) {
        TApp           app             = aPacked.getApp();
        String         taskName        = app.getTaskName();
        SendTaskResult checkTaskResult = aPacked.getProblem() == null
                ? runTask(aPacked.getAppName(), app, aPacked.getTask(), aTaskType)
                : SendTaskResult.builder().statusCode(-400).text(aPacked.getProblem()).build();

        return AppViewResult.builder()
                .appName        ( aPacked.getAppName())
                .taskCheckText  ( checkTaskResult.getText())
                .taskCheckColor ( checkTaskResult.getStatusCode() == 200 ? "black" : "red-600")
                .taskName       ( taskName)
                .taskType       ( app.getTaskType())
                .taskHost       ( app.getTaskHost())
                .agentUrl       ( configService.findAgentHost(app.getTaskHost()).orElse(TAgentHost.builder().url("no agent url").build()).getUrl())
                .build();
    }

    private SendTaskResult runTask(String aAppName, TApp aApp, byte[] aTask, TaskType aTaskType) {
        try {
            TAgentHost               agent = configService.findAgentHost(aApp.getTaskHost()).orElseThrow(() -> new IllegalArgumentException("No config for host " + aApp.getTaskHost()));
            Supplier<SendTaskResult> send  = () -> sendTaskService.sendTask(SendTaskParam.builder()
                    .taskName       ( aApp.getTaskName() )
                    .agentBaseUrl   ( agent.getUrl()     )
                    .taskBytes      ( aTask              )
                    .taskType       ( aTaskType          )
                    .accessToken    ( agent.getToken()   )
                    .build());

            if (aTaskType != TaskType.DOCKER_PUSH) {
                return send.get();
            }
            TaskArchive archive = TaskArchive.readForAnyAgent(aTask);
            return manualChanges.push(new AppTarget(aAppName, aApp.getTaskName(), aApp.getTaskHost(), agent.getUrl(), archive), send);
        } catch (ApiErrorException e) {
            // a rollout works with the service: the answer is 409, nothing was sent
            throw e;
        } catch (Exception e) {
            LOG.error("Cannot check task {}", aApp.getTaskName(), e);
            return SendTaskResult.builder()
                    .statusCode(-500)
                    .text(e.getMessage())
                    .build();
        }
    }

    @Override
    public AppStatusResponse getAppStatus(AppViewRequest aRequest) {
        try {
            AppViewResult result = viewApp(aRequest);

            if (!"black".equals(result.getTaskCheckColor())) {
                return AppStatusResponse.builder()
                        .status(AppStatusType.ERROR)
                        .errorMessage(trimLeft(result.getTaskCheckText(), 30))
                        .build();
            }

            // some lines are printed on every check: only an operation, or a line nobody knows, is a drift
            if (!checkTextParser.parse(result.getTaskCheckText()).isClean()) {
                return AppStatusResponse.builder()
                        .status(AppStatusType.DRIFT)
                        .errorMessage("Drift")
                        .build();
            }

            return AppStatusResponse.builder()
                    .status(AppStatusType.OK)
                    .build();

        } catch (Exception e) {
            LOG.error("Cannot get app status", e);
            return AppStatusResponse.builder()
                    .status(AppStatusType.ERROR)
                    .errorMessage(trimLeft(e.getMessage(), 30))
                    .build();
        }
    }

    private String trimLeft(String aText, int aMaxLength) {
        if (isEmpty(aText)) {
            return aText;
        }

        if (aText.length() > aMaxLength) {
            return aText.substring(0, aMaxLength);
        }

        return aText;
    }
}
