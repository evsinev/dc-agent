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
import com.payneteasy.dcagent.operator.service.rollout.manual.ManualChanges;
import com.payneteasy.dcagent.operator.service.rollout.resolve.AppTarget;
import com.payneteasy.dcagent.operator.service.rollout.resolve.TaskArchive;
import com.payneteasy.dcagent.operator.service.taskcreate.ITaskCreateService;
import com.payneteasy.mini.core.error.exception.ApiErrorException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.Optional;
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
    private final CheckTextParser        checkTextParser = new CheckTextParser();

    public AppViewServiceImpl(ISendTaskService sendTaskService, IOperatorConfigService configService, IAppService appService, ITaskCreateService taskCreateService, ManualChanges manualChanges) {
        this.sendTaskService   = sendTaskService;
        this.configService     = configService;
        this.appService        = appService;
        this.taskCreateService = taskCreateService;
        this.manualChanges     = manualChanges;
    }

    @Override
    public AppViewResult viewApp(AppViewRequest aRequest) {
        return performAction(aRequest.getAppName(), TaskType.DOCKER_CHECK);
    }

    @Override
    public AppViewResult pushApp(AppPushRequest aRequest) {
        return performAction(aRequest.getAppName(), TaskType.DOCKER_PUSH);
    }


    private AppViewResult performAction(String aAppName, TaskType aTaskType) {
        TApp app = appService.getApp(aAppName);

        String         taskName = app.getTaskName();
        SendTaskResult checkTaskResult;
        try(TempFile taskFile = taskCreateService.createTaskZipFile(taskName)) {
            checkTaskResult = runTask(aAppName, app, readAllBytes(taskFile.getFile().toPath()), aTaskType);
        } catch (UnreadableTaskFilesException e) {
            // shown like a failed agent call: red text in the app view, ERROR in the app list
            LOG.error("Cannot pack task {}", taskName, e);
            checkTaskResult = SendTaskResult.builder()
                    .statusCode(-400)
                    .text(e.getMessage())
                    .build();
        } catch (IOException e) {
            throw problem(DcProblem.CANNOT_CREATE_TASK_ZIP_FILE)
                    .exception(e);
        }

        return AppViewResult.builder()
                .appName        ( aAppName)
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
            Optional<TaskArchive> archive = readArchive(aAppName, aTask);
            return archive.isPresent()
                    ? manualChanges.push(new AppTarget(aAppName, aApp.getTaskName(), aApp.getTaskHost(), agent.getUrl(), archive.get()), send)
                    : send.get();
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

    /** The agent has the last word about a task the operator cannot read: it is sent as before. */
    private static Optional<TaskArchive> readArchive(String aAppName, byte[] aTask) {
        try {
            return Optional.of(TaskArchive.read(aTask));
        } catch (RuntimeException e) {
            LOG.warn("Cannot tell the service of {}, pushing without a mark", aAppName, e);
            return Optional.empty();
        }
    }

    @Override
    public AppStatusResponse getAppStatus(AppViewRequest aRequest) {
        try {
            AppViewResult result = performAction(aRequest.getAppName(), TaskType.DOCKER_CHECK);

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
