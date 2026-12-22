package com.payneteasy.dcagent.operator.service.rollout.plan;

/** What a step really does, given the state of its service. */
public enum StepEffect {
    /** Write the files, make the service read them, verify. */
    UPDATE,
    /** The files are already there, the service has not read them: only the signal and the checks. */
    ACTIVATE,
    /** The service is stopped: write the files, a later step starts it. */
    WRITE_FILES,
    STOP,
    START,
    /** Nothing to do. */
    SKIP,
    PAUSE,
    WAIT;

    /** Changes a host. */
    public boolean isChange() {
        return this != SKIP && this != PAUSE && this != WAIT;
    }
}
