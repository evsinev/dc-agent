package com.payneteasy.dcagent.operator.service.rollout.run;

public enum RunStatus {
    RUNNING,
    /** At a {@code pause} step, waits for the user. */
    PAUSED,
    DONE,
    FAILED,
    /** By the user. */
    STOPPED,
    /** The operator was restarted meanwhile. */
    INTERRUPTED;

    public boolean isActive() {
        return this == RUNNING || this == PAUSED;
    }
}
