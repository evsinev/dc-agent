package com.payneteasy.dcagent.operator.service.rollout.agent;

import com.payneteasy.dcagent.operator.service.rollout.resolve.ServiceAddress;

/**
 * Tells a stopped service from one that crashes in a loop. An agent answers the same
 * {@code DOWN_NORMALLY_UP} for both; the difference is that supervise changes {@code when} of the
 * second one all the time.
 */
public class ServiceObserver {

    /** supervise waits a second between two starts of a failing {@code run}. */
    public static final long STOPPED_FOR_MS = 3_000;

    private static final long POLL_MS  = 1_000;
    private static final int  ATTEMPTS = 3;
    /** A process that has just started may be one of a loop. */
    private static final long YOUNG_MS = 60_000;
    private static final long GIVE_UP_MS = 30_000;

    private final IRolloutAgent agent;
    private final RolloutClock  clock;

    public ServiceObserver(IRolloutAgent aAgent, RolloutClock aClock) {
        agent = aAgent;
        clock = aClock;
    }

    /**
     * Takes {@link #STOPPED_FOR_MS} when the service has no process or a young one: the same answer
     * all this time, without a failed one in between. Never throws because of an agent.
     */
    public ObservedService observe(ServiceAddress aService) {
        ServiceSnapshot last     = null;
        long            since    = 0;
        int             failures = 0;
        long            deadline = clock.now() + GIVE_UP_MS;
        while (clock.now() < deadline) {
            ServiceSnapshot next;
            try {
                next     = agent.view(aService);
                failures = 0;
            } catch (RolloutAgentException e) {
                last = null;
                if (++failures == ATTEMPTS) {
                    return ObservedService.unknown(e.getMessage());
                }
                clock.sleep(POLL_MS);
                continue;
            }
            if (!isKnown(next)) {
                return ObservedService.unknown(next.describe());
            }
            // the host's clock is good enough here: a wrong one only costs a longer or a shorter look
            if (last == null && next.isUp() && clock.now() - next.when() > YOUNG_MS) {
                return new ObservedService(ServiceRunState.RUNNING, next, next.describe());
            }
            if (last == null) {
                since = clock.now();
            } else if (!next.process().equals(last.process())) {
                return new ObservedService(ServiceRunState.RESTARTING, next, "restarts in a loop");
            } else if (clock.now() - since >= STOPPED_FOR_MS) {
                return new ObservedService(next.isUp() ? ServiceRunState.RUNNING : ServiceRunState.STOPPED, next, next.describe());
            }
            last = next;
            clock.sleep(POLL_MS);
        }
        return ObservedService.unknown("the agent answers only now and then");
    }

    private static boolean isKnown(ServiceSnapshot aSnapshot) {
        return aSnapshot.isUp() || aSnapshot.isDown();
    }
}
