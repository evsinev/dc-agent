package com.payneteasy.dcagent.operator.service.rollout.plan;

import com.payneteasy.dcagent.operator.service.checktext.CheckOperationType;

import java.util.List;

/**
 * One change and the apps that get exactly it.
 *
 * @param apps         apps with this change
 * @param taskApps     how many updated apps of the task the rollout has: fewer apps in the group means a host differs
 * @param diff         empty when check shows no content
 * @param hiddenLines  diff lines that were cut; a long line is cut too and says so
 * @param runFile      the {@code run} of the service: image and arguments
 */
public record ChangeGroup(
          String             taskName
        , CheckOperationType type
        , String             path
        , String             attributes
        , List<String>       diff
        , int                hiddenLines
        , boolean            runFile
        , List<ChangedApp>   apps
        , int                taskApps
) {

    /** An app of the group. */
    public record ChangedApp(String appName, String host) {
    }

    public ChangeGroup {
        diff = List.copyOf(diff);
        apps = List.copyOf(apps);
    }
}
