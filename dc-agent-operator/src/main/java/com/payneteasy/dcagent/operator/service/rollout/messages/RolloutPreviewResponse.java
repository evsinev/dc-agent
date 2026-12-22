package com.payneteasy.dcagent.operator.service.rollout.messages;

import com.payneteasy.dcagent.operator.service.git.model.RepoHead;
import com.payneteasy.dcagent.operator.service.rollout.plan.ChangeGroup;
import com.payneteasy.dcagent.operator.service.rollout.run.StepRecord;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutProblem;

import java.util.List;

/**
 * @param previewId   what Run takes; {@code null} when it cannot run
 * @param name        {@code null} — a one-off YAML
 * @param ready       Run is possible
 * @param summary     what Run does; empty — nothing to do
 * @param needsPull   the commit the rollout asks for is not in the working copy
 * @param uncommitted files of the working copy that git does not have; they are sent as they are
 * @param checks      raw answers of the agents
 */
public record RolloutPreviewResponse(
          String               previewId
        , String               name
        , String               title
        , String               yaml
        , RepoHead             head
        , long                 checkedAt
        , boolean              ready
        , String               summary
        , boolean              needsPull
        , List<String>         uncommitted
        , List<RolloutProblem> problems
        , List<RolloutProblem> warnings
        , List<StepRecord>     steps
        , List<ChangeGroup>    changes
        , List<RawCheck>       checks
) {

    /** The normalized text of a check. */
    public record RawCheck(String appName, String host, String text) {
    }
}
