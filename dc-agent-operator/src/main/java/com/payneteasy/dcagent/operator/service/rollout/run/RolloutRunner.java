package com.payneteasy.dcagent.operator.service.rollout.run;

import com.payneteasy.dcagent.core.remote.agent.controlplane.model.ServiceActionType;
import com.payneteasy.dcagent.operator.service.checktext.CheckReport;
import com.payneteasy.dcagent.operator.service.error.ReadableException;
import com.payneteasy.dcagent.operator.service.rollout.agent.IRolloutAgent;
import com.payneteasy.dcagent.operator.service.rollout.agent.ObservedService;
import com.payneteasy.dcagent.operator.service.rollout.agent.RolloutAgentException;
import com.payneteasy.dcagent.operator.service.rollout.agent.ServiceObserver;
import com.payneteasy.dcagent.operator.service.rollout.agent.ServiceRunState;
import com.payneteasy.dcagent.operator.service.rollout.agent.ServiceSnapshot;
import com.payneteasy.dcagent.operator.service.rollout.mark.PendingType;
import com.payneteasy.dcagent.operator.service.rollout.resolve.ServiceKey;
import com.payneteasy.dcagent.operator.service.rollout.mark.ServiceMark;
import com.payneteasy.dcagent.operator.service.rollout.mark.ServiceMarkStore;
import com.payneteasy.dcagent.operator.service.rollout.plan.PlannedStep;
import com.payneteasy.dcagent.operator.service.rollout.plan.StepEffect;
import com.payneteasy.dcagent.operator.service.rollout.resolve.AppTarget;
import com.payneteasy.dcagent.operator.service.rollout.resolve.ServiceAddress;
import com.payneteasy.dcagent.operator.service.rollout.yaml.ActivateType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Executes a reviewed plan, step by step, on its own thread. Before a step the service must be in
 * the state the step was planned for. A mark is on disk before every change it is about, and is
 * removed only after the service is verified. The first failure ends the run: nothing is rolled
 * back and a stopped service is not started by itself.
 */
class RolloutRunner {

    private static final Logger LOG     = LoggerFactory.getLogger(RolloutRunner.class);
    private static final long   POLL_MS = 500;
    private static final int    MAX_LOG = 16_000;

    private final RolloutRun       run;
    private final List<PlannedStep> plan;
    private final IRolloutAgent    agent;
    private final ServiceMarkStore marks;
    private final RunControl       control;
    private final ServiceObserver  observer;
    /** The check right after a push of this run, for a later start: the one of the preview is outdated by it. */
    private final Map<ServiceKey, String> written = new HashMap<>();
    /** The process of a service that this run has verified, new or reloaded: it says nothing about the next one. */
    private final Map<ServiceKey, ServiceSnapshot.Process> verified = new HashMap<>();

    RolloutRunner(RolloutRun aRun, List<PlannedStep> aPlan, IRolloutAgent aAgent, ServiceMarkStore aMarks) {
        run      = aRun;
        plan     = List.copyOf(aPlan);
        agent    = aAgent;
        marks    = aMarks;
        control  = aRun.control();
        observer = new ServiceObserver(aAgent, control);
    }

    void execute() {
        for (int i = 0; i < plan.size(); i++) {
            PlannedStep step = plan.get(i);
            run.stepStarted(i);
            try {
                control.checkStop();
                run.stepFinished(i, executeStep(step, i));
            } catch (RunStoppedException e) {
                run.stepFailed(i, RunStatus.STOPPED, whatIsLeft(step, "Stopped by the user"), null);
                return;
            } catch (RolloutAgentException | StepFailedException | ReadableException e) {
                run.stepFailed(i, RunStatus.FAILED, whatIsLeft(step, e.getMessage()), logLines(step));
                return;
            } catch (RuntimeException e) {
                LOG.error("The rollout run {} has failed", run.runId(), e);
                run.stepFailed(i, RunStatus.FAILED, whatIsLeft(step, "Internal error, see the operator log"), logLines(step));
                return;
            }
        }
        run.done(forgetServicesLeftStopped());
    }

