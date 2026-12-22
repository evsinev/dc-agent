package com.payneteasy.dcagent.operator.service.rollout.run;

import com.payneteasy.dcagent.operator.service.gate.OperatorGate;
import com.payneteasy.dcagent.operator.service.rollout.agent.IRolloutAgent;
import com.payneteasy.dcagent.operator.service.rollout.agent.RolloutClock;
import com.payneteasy.dcagent.operator.service.rollout.mark.ServiceMark;
import com.payneteasy.dcagent.operator.service.rollout.mark.ServiceMarkStore;
import com.payneteasy.dcagent.operator.service.rollout.plan.PlannedStep;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** Starts runs, one at a time, and answers for the current and the past ones. */
public class RolloutRuns {

    private static final Logger            LOG   = LoggerFactory.getLogger(RolloutRuns.class);
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    private final RunStore         store;
    private final ServiceMarkStore marks;
    private final IRolloutAgent    agent;
    private final RolloutClock     clock;

    /** The current run or the last one of this process. */
    private RolloutRun current;

    public RolloutRuns(RunStore aStore, ServiceMarkStore aMarks, IRolloutAgent aAgent, RolloutClock aClock) {
        store = aStore;
        marks = aMarks;
        agent = aAgent;
        clock = aClock;
    }

    /** At start-up: a run of the previous process will not go on. */
    public void markInterrupted() {
        for (RunSummary summary : store.list()) {
            if (!summary.status().isActive()) {
                continue;
            }
            store.find(summary.runId()).ifPresent(record -> {
                LOG.warn("The rollout run {} was interrupted by a restart of the operator", record.getRunId());
                List<StepRecord> steps = record.getSteps();
                for (int i = 0; i < steps.size(); i++) {
                    StepRecord step = steps.get(i);
                    if (step.getStatus() == StepStatus.RUNNING || step.getStatus() == StepStatus.PAUSED) {
                        step.setStatus(StepStatus.FAILED);
                        step.setStatusText("The operator was restarted during this step");
                        record.setMessage(RunMessages.stopped(steps, i, false));
                    }
                }
                record.setStatus(RunStatus.INTERRUPTED);
                record.setFinishedAt(clock.now());
                store.save(record);
            });
        }
    }

    public String newRunId() {
        return STAMP.format(Instant.ofEpochMilli(clock.now())) + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    /**
     * Saves the record and starts the thread.
     *
     * @param aLease released when the run ends; stays with the caller when this method throws
     */
    public synchronized void start(RunRecord aRecord, List<PlannedStep> aPlan, OperatorGate.Lease aLease) {
        RolloutRun run = new RolloutRun(aRecord, store, new RunControl(clock));
        // refuses the run when the history cannot be written
        store.save(aRecord);
        current = run;

        Thread thread = new Thread(() -> execute(run, aPlan, aLease), "rollout-" + aRecord.getRunId());
        thread.setDaemon(true);
        thread.start();
    }

    private void execute(RolloutRun aRun, List<PlannedStep> aPlan, OperatorGate.Lease aLease) {
        LOG.info("Rollout run {} started", aRun.runId());
        try (aLease) {
            new RolloutRunner(aRun, aPlan, agent, marks).execute();
        } catch (RuntimeException | Error e) {
            LOG.error("The rollout run {} has crashed", aRun.runId(), e);
            aRun.crashed(e);
        }
        LOG.info("Rollout run {} finished: {}", aRun.runId(), aRun.status());
        prune();
    }

    private void prune() {
        try {
            store.prune(marks.all().stream().map(ServiceMark::runId).filter(Objects::nonNull).collect(Collectors.toSet()));
        } catch (RuntimeException e) {
            LOG.error("Cannot remove old rollout runs", e);
        }
    }

    /** The run in progress. */
    public synchronized Optional<RunRecord> active() {
        return current != null && current.status().isActive() ? Optional.of(current.copy()) : Optional.empty();
    }

    public synchronized Optional<RunRecord> find(String aRunId) {
        if (current != null && current.runId().equals(aRunId)) {
            return Optional.of(current.copy());
        }
        return store.find(aRunId);
    }

    public List<RunSummary> list() {
        return store.list();
    }

    /** @return false when this is not the pause the run is at */
    public synchronized boolean continueRun(String aRunId, int aStepIndex) {
        if (!isActive(aRunId)) {
            return false;
        }
        List<StepRecord> steps = current.copy().getSteps();
        if (aStepIndex < 0 || aStepIndex >= steps.size() || steps.get(aStepIndex).getStatus() != StepStatus.PAUSED) {
            return false;
        }
        current.control().continueStep(aStepIndex);
        return true;
    }

    /** @return false when the run is not in progress */
    public synchronized boolean stopRun(String aRunId) {
        if (!isActive(aRunId)) {
            return false;
        }
        current.control().requestStop();
        return true;
    }

    private boolean isActive(String aRunId) {
        return current != null && current.runId().equals(aRunId) && current.status().isActive();
    }

    /** Names of apps of the run in progress. */
    public Set<String> activeApps() {
        return active().map(it -> it.getSteps().stream().map(StepRecord::getAppName).filter(Objects::nonNull).collect(Collectors.toSet())).orElse(Set.of());
    }
}
