package com.payneteasy.dcagent.operator.service.rollout.run;

import com.payneteasy.dcagent.operator.service.rollout.agent.IRolloutAgent;
import com.payneteasy.dcagent.operator.service.rollout.agent.RolloutAgentException;
import com.payneteasy.dcagent.operator.service.rollout.agent.RolloutClock;
import com.payneteasy.dcagent.operator.service.rollout.agent.ServiceObserver;
import com.payneteasy.dcagent.operator.service.rollout.agent.ServiceSnapshot;
import com.payneteasy.dcagent.operator.service.rollout.resolve.ServiceAddress;
import com.payneteasy.dcagent.operator.service.rollout.yaml.ActivationSettings;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutDurations;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * Waits for a service to get where a signal was meant to bring it. Times are the operator's own:
 * clocks of hosts are never compared with it. An answer that comes after the timeout proves nothing.
 */
class ServiceVerifier {

    private static final long POLL_MS = 1_000;

    private final IRolloutAgent    agent;
    private final RolloutClock     clock;
    private final Consumer<String> progress;

    /** @param aClock its sleep throws when the user stops the run */
    ServiceVerifier(IRolloutAgent aAgent, RolloutClock aClock, Consumer<String> aProgress) {
        agent    = aAgent;
        clock    = aClock;
        progress = aProgress;
    }

    /** No process, and supervise has started none for a while. A failed answer starts the count again. */
    void waitStopped(ServiceAddress aService, ActivationSettings aSettings) {
        long   deadline = clock.now() + aSettings.timeout().toMillis();
        Long   when     = null;
        long   since    = 0;
        String last     = "";
        while (true) {
            ServiceSnapshot snapshot = null;
            try {
                snapshot = agent.view(aService);
                last     = snapshot.describe();
            } catch (RolloutAgentException e) {
                last = e.getMessage();
            }
            long now = clock.now();
            if (snapshot == null || !snapshot.isDown()) {
                when = null;
            } else if (when == null || when != snapshot.when()) {
                when  = snapshot.when();
                since = now;
            } else if (now - since >= ServiceObserver.STOPPED_FOR_MS && now <= deadline) {
                return;
            }
            if (now >= deadline) {
                throw new StepFailedException("The service has not stopped in " + RolloutDurations.format(aSettings.timeout()) + ": " + last);
            }
            progress.accept("waiting for the service to stop: " + last);
            clock.sleep(POLL_MS);
        }
    }

    /**
     * A process other than {@code aBefore} runs for {@code stable} without being replaced.
     *
     * @param aBefore taken after the push and right before the signal
     * @return the new process
     */
    ServiceSnapshot.Process waitNewProcess(ServiceAddress aService, ServiceSnapshot aBefore, ActivationSettings aSettings) {
        long                    deadline = clock.now() + aSettings.timeout().toMillis();
        ServiceSnapshot.Process current  = null;
        long                    since    = 0;
        int                     started  = 0;
        String                  last     = "";
        while (true) {
            try {
                ServiceSnapshot snapshot = agent.view(aService);
                last = snapshot.describe();
                boolean isNew = snapshot.isUp() && !(aBefore.pid() > 0 && snapshot.process().equals(aBefore.process()));
                if (!isNew) {
                    current = null;
                } else if (!snapshot.process().equals(current)) {
                    current = snapshot.process();
                    since   = clock.now();
                    started++;
                } else if (clock.now() - since >= aSettings.stable().toMillis() && clock.now() <= deadline) {
                    return current;
                }
            } catch (RolloutAgentException e) {
                last = e.getMessage();
            }
            if (clock.now() >= deadline) {
                throw new StepFailedException(notStable(aSettings, current, started, last));
            }
            progress.accept(current == null
                    ? "waiting for a new process: " + last
                    : "pid " + current.pid() + " runs " + (clock.now() - since) / 1000 + "s of " + RolloutDurations.format(aSettings.stable()));
            clock.sleep(POLL_MS);
        }
    }

    private static String notStable(ActivationSettings aSettings, ServiceSnapshot.Process aCurrent, int aStarted, String aLast) {
        String timeout = RolloutDurations.format(aSettings.timeout());
        if (aStarted == 0) {
            return "No new process in " + timeout + ": " + aLast;
        }
        if (aStarted == 1 && aCurrent != null) {
            return "The new process has not run " + RolloutDurations.format(aSettings.stable()) + " before the timeout of " + timeout + ": " + aLast;
        }
        return "The service has started " + aStarted + (aStarted == 1 ? " time" : " times") + " in " + timeout + " and does not stay up: " + aLast;
    }

    /** The process {@code aBefore} is still the one after {@code stable} from the signal. */
    void waitSameProcess(ServiceAddress aService, ServiceSnapshot aBefore, ActivationSettings aSettings) {
        long   signalAt = clock.now();
        long   deadline = signalAt + aSettings.timeout().toMillis();
        String last;
        while (true) {
            clock.sleep(POLL_MS);
            try {
                ServiceSnapshot snapshot = agent.view(aService);
                last = snapshot.describe();
                if (snapshot.isDown() || snapshot.isUp() && !Objects.equals(snapshot.process(), aBefore.process())) {
                    throw new StepFailedException("The process has exited after the reload instead of reading its files: " + last);
                }
                if (snapshot.isUp() && clock.now() - signalAt >= aSettings.stable().toMillis() && clock.now() <= deadline) {
                    return;
                }
            } catch (RolloutAgentException e) {
                last = e.getMessage();
            }
            if (clock.now() >= deadline) {
                throw new StepFailedException("The reload is not confirmed in " + RolloutDurations.format(aSettings.timeout()) + ": " + last);
            }
            progress.accept("the same process runs " + (clock.now() - signalAt) / 1000 + "s of " + RolloutDurations.format(aSettings.stable()));
        }
    }
}
