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

    private final IRolloutAgent agent;
    private final RolloutClock  clock;

    public ServiceObserver(IRolloutAgent aAgent, RolloutClock aClock) {
        agent = aAgent;
        clock = aClock;
    }

    /** Takes {@link #STOPPED_FOR_MS} when the service has no process or a young one. Never throws. */
    public ObservedService observe(ServiceAddress aService) {
        try {
            ServiceSnapshot last  = viewWithRetries(aService);
            // the host's clock is good enough here: a wrong one only costs a longer or a shorter look
            boolean         isOld = last.isUp() && clock.now() - last.when() > YOUNG_MS;
            long            since = clock.now();
            while (!isOld && isKnown(last) && clock.now() - since < STOPPED_FOR_MS) {
                clock.sleep(POLL_MS);
                ServiceSnapshot next = viewWithRetries(aService);
                if (isKnown(next) && !next.process().equals(last.process())) {
                    return new ObservedService(ServiceRunState.RESTARTING, "restarts in a loop");
                }
                last = next;
            }
            if (!isKnown(last)) {
                return ObservedService.unknown(last.describe());
            }
            return new ObservedService(last.isUp() ? ServiceRunState.RUNNING : ServiceRunState.STOPPED, last.describe());
        } catch (RolloutAgentException e) {
            return ObservedService.unknown(e.getMessage());
        }
    }

    private static boolean isKnown(ServiceSnapshot aSnapshot) {
        return aSnapshot.isUp() || aSnapshot.isDown();
    }

    private ServiceSnapshot viewWithRetries(ServiceAddress aService) {
        for (int attempt = 1; ; attempt++) {
            try {
                return agent.view(aService);
            } catch (RolloutAgentException e) {
                if (attempt == ATTEMPTS) {
                    throw e;
                }
                clock.sleep(POLL_MS);
            }
        }
    }
}
