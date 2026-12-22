package com.payneteasy.dcagent.operator.service.rollout.yaml;

/** How a service gets the files a push has written. */
public enum ActivateType {
    /** {@code svc -h}; the process must be replaced. */
    HANGUP,
    /** {@code svc -t}; the process must be replaced. */
    TERMINATE,
    /** {@code svc -d}, push while stopped, {@code svc -u}. */
    STOP_START,
    /** {@code svc -h}; the process must stay the same. */
    RELOAD
}
