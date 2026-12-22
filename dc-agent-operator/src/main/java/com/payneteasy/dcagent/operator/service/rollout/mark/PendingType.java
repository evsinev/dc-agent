package com.payneteasy.dcagent.operator.service.rollout.mark;

/** What a running service still needs to see its files. */
public enum PendingType {
    RELOAD,
    RESTART;

    /** A needed restart is not reduced to a reload. */
    static PendingType max(PendingType aLeft, PendingType aRight) {
        return aLeft == RESTART || aRight == RESTART ? RESTART : RELOAD;
    }
}
