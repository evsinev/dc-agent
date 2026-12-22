package com.payneteasy.dcagent.operator.service.rollout.agent;

/** Time for everything that waits; tests run it faster. */
public interface RolloutClock {

    RolloutClock SYSTEM = new RolloutClock() {
        @Override
        public long now() {
            return System.currentTimeMillis();
        }

        @Override
        public void sleep(long aMillis) {
            try {
                Thread.sleep(aMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted", e);
            }
        }
    };

    long now();

    void sleep(long aMillis);
}
