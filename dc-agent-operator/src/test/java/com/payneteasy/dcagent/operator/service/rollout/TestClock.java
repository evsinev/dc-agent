package com.payneteasy.dcagent.operator.service.rollout;

import com.payneteasy.dcagent.operator.service.rollout.agent.RolloutClock;

import java.util.concurrent.atomic.AtomicLong;

/** Time passes only while somebody sleeps. */
public class TestClock implements RolloutClock {

    private final AtomicLong now = new AtomicLong(1_798_000_000_000L);

    @Override
    public long now() {
        return now.get();
    }

    @Override
    public void sleep(long aMillis) {
        now.addAndGet(aMillis);
        try {
            // a pause loops here until the test clicks
            Thread.sleep(1);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