    private StepResult executeStep(PlannedStep aStep, int aIndex) {
        return switch (aStep.step().type()) {
            case PAUSE  -> pause(aIndex);
            case WAIT   -> waitTime(aStep, aIndex);
            case STOP   -> stop(aStep, aIndex);
            case UPDATE -> update(aStep, aIndex);
            case START  -> start(aStep, aIndex);
        };
    }

    //region pause and wait

    private StepResult pause(int aIndex) {
        run.paused(aIndex);
        while (!control.isContinued(aIndex)) {
            control.sleep(POLL_MS);
        }
        return StepResult.done("continued");
    }

    private StepResult waitTime(PlannedStep aStep, int aIndex) {
        long deadline = control.now() + aStep.step().duration().toMillis();
        for (long left = deadline - control.now(); left > 0; left = deadline - control.now()) {
            run.progress(aIndex, (left + 999) / 1000 + "s left");
            control.sleep(Math.min(left, POLL_MS));
        }
        return StepResult.done(null);
    }

    //endregion

    private StepResult stop(PlannedStep aStep, int aIndex) {
        checkExpected(aStep, aIndex);
        if (aStep.effect() == StepEffect.SKIP) {
            return StepResult.skipped(aStep.note());
        }
        stopService(aStep, aIndex);
        return StepResult.done(aStep.startLater() ? "stopped" : "stopped, stays stopped");
    }

    private StepResult update(PlannedStep aStep, int aIndex) {
        AppTarget target = aStep.target();
        checkSameFiles(aStep, aIndex);
        ObservedService service = checkExpected(aStep, aIndex);
        if (aStep.effect() == StepEffect.SKIP) {
            return StepResult.skipped(aStep.note());
        }
        if (aStep.effect() != StepEffect.WRITE_FILES && aStep.settings().activate() == ActivateType.RELOAD) {
            // before the files are written: they would stay without a reload
            checkReload(service.last());
        }
        if (aStep.effect() == StepEffect.WRITE_FILES) {
            push(aStep, aIndex, PendingType.RESTART);
            rememberFiles(aStep, aIndex);
            return StepResult.done("files written, the service is stopped");
        }

        ActivateType activate = aStep.settings().activate();
        if (activate == ActivateType.STOP_START) {
            stopService(aStep, aIndex);
        }
        if (aStep.writesFiles()) {
            push(aStep, aIndex, activate == ActivateType.RELOAD ? PendingType.RELOAD : PendingType.RESTART);
        }
        ServiceSnapshot before = agent.view(target.address());
        activate(aStep, aIndex, activate, before);
        marks.clear(target.key());
        if (aStep.writesFiles()) {
            rememberFiles(aStep, aIndex);
        }
        return StepResult.done(activate == ActivateType.RELOAD ? "reloaded" : "a new process runs");
    }

    private void activate(PlannedStep aStep, int aIndex, ActivateType aActivate, ServiceSnapshot aBefore) {
        ServiceAddress service = aStep.target().address();
        // without this answer an old process could be taken for a new one
        if (!aBefore.isUp() && (aActivate == ActivateType.RELOAD || !aBefore.isDown())) {
            throw new StepFailedException("Cannot tell which process is the current one: " + aBefore.describe());
        }
        if (aActivate == ActivateType.RELOAD) {
            checkReload(aBefore);
        }
        signal(service, aIndex, switch (aActivate) {
            case HANGUP, RELOAD -> ServiceActionType.HANGUP;
            case TERMINATE      -> ServiceActionType.TERMINATE;
            case STOP_START     -> ServiceActionType.UP;
        });
        if (aActivate == ActivateType.RELOAD) {
            verifier(aIndex).waitSameProcess(service, aBefore, aStep.settings());
            verified.put(aStep.target().key(), aBefore.process());
        } else {
            verified.put(aStep.target().key(), verifier(aIndex).waitNewProcess(service, aBefore, aStep.settings()));
        }
    }

