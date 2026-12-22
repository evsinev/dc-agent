package com.payneteasy.dcagent.operator.service.rollout.run;

/** The user has pressed Stop. */
class RunStoppedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    RunStoppedException() {
        super("Stopped by the user");
    }
}
