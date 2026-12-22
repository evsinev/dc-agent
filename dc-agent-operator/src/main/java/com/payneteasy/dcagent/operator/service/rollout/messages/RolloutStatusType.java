package com.payneteasy.dcagent.operator.service.rollout.messages;

/** The first one that applies is shown. */
public enum RolloutStatusType {
    INVALID, RUNNING, STOPPED_BY_ROLLOUT, RESTART_PENDING, ERROR, DRIFT, OK
}
