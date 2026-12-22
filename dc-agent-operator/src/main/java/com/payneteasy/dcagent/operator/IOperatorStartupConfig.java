package com.payneteasy.dcagent.operator;

import com.payneteasy.jetty.util.IJettyStartupParameters;
import com.payneteasy.startup.parameters.AStartupParameter;

import java.io.File;
import java.time.Duration;

public interface IOperatorStartupConfig extends IJettyStartupParameters {

    @Override
    @AStartupParameter(name = "JETTY_CONTEXT", value = "/dc-operator")
    String getJettyContext();

    @Override
    @AStartupParameter(name = "JETTY_PORT", value = "8052")
    int getJettyPort();

    @AStartupParameter(name = "REPO_DIR", value = ".")
    File getRepoDir();

    @AStartupParameter(name = "CONFIG_FILE", value = "operator-config.yaml")
    File getConfigFile();

    @AStartupParameter(name = "ASSETS_INDEX_JS_URI", value = "/dc-operator/assets/index.js")
    String assetsIndexJsUri();

    @AStartupParameter(name = "ASSETS_INDEX_JS_RESOURCE", value = "classpath:assets/index.js")
    String assetsIndexJsResource();

    @AStartupParameter(name = "ASSETS_INDEX_CSS_URI", value = "/dc-operator/assets/index.css")
    String assetsIndexCssUri();

    @AStartupParameter(name = "ASSETS_INDEX_CSS_RESOURCE", value = "classpath:assets/index.css")
    String assetsIndexCssResource();

    @AStartupParameter(name = "REPO_TASKS_RELATIVE_DIR", value = "tasks")
    String tasksDir();

    @AStartupParameter(name = "REPO_APPS_RELATIVE_DIR", value = "apps")
    String appsDir();

    @AStartupParameter(name = "REPO_ROLLOUTS_RELATIVE_DIR", value = "rollouts")
    String rolloutsDir();

    @AStartupParameter(name = "GIT_SSH_USER_HOME_DIR", value = "AUTO_DETECTED")
    String gitSshUserHomeDir();

    @AStartupParameter(name = "GIT_SSH_CONFIG_DIR", value = "AUTO_DETECTED")
    String gitSshGitConfigDir();

    @AStartupParameter(name = "GIT_FETCH_REPO_ON_STARTUP", value = "true")
    boolean fetchGitRepoOnStartup();

    //region app status
    @AStartupParameter(name = "APP_INSTANCE_NAME", value = "dc-operator")
    String appInstanceName();

    @AStartupParameter(name = "APP_STATUS_TOKEN", value = "SH0zpJQlMo298WFaFZy0dNY_pKuQcrHwhsCQi7NMqevC17mvH3kEGjG53lOr99Jg", maskVariable = true)
    String appStatusToken();
    //endregion

    //region agent config backup
    /** How often to back up every agent's config files. ISO-8601 duration (e.g. PT1H, PT30M). */
    @AStartupParameter(name = "DC_AGENT_BACKUP_INTERVAL", value = "PT1H")
    Duration backupInterval();

    /** Directory the per-agent backup archives are written to. */
    @AStartupParameter(name = "DC_AGENT_BACKUP_DIR", value = "./target/dc-agent-backup")
    File backupDir();

    /** How many archives to keep per agent (oldest are pruned). */
    @AStartupParameter(name = "DC_AGENT_BACKUP_KEEP", value = "5")
    int backupKeepCount();
    //endregion

    //region rollouts
    /**
     * History of rollout runs and the marks of services they have left stopped or not restarted.
     * Must survive a restart of the operator.
     */
    @AStartupParameter(name = "ROLLOUT_RUNS_DIR", value = "./target/dc-operator-rollouts")
    File rolloutRunsDir();

    /** How many runs to keep: that many one-off ones and that many of rollouts from git. */
    @AStartupParameter(name = "ROLLOUT_RUNS_KEEP", value = "200")
    int rolloutRunsKeep();
    //endregion

}
