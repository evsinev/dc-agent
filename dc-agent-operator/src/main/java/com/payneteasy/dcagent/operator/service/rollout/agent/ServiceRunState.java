package com.payneteasy.dcagent.operator.service.rollout.agent;

public enum ServiceRunState {
    RUNNING,
    /** No process for {@link ServiceObserver#STOPPED_FOR_MS}, and supervise starts none. */
    STOPPED,
    /** supervise starts it again and again. */
    RESTARTING,
    /** Paused, being stopped, no supervise, or no answer: nothing is done with such a service. */
    UNKNOWN
}
