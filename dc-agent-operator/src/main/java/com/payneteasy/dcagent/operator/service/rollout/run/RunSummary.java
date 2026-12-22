package com.payneteasy.dcagent.operator.service.rollout.run;

import com.payneteasy.dcagent.operator.service.rollout.agent.ServiceRunState;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutStepType;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * A line of a history table.
 *
 * @param doneSteps       like {@code update api-1 (api on host-1)}, with the service: an app may be moved; an update of a running service is also its {@code start}
 * @param unfinishedSteps the steps that change something and were not done
 */
public record RunSummary(
          String       runId
        , String       name
        , String       title
        , String       commit
        , String       summary
        , RunStatus    status
        , String       message
        , long         startedAt
        , long         finishedAt
        , List<String> apps
        , List<String> doneSteps
        , List<String> unfinishedSteps
) {

    static RunSummary of(RunRecord aRecord) {
        return new RunSummary(aRecord.getRunId(), aRecord.getName(), aRecord.getTitle(), aRecord.getCommit(), aRecord.getSummary(), aRecord.getStatus()
                , aRecord.getMessage(), aRecord.getStartedAt(), aRecord.getFinishedAt()
                , aRecord.getSteps().stream().map(StepRecord::getAppName).filter(Objects::nonNull).distinct().toList()
                , doneSteps(aRecord.getSteps())
                , aRecord.getSteps().stream().filter(it -> it.getAppName() != null && !it.getStatus().isFinished()).map(it -> text(it.getType(), it)).distinct().toList());
    }

    private static List<String> doneSteps(List<StepRecord> aSteps) {
        Set<String> done = new LinkedHashSet<>();
        for (StepRecord step : aSteps) {
            // skipped because nothing changes, but the service is not in order
            boolean isLoop = step.getStatus() == StepStatus.SKIPPED && step.getServiceState() == ServiceRunState.RESTARTING;
            if (step.getAppName() != null && step.getStatus().isFinished() && !isLoop) {
                done.add(text(step.getType(), step));
                // a skipped update tells only of the files
                if (step.getType() == RolloutStepType.UPDATE && step.getStatus() == StepStatus.DONE && step.getServiceState() != ServiceRunState.STOPPED) {
                    done.add(text(RolloutStepType.START, step));
                }
            }
        }
        return List.copyOf(done);
    }

    private static String text(RolloutStepType aType, StepRecord aStep) {
        return aType.key() + " " + aStep.getAppName() + " (" + aStep.getServiceName() + " on " + aStep.getHost() + ")";
    }

    public boolean isOneOff() {
        return name == null;
    }
}
