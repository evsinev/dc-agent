package com.payneteasy.dcagent.operator;

import com.payneteasy.dcagent.core.remote.agent.appstatus.AgentAppStatusClientFactory;
import com.payneteasy.dcagent.core.remote.agent.controlplane.client.DcAgentControlPlaneClientFactory;
import com.payneteasy.dcagent.core.task.send.ISendTaskService;
import com.payneteasy.dcagent.core.task.send.impl.SendTaskServiceImpl;
import com.payneteasy.dcagent.operator.service.agent.IAgentService;
import com.payneteasy.dcagent.operator.service.agent.impl.AgentServiceImpl;
import com.payneteasy.dcagent.operator.service.app.IAppService;
import com.payneteasy.dcagent.operator.service.app.impl.AppServiceImpl;
import com.payneteasy.dcagent.operator.service.command.ICommandService;
import com.payneteasy.dcagent.operator.service.command.impl.CommandServiceImpl;
import com.payneteasy.dcagent.operator.service.appview.IAppViewService;
import com.payneteasy.dcagent.operator.service.appview.impl.AppViewServiceImpl;
import com.payneteasy.dcagent.operator.service.backup.AgentConfigBackupService;
import com.payneteasy.dcagent.operator.service.config.IOperatorConfigService;
import com.payneteasy.dcagent.operator.service.config.impl.OperatorConfigServiceImpl;
import com.payneteasy.dcagent.operator.service.gate.OperatorGate;
import com.payneteasy.dcagent.operator.service.git.IGitService;
import com.payneteasy.dcagent.operator.service.git.impl.GatedGitService;
import com.payneteasy.dcagent.operator.service.git.impl.GitServiceImpl;
import com.payneteasy.dcagent.operator.service.git.impl.RepoInspector;
import com.payneteasy.dcagent.operator.service.info.IInfoService;
import com.payneteasy.dcagent.operator.service.info.impl.InfoServiceImpl;
import com.payneteasy.dcagent.operator.service.rollout.IRolloutService;
import com.payneteasy.dcagent.operator.service.rollout.agent.IRolloutAgent;
import com.payneteasy.dcagent.operator.service.rollout.agent.RolloutAgentImpl;
import com.payneteasy.dcagent.operator.service.rollout.agent.RolloutClock;
import com.payneteasy.dcagent.operator.service.rollout.files.RolloutFiles;
import com.payneteasy.dcagent.operator.service.rollout.impl.RolloutServiceImpl;
import com.payneteasy.dcagent.operator.service.rollout.manual.ManualChanges;
import com.payneteasy.dcagent.operator.service.rollout.mark.ServiceMarkStore;
import com.payneteasy.dcagent.operator.service.rollout.preview.AgentCalls;
import com.payneteasy.dcagent.operator.service.rollout.resolve.HostLookup;
import com.payneteasy.dcagent.operator.service.rollout.resolve.RolloutResolver;
import com.payneteasy.dcagent.operator.service.rollout.run.RolloutRuns;
import com.payneteasy.dcagent.operator.service.rollout.run.RunStore;
import com.payneteasy.dcagent.operator.service.rollout.validate.RolloutValidator;
import com.payneteasy.dcagent.operator.service.services.ITraitService;
import com.payneteasy.dcagent.operator.service.services.impl.ListServicesDelegate;
import com.payneteasy.dcagent.operator.service.services.impl.SendActionServiceDelegate;
import com.payneteasy.dcagent.operator.service.services.impl.TraitServiceImpl;
import com.payneteasy.dcagent.operator.service.services.impl.ViewServiceDelegate;
import com.payneteasy.dcagent.operator.service.taskcreate.ITaskCreateService;
import com.payneteasy.dcagent.operator.service.taskcreate.impl.TaskCreateServiceImpl;
import com.payneteasy.http.client.impl.HttpClientImpl;
import com.payneteasy.mini.core.context.IServiceContext;
import com.payneteasy.mini.core.context.IServiceCreator;
import com.payneteasy.mini.core.context.ServiceContextImpl;
import org.eclipse.jgit.util.FS;

import java.io.File;
import java.util.List;
import java.util.concurrent.Executors;

import static com.payneteasy.dcagent.core.util.SafeFiles.ensureDirExists;

public class DcOperatorFactory {

    private final IOperatorStartupConfig config;
    private final IServiceContext        serviceContext = new ServiceContextImpl();
    private final File                   tasksDir;
    private final File                   appsDir;

    public DcOperatorFactory(IOperatorStartupConfig config) {
        this.config = config;
        File repoDir  = ensureDirExists(config.getRepoDir());
        tasksDir = ensureDirExists(new File(repoDir, config.tasksDir()));
        appsDir  = ensureDirExists(new File(repoDir, config.appsDir()));

    }

    private <T> T singleton(Class<? super T> aClass, IServiceCreator<T> aCreator) {
        return serviceContext.singleton(aClass, aCreator);
    }

    IAppService appService() {
        return singleton(IAppService.class, () -> new AppServiceImpl(appsDir));
    }