    /** The same process is a success only for a reload, so it must be certain that nobody is stopping it. */
    private static void checkReload(ServiceSnapshot aNow) {
        if (aNow.mayBeStopping()) {
            throw new StepFailedException("Not reloaded: the service has a 'down' file, its agent cannot tell a process that is being stopped");
        }
    }

    private StepResult start(PlannedStep aStep, int aIndex) {
        ServiceAddress service = aStep.target().address();
        if (aStep.effect() == StepEffect.START) {
            checkSameFiles(aStep, aIndex);
        }
        ObservedService now = checkExpected(aStep, aIndex);
        if (aStep.effect() == StepEffect.SKIP) {
            ServiceSnapshot.Process process = verified.get(aStep.target().key());
            if (process != null && !process.equals(now.last().process())) {
                throw new StepFailedException("The process that this rollout has verified is gone, another one runs: " + now.last().describe());
            }
            if (process == null && now.last().mayBeStopping()) {
                throw new StepFailedException("The service already runs, but it has a 'down' file and its agent cannot tell whether the process is being stopped");
            }
            return StepResult.skipped(aStep.note());
        }
        ServiceSnapshot before = agent.view(service);
        if (!before.isDown()) {
            throw new StepFailedException("The service is not stopped any more: " + before.describe());
        }
        signal(service, aIndex, ServiceActionType.UP);
        verified.put(aStep.target().key(), verifier(aIndex).waitNewProcess(service, before, aStep.settings()));
        marks.clear(aStep.target().key());
        return StepResult.done("a new process runs");
    }

    private void stopService(PlannedStep aStep, int aIndex) {
        ServiceAddress service = aStep.target().address();
        run.progress(aIndex, "svc " + ServiceActionType.DOWN.getOption());
        ServiceSnapshot before = agent.view(service);
        if (!before.isUp() && !before.isDown()) {
            throw new StepFailedException("Cannot tell which process is the current one: " + before.describe());
        }
        announce(aStep.target().key(), () -> marks.markStopped(service, aStep.target().appName(), aStep.startLater(), run.runId(), control.now(), before.process()));
        agent.signal(service, ServiceActionType.DOWN);
        verifier(aIndex).waitStopped(service, aStep.settings());
    }

    private void push(PlannedStep aStep, int aIndex, PendingType aPending) {
        AppTarget target = aStep.target();
        run.progress(aIndex, "writing files");
        announce(aStep.target().key(), () -> marks.markPending(target.address(), target.appName(), aPending, run.runId(), control.now()));
        agent.push(target);
        run.filesWritten(aIndex);
    }

    /**
     * The mark goes to the disk before the change. Stop pressed until then, during a long check or
     * a slow disk, prevents the change, and the mark must not tell of it.
     */
    private void announce(ServiceKey aKey, Runnable aMark) {
        ServiceMark before = marks.find(aKey).orElse(null);
        aMark.run();
        if (control.isStopRequested()) {
            marks.restore(aKey, before);
            throw new RunStoppedException();
        }
    }

    private void signal(ServiceAddress aService, int aIndex, ServiceActionType aAction) {
        // the last moment to stop without a change
        announce(aService.key(), () -> marks.renew(aService.key(), run.runId()));
        run.progress(aIndex, "svc " + aAction.getOption());
        agent.signal(aService, aAction);
    }

    /** A check that is never clean must not keep a service down, hence not simply "no changes". */
    private void rememberFiles(PlannedStep aStep, int aIndex) {
        ServiceKey key = aStep.target().key();
        if (plan.stream().skip(aIndex + 1L).anyMatch(it -> it.effect() == StepEffect.START && it.target().key().equals(key))) {
            run.progress(aIndex, "checking the files for the start");
            CheckReport report = agent.check(aStep.target());
            if (!report.unknown().isEmpty()) {
                throw new StepFailedException("The files are written, but the check has lines this operator does not understand, so a later start could not be verified: "
                        + String.join(" | ", report.unknown()));
            }
            written.put(key, report.fingerprint());
        }
    }

