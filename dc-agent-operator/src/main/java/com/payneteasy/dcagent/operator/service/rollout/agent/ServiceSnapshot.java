package com.payneteasy.dcagent.operator.service.rollout.agent;

import com.payneteasy.dcagent.core.remote.agent.controlplane.model.ServiceErrorType;
import com.payneteasy.dcagent.core.remote.agent.controlplane.model.ServiceStateType;

/**
 * One answer of {@code service/view}.
 *
 * @param when when supervise last changed the state, by the host's clock: compared, never subtracted
 */
public record ServiceSnapshot(ServiceStateType state, ServiceErrorType error, boolean superviseRunning, long pid, long when, String lastLogLines) {

    /** A process of the service; a restart gives another one even when the pid is reused. */
    public record Process(long pid, long when) {
    }

    public Process process() {
        return new Process(pid, when);
    }

    public boolean isUp() {
        return isKnown() && pid > 0 && (state == ServiceStateType.UP || state == ServiceStateType.UP_NORMALLY_DOWN);
    }

    /** No process right now: stopped, or between two crashes. */
    public boolean isDown() {
        return isKnown() && pid == 0 && switch (state) {
            case DOWN, DOWN_NORMALLY_UP, DOWN_WANT_UP -> true;
            default -> false;
        };
    }

    /** A process told to stop looks like any other one until it is gone: the state is about the {@code down} file. */
    public boolean mayBeStopping() {
        return state == ServiceStateType.UP_NORMALLY_DOWN;
    }

    /** Then an agent says UP_NORMALLY_DOWN, DOWN or DOWN_WANT_UP, and nothing else. */
    public boolean hasDownFile() {
        return state == ServiceStateType.UP_NORMALLY_DOWN || state == ServiceStateType.DOWN || state == ServiceStateType.DOWN_WANT_UP;
    }

    private boolean isKnown() {
        // without the time a stopped service looks like a crashing one, and the same process like a new one
        return error == null && state != null && superviseRunning && when > 0;
    }

    public String describe() {
        if (error != null) {
            return "error " + error;
        }
        if (state == null) {
            return "no state";
        }
        return state + (superviseRunning ? "" : ", supervise is not running") + (when > 0 ? "" : ", since when is not known") + (pid > 0 ? ", pid " + pid : "");
    }
}
