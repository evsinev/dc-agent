package com.payneteasy.dcagent.operator.service.rollout.run;

import java.util.List;
import java.util.Objects;

/** A line of a history table. */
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
        , List<String> unfinishedApps
) {

    static RunSummary of(RunRecord aRecord) {
        return new RunSummary(aRecord.getRunId(), aRecord.getName(), aRecord.getTitle(), aRecord.getCommit(), aRecord.getSummary(), aRecord.getStatus()
                , aRecord.getMessage(), aRecord.getStartedAt(), aRecord.getFinishedAt()
                , aRecord.getSteps().stream().map(StepRecord::getAppName).filter(Objects::nonNull).distinct().toList()
                , aRecord.getSteps().stream().filter(it -> !it.getStatus().isFinished()).map(StepRecord::getAppName).filter(Objects::nonNull).distinct().toList());
    }

    public boolean isOneOff() {
        return name == null;
    }
}
