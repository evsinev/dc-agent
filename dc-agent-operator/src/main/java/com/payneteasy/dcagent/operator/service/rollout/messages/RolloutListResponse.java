package com.payneteasy.dcagent.operator.service.rollout.messages;

import com.payneteasy.dcagent.operator.service.git.model.RepoHead;
import com.payneteasy.dcagent.operator.service.rollout.mark.PendingType;
import com.payneteasy.dcagent.operator.service.rollout.run.RunSummary;

import java.util.List;

/**
 * @param dir        the directory in the repository, for the empty state of the page
 * @param active     the run in progress, {@code null} — none
 * @param ignoredFiles files of the directory with a wrong name or extension
 * @param unfinished services that one-off runs have left behind: no rollout of the list shows them
 * @param interrupted one-off runs cut by a restart of the operator, whose rest nobody has done since
 * @param marksVersion statuses may be different when it has changed
 */
public record RolloutListResponse(String dir, RepoHead head, List<Item> rollouts, List<String> ignoredFiles, RunSummary active, List<UnfinishedService> unfinished
        , List<RunSummary> interrupted, String marksVersion) {

    /** @param lastRun the last run of this rollout, {@code null} — none is known */
    public record Item(String name, String title, List<String> apps, RunSummary lastRun) {
    }

    /** @param pending what the service still needs, {@code null} when it is only stopped */
    public record UnfinishedService(String runId, String runTitle, String appName, String host, String serviceName, boolean stopped, PendingType pending) {
    }
}
