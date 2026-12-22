package com.payneteasy.dcagent.operator.service.rollout.preview;

import com.payneteasy.dcagent.operator.service.checktext.CheckReport;
import com.payneteasy.dcagent.operator.service.rollout.agent.IRolloutAgent;
import com.payneteasy.dcagent.operator.service.rollout.agent.ObservedService;
import com.payneteasy.dcagent.operator.service.rollout.agent.RolloutAgentException;
import com.payneteasy.dcagent.operator.service.rollout.agent.RolloutClock;
import com.payneteasy.dcagent.operator.service.rollout.agent.ServiceObserver;
import com.payneteasy.dcagent.operator.service.rollout.plan.AppCheck;
import com.payneteasy.dcagent.operator.service.rollout.resolve.AppTarget;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/** Read-only calls to many agents at once. */
public class AgentCalls {

    private static final Logger LOG     = LoggerFactory.getLogger(AgentCalls.class);
    private static final int    THREADS = 16;

    private final IRolloutAgent       agent;
    private final ServiceObserver     observer;
    private final ExecutorService     executor;

    private final Map<String, CompletableFuture<AppCheck>> running = new HashMap<>();

    public AgentCalls(IRolloutAgent aAgent, RolloutClock aClock) {
        AtomicInteger number = new AtomicInteger();
        agent    = aAgent;
        observer = new ServiceObserver(aAgent, aClock);
        executor = Executors.newFixedThreadPool(THREADS, runnable -> {
            Thread thread = new Thread(runnable, "rollout-agent-call-" + number.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
    }

    /** By app name. */
    public Map<String, AppCheck> check(Collection<AppTarget> aTargets) {
        return all(aTargets, this::checkOne);
    }

    /** By app name. */
    public Map<String, ObservedService> observe(Collection<AppTarget> aTargets) {
        return all(aTargets, it -> observer.observe(it.address()));
    }

    /**
     * Like {@link #check}, but a check that is already on its way answers everybody who asks: rollouts
     * of the list share apps.
     *
     * @param aVersion the state of the repository the tasks were packed from
     */
    public Map<String, AppCheck> checkShared(Collection<AppTarget> aTargets, String aVersion) {
        Map<String, CompletableFuture<AppCheck>> futures = new LinkedHashMap<>();
        synchronized (running) {
            // a finished one is not reused: a push may have changed the host since
            running.values().removeIf(CompletableFuture::isDone);
            for (AppTarget target : aTargets) {
                futures.put(target.appName(), running.computeIfAbsent(target.appName() + " " + target.agentUrl() + " " + aVersion
                        , key -> CompletableFuture.supplyAsync(() -> checkOne(target), executor)));
            }
        }
        return join(futures);
    }

    private AppCheck checkOne(AppTarget aTarget) {
        try {
            CheckReport report = agent.check(aTarget);
            return AppCheck.of(report);
        } catch (RolloutAgentException e) {
            LOG.warn("Cannot check {}", aTarget.appName(), e);
            return AppCheck.failed(e.getMessage());
        }
    }

    private <T> Map<String, T> all(Collection<AppTarget> aTargets, Function<AppTarget, T> aCall) {
        Map<String, CompletableFuture<T>> futures = new LinkedHashMap<>();
        aTargets.forEach(it -> futures.put(it.appName(), CompletableFuture.supplyAsync(() -> aCall.apply(it), executor)));
        return join(futures);
    }

    private static <T> Map<String, T> join(Map<String, CompletableFuture<T>> aFutures) {
        Map<String, T> results = new LinkedHashMap<>();
        aFutures.forEach((app, future) -> results.put(app, future.join()));
        return results;
    }
}
