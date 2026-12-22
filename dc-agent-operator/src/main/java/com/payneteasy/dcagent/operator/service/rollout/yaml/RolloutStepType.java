package com.payneteasy.dcagent.operator.service.rollout.yaml;

public enum RolloutStepType {
    UPDATE, STOP, START, PAUSE, WAIT;

    /** The key of the step in YAML. */
    public String key() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }

    public boolean hasApp() {
        return this == UPDATE || this == STOP || this == START;
    }
}
