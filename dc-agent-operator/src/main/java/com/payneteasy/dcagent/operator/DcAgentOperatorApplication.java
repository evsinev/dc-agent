package com.payneteasy.dcagent.operator;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.payneteasy.apiservlet.GsonJettyContextHandler;
import com.payneteasy.apiservlet.VoidRequest;
import com.payneteasy.dcagent.operator.filter.HtmlPreventStackTraceFilter;
import com.payneteasy.dcagent.operator.filter.JsonPreventStackTraceFilter;
import com.payneteasy.dcagent.operator.service.errorview.impl.ErrorViewServiceImpl;
import com.payneteasy.dcagent.operator.service.agent.IAgentService;
import com.payneteasy.dcagent.operator.service.info.IInfoService;
import com.payneteasy.dcagent.operator.service.app.IAppService;
import com.payneteasy.dcagent.operator.service.app.messages.AppListRequest;
import com.payneteasy.dcagent.operator.service.appview.IAppViewService;
import com.payneteasy.dcagent.operator.service.appview.messages.AppPushRequest;
import com.payneteasy.dcagent.operator.service.appview.messages.AppViewRequest;
import com.payneteasy.dcagent.operator.service.git.IGitService;
import com.payneteasy.dcagent.operator.service.rollout.IRolloutService;
import com.payneteasy.dcagent.operator.service.rollout.cli.CheckRolloutCommand;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutContinueRequest;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutNameRequest;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutPreviewRequest;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutRunIdRequest;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutRunRequest;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutRunsRequest;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutValidateRequest;
import com.payneteasy.dcagent.operator.service.services.ITraitService;
import com.payneteasy.dcagent.operator.service.command.messages.*;
import com.payneteasy.dcagent.operator.service.services.messages.HostServiceListRequest;
import com.payneteasy.dcagent.operator.service.services.messages.HostServiceSendActionRequest;
import com.payneteasy.dcagent.operator.service.services.messages.HostServiceViewRequest;
import com.payneteasy.dcagent.operator.service.command.ICommandService;
import com.payneteasy.dcagent.operator.servlet.AssetsServlet;
import com.payneteasy.dcagent.operator.servlet.PageListAppsServlet;
import com.payneteasy.dcagent.operator.servlet.PageReactServlet;
import com.payneteasy.dcagent.operator.servlet.PageViewAppServlet;
import com.payneteasy.freemarker.FreemarkerFactory;
import com.payneteasy.jetty.util.HealthServlet;
import com.payneteasy.jetty.util.JettyContextOption;
import com.payneteasy.jetty.util.JettyServer;
import com.payneteasy.jetty.util.JettyServerBuilder;
import com.payneteasy.jetty.util.appstatus.AppStatusInfo;
import com.payneteasy.jetty.util.appstatus.AppStatusServlet;
import com.payneteasy.mini.core.app.AppContext;
import com.payneteasy.mini.core.error.handler.ApiExceptionHandler;
import com.payneteasy.mini.core.error.handler.ApiRequestValidator;
import org.eclipse.jetty.ee8.servlet.ServletContextHandler;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.util.Arrays;
import java.util.List;
import java.util.logging.LogManager;

import static com.payneteasy.mini.core.app.AppRunner.runApp;
import static com.payneteasy.startup.parameters.StartupParametersFactory.getStartupParameters;

public class DcAgentOperatorApplication {

    public static void main(String[] args) {
        if (args.length > 0 && CheckRolloutCommand.NAME.equals(args[0])) {
            System.exit(checkRollout(Arrays.asList(args).subList(1, args.length)));
        }

        // Defensive guard. BouncyCastle is no longer a dependency, so this is a no-op today.
        // But Apache MINA sshd (jgit's SSH backend) auto-registers BouncyCastle as a JCE
        // provider whenever BC is on the classpath, and inside this unsigned fat jar JCE then
        // refuses to authenticate it ("The JCE Provider ... is not signed"), breaking SSH key
        // exchange. Keep sshd pinned to JDK-native crypto so that failure can't return if a
        // BC-using dependency is ever added back.
        System.setProperty("org.apache.sshd.security.provider.BC.enabled", "false");

        runApp(args, DcAgentOperatorApplication::run);
    }

