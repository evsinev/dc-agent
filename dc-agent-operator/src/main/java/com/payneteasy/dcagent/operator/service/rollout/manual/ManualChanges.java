package com.payneteasy.dcagent.operator.service.rollout.manual;

import com.payneteasy.dcagent.core.remote.agent.controlplane.model.ServiceActionType;
import com.payneteasy.dcagent.core.task.send.SendTaskResult;
import com.payneteasy.dcagent.operator.service.checktext.CheckReport;
import com.payneteasy.dcagent.operator.service.error.ReadableException;
import com.payneteasy.dcagent.operator.service.gate.OperatorGate;
import com.payneteasy.dcagent.operator.service.rollout.agent.IRolloutAgent;
import com.payneteasy.dcagent.operator.service.rollout.agent.RolloutAgentException;
import com.payneteasy.dcagent.operator.service.rollout.agent.RolloutClock;
import com.payneteasy.dcagent.operator.service.rollout.agent.ServiceSnapshot;
import com.payneteasy.dcagent.operator.service.rollout.mark.PendingType;
import com.payneteasy.dcagent.operator.service.rollout.resolve.ServiceKey;
import com.payneteasy.dcagent.operator.service.rollout.mark.ServiceMark;
import com.payneteasy.dcagent.operator.service.rollout.mark.ServiceMarkStore;
import com.payneteasy.dcagent.operator.service.rollout.resolve.AppTarget;
import com.payneteasy.dcagent.operator.service.rollout.resolve.ServiceAddress;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

/**
 * Push from the App page and signals from the Service page. They are refused while a rollout works
 * with the service, and they keep its mark right: files pushed by hand need a restart just like
 * those of a rollout.
 */
public class ManualChanges {

    private static final Logger LOG          = LoggerFactory.getLogger(ManualChanges.class);
    private static final long   WATCH_FOR_MS = 120_000;
    private static final long   POLL_MS      = 1_000;

    private final OperatorGate     gate;
    private final ServiceMarkStore marks;
    private final IRolloutAgent    agent;
    private final RolloutClock     clock;
    private final Executor         watchers;

    private final Map<ServiceKey, Watch> watches = new HashMap<>();

    /** @param aWatchers runs what waits for a signalled service */
    public ManualChanges(OperatorGate aGate, ServiceMarkStore aMarks, IRolloutAgent aAgent, RolloutClock aClock, Executor aWatchers) {
        gate     = aGate;
        marks    = aMarks;
        agent    = aAgent;
        clock    = aClock;
        watchers = aWatchers;
    }

    /** Checks first: what a check refuses, a push would refuse too, and then nothing is sent. */
    public SendTaskResult push(AppTarget aTarget, Supplier<SendTaskResult> aPush) {
        try (OperatorGate.Lease lease = gate.acquire(aTarget.appName() + " is being pushed", List.of(aTarget.key()))) {
            CheckReport report;
            try {
                report = agent.check(aTarget);
            } catch (RolloutAgentException e) {
                LOG.error("Not pushing {}: the check has failed", aTarget.appName(), e);
                return SendTaskResult.builder().statusCode(-500).text("Not pushed, the check has failed: " + e.getMessage()).build();
            }
            if (!report.isClean()) {
                // without the mark nobody would know later that the process is older than its files
                marks.markPending(aTarget.address(), aTarget.appName(), PendingType.RESTART, null, clock.now());
            }
            return aPush.get();
        } catch (ReadableException e) {
            LOG.error("Not pushing {}", aTarget.appName(), e);
            return SendTaskResult.builder().statusCode(-500).text("Not pushed: " + e.getMessage()).build();
        }
    }

    public void signal(ServiceAddress aService, ServiceActionType aAction, Runnable aSend) {
        ServiceMark     mark   = null;
        ServiceSnapshot before = null;
        try (OperatorGate.Lease lease = gate.acquire(aService.label() + " is getting a signal", List.of(aService.key()))) {
            if (aAction == ServiceActionType.DOWN) {
                noteStopped(aService);
            } else {
                mark = findMark(aService);
            }
            if (mark != null) {
                before = view(aService);
            }
            aSend.run();
        }
        if (before != null) {
            watch(aService, mark, before);
        }
    }

    /** A rollout that comes while the process is ending must not take it for a running one. Never in the way of a stop. */
    private void noteStopped(ServiceAddress aService) {
        ServiceSnapshot snapshot = view(aService);
        if (snapshot != null && snapshot.isUp()) {
            marks.noteStoppedByHand(aService.key(), snapshot.process());
        }
    }

    private ServiceMark findMark(ServiceAddress aService) {
        try {
            return marks.find(aService.key()).orElse(null);
        } catch (RuntimeException e) {
            LOG.error("Cannot read the marks", e);
            return null;
        }
    }

    /** {@code null} when it is not clear which process is the old one: then the mark stays. */
    private ServiceSnapshot view(ServiceAddress aService) {
        try {
            ServiceSnapshot snapshot = agent.view(aService);
            return snapshot.isUp() || snapshot.isDown() ? snapshot : null;
        } catch (RolloutAgentException e) {
            LOG.warn("Cannot view {}", aService.label(), e);
            return null;
        }
    }

    /** One watch per service: a signal sent again only prolongs it. */
    private void watch(ServiceAddress aService, ServiceMark aMark, ServiceSnapshot aBefore) {
        Watch watch = new Watch(aService, aMark, aBefore);
        synchronized (watches) {
            Watch current = watches.get(aService.key());
            if (current != null && current.mark.equals(aMark)) {
                current.deadline = clock.now() + WATCH_FOR_MS;
                return;
            }
            // the one of an older mark sees that it is replaced and ends
            watch.deadline = clock.now() + WATCH_FOR_MS;
            watches.put(aService.key(), watch);
        }
        try {
            watchers.execute(() -> follow(watch));
        } catch (RuntimeException e) {
            LOG.error("Cannot follow {} after the signal, its mark stays", aService.label(), e);
            end(watch);
        }
    }

    private void follow(Watch aWatch) {
        try {
            while (isWanted(aWatch)) {
                clock.sleep(POLL_MS);
                ServiceSnapshot now = view(aWatch.service);
                if (now != null && now.isUp() && !(aWatch.before.pid() > 0 && now.process().equals(aWatch.before.process()))) {
                    // unless a push or a rollout has written it since
                    marks.clearIfSame(aWatch.mark);
                    return;
                }
            }
        } catch (RuntimeException e) {
            LOG.error("Cannot follow {} after the signal", aWatch.service.label(), e);
        } finally {
            end(aWatch);
        }
    }

    private boolean isWanted(Watch aWatch) {
        synchronized (watches) {
            if (watches.get(aWatch.service.key()) != aWatch) {
                return false;
            }
            if (clock.now() < aWatch.deadline) {
                return true;
            }
            // under the same lock: a signal that comes now starts a new watch
            watches.remove(aWatch.service.key());
        }
        LOG.info("{} has no new process after the signal, its mark stays", aWatch.service.label());
        return false;
    }

    private void end(Watch aWatch) {
        synchronized (watches) {
            watches.remove(aWatch.service.key(), aWatch);
        }
    }

    /** {@code deadline} is guarded by {@link #watches}. */
    private static final class Watch {
        private final ServiceAddress  service;
        private final ServiceMark     mark;
        private final ServiceSnapshot before;
        private long                  deadline;

        private Watch(ServiceAddress aService, ServiceMark aMark, ServiceSnapshot aBefore) {
            service = aService;
            mark    = aMark;
            before  = aBefore;
        }
    }
}