    ISendTaskService sendTaskService() {
        return singleton(ISendTaskService.class, () -> new SendTaskServiceImpl(new HttpClientImpl()));
    }

    IOperatorConfigService operatorConfigService() {
        return singleton(IOperatorConfigService.class, () ->
                new OperatorConfigServiceImpl(
                        config.getConfigFile()
                        , getClientFactory()
                )
        );
    }

    ITaskCreateService taskCreateService() {
        return singleton(ITaskCreateService.class, () -> new TaskCreateServiceImpl(tasksDir));
    }

    AgentConfigBackupService backupService() {
        return singleton(AgentConfigBackupService.class, () ->
                new AgentConfigBackupService(operatorConfigService(), config.backupDir(), config.backupKeepCount()));
    }

    IInfoService infoService() {
        return singleton(IInfoService.class, () -> new InfoServiceImpl(DcAgentOperatorApplication.class));
    }

    IAppViewService appViewService() {
        return singleton(IAppViewService.class, () -> new AppViewServiceImpl(
                sendTaskService()
                , operatorConfigService()
                , appService()
                , taskCreateService()
                , manualChanges()
                , gate()
        ));
    }

    ITraitService traitService() {
        return singleton(ITraitService.class, () -> new TraitServiceImpl(
                  new ListServicesDelegate(operatorConfigService())
                , new ViewServiceDelegate(operatorConfigService())
                , new SendActionServiceDelegate(operatorConfigService(), manualChanges())
        ));
    }

    IAgentService agentService() {
        return singleton(IAgentService.class, () -> new AgentServiceImpl(
                  operatorConfigService()
                , appStatusClientFactory()
        ));
    }

    ICommandService commandService() {
        return singleton(ICommandService.class, () -> new CommandServiceImpl(
                operatorConfigService()
        ));
    }

    AgentAppStatusClientFactory appStatusClientFactory() {
        return singleton(AgentAppStatusClientFactory.class, () -> new AgentAppStatusClientFactory(
                new HttpClientImpl()
        ));
    }

    DcAgentControlPlaneClientFactory getClientFactory() {
        return singleton(DcAgentControlPlaneClientFactory.class, () -> new DcAgentControlPlaneClientFactory(
                new HttpClientImpl()
        ));
    }

    public IGitService gitService() {
        return singleton(IGitService.class, () -> new GatedGitService(new GitServiceImpl(
                config.getRepoDir()
                , config.gitSshUserHomeDir().equals("AUTO_DETECTED")
                    ? FS.DETECTED.userHome()
                    : new File(config.gitSshUserHomeDir())
                , config.gitSshGitConfigDir().equals("AUTO_DETECTED")
                    ? new File(FS.DETECTED.userHome(), "/.ssh")
                    : new File(config.gitSshGitConfigDir())
                , config.fetchGitRepoOnStartup()
        ), gate()));
    }

    //region rollouts

    OperatorGate gate() {
        return singleton(OperatorGate.class, OperatorGate::new);
    }

    ServiceMarkStore serviceMarks() {
        return singleton(ServiceMarkStore.class, () -> new ServiceMarkStore(config.rolloutRunsDir()));
    }

    IRolloutAgent rolloutAgent() {
        return singleton(IRolloutAgent.class, () -> new RolloutAgentImpl(sendTaskService(), operatorConfigService()));
    }

    ManualChanges manualChanges() {
        return singleton(ManualChanges.class, () -> new ManualChanges(gate(), serviceMarks(), rolloutAgent(), RolloutClock.SYSTEM
                , Executors.newCachedThreadPool(runnable -> {
                    Thread thread = new Thread(runnable, "service-signal-watch");
                    thread.setDaemon(true);
                    return thread;
                })));
    }

    RolloutRuns rolloutRuns() {
        return singleton(RolloutRuns.class, () -> new RolloutRuns(
                  new RunStore(config.rolloutRunsDir(), config.rolloutRunsKeep())
                , serviceMarks()
                , rolloutAgent()
                , RolloutClock.SYSTEM
        ));
    }

    IRolloutService rolloutService() {
        return singleton(IRolloutService.class, () -> {
            // not ensureDirExists: a repository may have no rollouts yet
            RolloutFiles    files    = new RolloutFiles(new File(config.getRepoDir(), config.rolloutsDir()));
            RepoInspector   repo     = new RepoInspector(config.getRepoDir());
            RolloutResolver resolver = new RolloutResolver(appService(), taskCreateService(), new HostLookup(operatorConfigService()));
            return new RolloutServiceImpl(
                      files
                    , repo
                    , List.of(config.appsDir(), config.tasksDir(), config.rolloutsDir())
                    , resolver
                    , new RolloutValidator(resolver, repo, config.getJettyContext())
                    , new AgentCalls(rolloutAgent(), RolloutClock.SYSTEM)
                    , serviceMarks()
                    , rolloutRuns()
                    , gate()
                    , RolloutClock.SYSTEM
            );
        });
    }

    //endregion
}