    /** Prints only the result: logs would break the JSON. */
    private static int checkRollout(List<String> aArguments) {
        ((Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(Level.OFF);
        LogManager.getLogManager().reset(); // startup-parameters prints them through java.util.logging
        return new CheckRolloutCommand(getStartupParameters(IOperatorStartupConfig.class), System.in, System.out, System.err).run(aArguments);
    }

    private static void run(AppContext aContext) {
        IOperatorStartupConfig config            = getStartupParameters(IOperatorStartupConfig.class);
        FreemarkerFactory      freemarkerFactory = new FreemarkerFactory(new File("."));
        DcOperatorFactory      factory           = new DcOperatorFactory(config);

        AppStatusInfo appStatusInfo = AppStatusInfo.builder()
                .jettyConfig     ( config                           )
                .instanceName    ( config.appInstanceName()         )
                .applicationClass( DcAgentOperatorApplication.class  )
                .bearerToken     ( config.appStatusToken()          )
                .build();

        JettyServer jetty = new JettyServerBuilder()
                .startupParameters(config)
                .contextOption(JettyContextOption.NO_SESSIONS)

                .servlet("/health"          , new HealthServlet() )
                .servlet("/app-status/*"    , new AppStatusServlet(appStatusInfo))

                .filter("/*"    , new HtmlPreventStackTraceFilter(new ErrorViewServiceImpl(freemarkerFactory)))
                .filter("/api/*", new JsonPreventStackTraceFilter())

                .servlet("/app/*"   , new PageViewAppServlet(freemarkerFactory, factory.appViewService() ) )
                .servlet("/list/*"  , new PageListAppsServlet(freemarkerFactory, factory.appService()    ) )
                .servlet("/"        , new PageReactServlet(freemarkerFactory, config.assetsIndexJsUri(), config.assetsIndexCssUri()))
                .servlet("/assets/*", new AssetsServlet(config.assetsIndexJsResource(), config.assetsIndexCssResource()))

                .contextListener(servletContextHandler -> configureApi(servletContextHandler, factory))
                .build();

        factory.backupService().start(config.backupInterval());
        factory.rolloutRuns().markInterrupted();

        jetty.startJetty();
    }

    private static void configureApi(
              ServletContextHandler  aHandler
            , DcOperatorFactory      aFactory
    ) {

        Gson gson = new GsonBuilder()
                .setPrettyPrinting()
                .disableHtmlEscaping()
                .create();

        GsonJettyContextHandler gsonHandler = new GsonJettyContextHandler(
                  aHandler
                , gson
                , new ApiExceptionHandler()
                , new ApiRequestValidator()
        );

        IAppService     appService     = aFactory.appService();
        IAppViewService appViewService = aFactory.appViewService();
        ITraitService   traitService   = aFactory.traitService();
        IGitService     gitService     = aFactory.gitService();
        IAgentService   agentService   = aFactory.agentService();
        ICommandService commandService = aFactory.commandService();
        IInfoService    infoService    = aFactory.infoService();
        IRolloutService rolloutService = aFactory.rolloutService();

        gsonHandler.addApi("/api/info"          , infoService::info           , VoidRequest.class);
        gsonHandler.addApi("/api/agent/list"    , agentService::listAgents    , VoidRequest.class);
        gsonHandler.addApi("/api/command/list"  , commandService::listCommands, VoidRequest.class);
        gsonHandler.addApi("/api/command/get"   , commandService::getCommand  , CommandGetRequest.class);

        gsonHandler.addApi("/api/command/create/jar"          , commandService::createJar          , CommandJarRequest.class);
        gsonHandler.addApi("/api/command/create/war"          , commandService::createWar          , CommandWarRequest.class);
        gsonHandler.addApi("/api/command/create/node"         , commandService::createNode         , CommandNodeRequest.class);
        gsonHandler.addApi("/api/command/create/save-artifact", commandService::createSaveArtifact , CommandSaveArtifactRequest.class);
        gsonHandler.addApi("/api/command/create/zip-archive"  , commandService::createZipArchive   , CommandZipArchiveRequest.class);
        gsonHandler.addApi("/api/command/create/zip-dirs"     , commandService::createZipDirs      , CommandZipDirsRequest.class);
        gsonHandler.addApi("/api/command/create/fetch-url"    , commandService::createFetchUrl     , CommandFetchUrlRequest.class);
        gsonHandler.addApi("/api/command/create/docker"       , commandService::createDocker       , CommandDockerRequest.class);
        gsonHandler.addApi("/api/command/create/zip-archive-version", commandService::createZipArchiveVersion, CommandZipArchiveVersionRequest.class);

        gsonHandler.addApi("/api/command/update/jar"          , commandService::updateJar          , CommandJarRequest.class);
        gsonHandler.addApi("/api/command/update/war"          , commandService::updateWar          , CommandWarRequest.class);
        gsonHandler.addApi("/api/command/update/node"         , commandService::updateNode         , CommandNodeRequest.class);
        gsonHandler.addApi("/api/command/update/save-artifact", commandService::updateSaveArtifact , CommandSaveArtifactRequest.class);
        gsonHandler.addApi("/api/command/update/zip-archive"  , commandService::updateZipArchive   , CommandZipArchiveRequest.class);
        gsonHandler.addApi("/api/command/update/zip-dirs"     , commandService::updateZipDirs      , CommandZipDirsRequest.class);
        gsonHandler.addApi("/api/command/update/fetch-url"    , commandService::updateFetchUrl     , CommandFetchUrlRequest.class);
        gsonHandler.addApi("/api/command/update/docker"       , commandService::updateDocker       , CommandDockerRequest.class);
        gsonHandler.addApi("/api/command/update/zip-archive-version", commandService::updateZipArchiveVersion, CommandZipArchiveVersionRequest.class);

        gsonHandler.addApi("/api/app/list"      , appService::listApps        , AppListRequest.class);
        gsonHandler.addApi("/api/app/view/*"    , appViewService::viewApp     , AppViewRequest.class);
        gsonHandler.addApi("/api/app/push/*"    , appViewService::pushApp     , AppPushRequest.class);
        gsonHandler.addApi("/api/app/status/*"  , appViewService::getAppStatus, AppViewRequest.class);

        gsonHandler.addApi("/api/service/list/*"       , traitService::listServices, HostServiceListRequest.class);
        gsonHandler.addApi("/api/service/view/*"       , traitService::viewService , HostServiceViewRequest.class);
        gsonHandler.addApi("/api/service/send-action/*", traitService::sendAction  , HostServiceSendActionRequest.class);

        gsonHandler.addApi("/api/git/log/*"   , gitService::log   , VoidRequest.class);
        gsonHandler.addApi("/api/git/status/*", gitService::status, VoidRequest.class);
        gsonHandler.addApi("/api/git/pull/*"  , gitService::pull  , VoidRequest.class);

        gsonHandler.addApi("/api/rollout/list"        , rolloutService::list       , VoidRequest.class);
        gsonHandler.addApi("/api/rollout/status/*"    , rolloutService::status     , RolloutNameRequest.class);
        gsonHandler.addApi("/api/rollout/validate"    , rolloutService::validate   , RolloutValidateRequest.class);
        gsonHandler.addApi("/api/rollout/preview"     , rolloutService::preview    , RolloutPreviewRequest.class);
        gsonHandler.addApi("/api/rollout/run"         , rolloutService::run        , RolloutRunRequest.class);
        gsonHandler.addApi("/api/rollout/run/view"    , rolloutService::viewRun    , RolloutRunIdRequest.class);
        gsonHandler.addApi("/api/rollout/run/continue", rolloutService::continueRun, RolloutContinueRequest.class);
        gsonHandler.addApi("/api/rollout/run/stop"    , rolloutService::stopRun    , RolloutRunIdRequest.class);
        gsonHandler.addApi("/api/rollout/run/resume"  , rolloutService::resume     , RolloutRunIdRequest.class);
        gsonHandler.addApi("/api/rollout/runs"        , rolloutService::runs       , RolloutRunsRequest.class);

    }
}