    /** The user has agreed to these changes, not to whatever the host has become since. */
    private void checkSameFiles(PlannedStep aStep, int aIndex) {
        run.progress(aIndex, "checking the files");
        CheckReport report = agent.check(aStep.target());
        if (!report.unknown().isEmpty() || !Objects.equals(report.fingerprint(), written.getOrDefault(aStep.target().key(), aStep.checkHash()))) {
            throw new StepFailedException("The host has changed since the preview: the check is different now; a new preview is needed");
        }
    }

    private ObservedService checkExpected(PlannedStep aStep, int aIndex) {
        AppTarget   target  = aStep.target();
        PendingType pending = marks.find(target.key()).map(ServiceMark::pending).orElse(null);
        if (pending != aStep.expectedPending()) {
            throw new StepFailedException("Expected " + pendingText(aStep.expectedPending()) + ", but now there is " + pendingText(pending) + "; a new preview is needed");
        }
        run.progress(aIndex, "looking at the service");
        ObservedService service = observer.observe(target.address());
        if (marks.isStopping(target.key(), service.last())) {
            throw new StepFailedException("The service was told to stop and its process has not ended yet; restart it by hand if it never does");
        }
        // a loop is caught between two crashes or during one of its short lives
        boolean same = service.state() == aStep.expectedState()
                || aStep.expectedState() == ServiceRunState.RESTARTING && service.state() == ServiceRunState.RUNNING;
        if (!same) {
            throw new StepFailedException("The service was expected to be " + aStep.expectedState() + ", but it is " + service.state()
                    + " (" + service.detail() + "); a new preview is needed");
        }
        return service;
    }

    private static String pendingText(PendingType aPending) {
        return aPending == null ? "no pending restart" : "a pending " + aPending;
    }

    private ServiceVerifier verifier(int aIndex) {
        return new ServiceVerifier(agent, control, text -> run.progress(aIndex, text));
    }

    /** A message must not leave the user with a wrong idea of the host: say what the marks say. */
    private String whatIsLeft(PlannedStep aStep, String aMessage) {
        if (aStep.target() == null) {
            return aMessage;
        }
        try {
            ServiceMark mark = marks.find(aStep.target().key()).orElse(null);
            if (mark == null) {
                return aMessage;
            }
            String label = aStep.target().address().label();
            if (mark.stopped()) {
                return aMessage + ". " + label + " may be stopped by this rollout";
            }
            return aMessage + ". The files on " + label + " may already be new, and no new process is confirmed";
        } catch (RuntimeException e) {
            LOG.error("Cannot read the marks", e);
            return aMessage;
        }
    }

    private String logLines(PlannedStep aStep) {
        if (aStep.target() == null) {
            return null;
        }
        try {
            String lines = agent.view(aStep.target().address()).lastLogLines();
            return lines == null || lines.length() <= MAX_LOG ? lines : lines.substring(lines.length() - MAX_LOG);
        } catch (RuntimeException e) {
            LOG.warn("Cannot get the log of {}", aStep.target().address().label(), e);
            return null;
        }
    }

    /** Stopped on purpose by a rollout that has reached its end: not something left unfinished. */
    private boolean forgetServicesLeftStopped() {
        try {
            plan.stream().filter(it -> it.effect() == StepEffect.STOP).forEach(it -> marks.clearStopped(it.target().key()));
            return true;
        } catch (RuntimeException e) {
            LOG.error("Cannot remove the marks of the run {}", run.runId(), e);
            return false;
        }
    }

    record StepResult(StepStatus status, String text) {

        static StepResult done(String aText) {
            return new StepResult(StepStatus.DONE, aText);
        }

        static StepResult skipped(String aText) {
            return new StepResult(StepStatus.SKIPPED, aText);
        }
    }
}
