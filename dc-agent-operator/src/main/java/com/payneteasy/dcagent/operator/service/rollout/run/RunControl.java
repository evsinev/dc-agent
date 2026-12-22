package com.payneteasy.dcagent.operator.service.rollout.run;

import com.payneteasy.dcagent.operator.service.rollout.agent.RolloutClock;

/** The buttons of a run. Everything a run waits for goes through {@link #sleep}, so Stop works at any wait. */
class RunControl implements RolloutClock {

    private final RolloutClock clock;

    private volatile boolean stopRequested;
    private volatile int     continuedStep = -1;

    RunControl(RolloutClock aClock) {
        clock = aClock;
    }

    void requestStop() {
        stopRequested = true;
    }

    boolean isStopRequested() {
        return stopRequested;
    }

    /** Only the pause the user sees: a late click does not skip the next one. */
    void continueStep(int aStepIndex) {
        continuedStep = aStepIndex;
    }

    boolean isContinued(int aStepIndex) {
        return continuedStep == aStepIndex;
    }

    void checkStop() {
        if (stopRequested) {
            throw new RunStoppedException();
        }
    }

    @Override
    public long now() {
        return clock.now();
    }

    @Override
    public void sleep(long aMillis) {
        checkStop();
        clock.sleep(aMillis);
        checkStop();
    }
}
