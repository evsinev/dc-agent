package com.payneteasy.dcagent.operator.service.rollout.run;

public enum StepStatus {
    PENDING, RUNNING, PAUSED, DONE, SKIPPED, FAILED;

    public boolean isFinished() {
        return this == DONE || this == SKIPPED;
    }
}
