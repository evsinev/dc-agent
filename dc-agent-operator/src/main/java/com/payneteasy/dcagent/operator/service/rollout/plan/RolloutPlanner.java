package com.payneteasy.dcagent.operator.service.rollout.plan;

import com.payneteasy.dcagent.operator.service.checktext.CheckOperation;
import com.payneteasy.dcagent.operator.service.checktext.CheckOperationType;
import com.payneteasy.dcagent.operator.service.checktext.CheckReport;
import com.payneteasy.dcagent.operator.service.rollout.agent.ObservedService;
import com.payneteasy.dcagent.operator.service.rollout.agent.ServiceRunState;
import com.payneteasy.dcagent.operator.service.rollout.agent.ServiceSnapshot;
import com.payneteasy.dcagent.operator.service.rollout.mark.PendingType;
import com.payneteasy.dcagent.operator.service.rollout.resolve.AppTarget;
import com.payneteasy.dcagent.operator.service.rollout.resolve.ResolvedRollout;
import com.payneteasy.dcagent.operator.service.rollout.resolve.ResolvedStep;
import com.payneteasy.dcagent.operator.service.rollout.yaml.ActivateType;
import com.payneteasy.dcagent.operator.service.rollout.yaml.ActivationSettings;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutDurations;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutProblem;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutStep;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutStepType;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Decides what every step will do, walking the steps in order from the state the services are in
 * now: a step sees the effect of the ones before it. Asks nobody and changes nothing.
 */
public class RolloutPlanner {

    /**
     * @param aChecks   by app name; only apps with an update or a start need one
     * @param aServices by app name
     * @param aPending  by app name, no entry — nothing is pending
     */
    public RolloutPlan plan(ResolvedRollout aRollout, Map<String, AppCheck> aChecks, Map<String, ObservedService> aServices, Map<String, PendingType> aPending) {
        return new Planning(aRollout, aChecks, aServices, aPending).plan();
    }

    /** A service while the steps are walked. */
    private static final class Simulated {
        private ServiceRunState    state;
        private PendingType        pending;
        /** An update of this rollout has gone through while the service was stopped. */
        /** Settings of that update: its checks happen at the start. */
        private ActivationSettings moved = ActivationSettings.EMPTY;

        private boolean stoppedHere;
        private boolean wasStopped;
        private boolean files;
        private boolean activated;
        private boolean started;
    }

    private static final class Planning {

        private final ResolvedRollout              rollout;
        private final Map<String, AppCheck>        checks;
        private final Map<String, ObservedService> services;
        private final Map<String, Simulated>       simulated = new LinkedHashMap<>();
        private final List<PlannedStep>            steps     = new ArrayList<>();
        private final List<RolloutProblem>         problems;
        private final List<RolloutProblem>         warnings;
        private final ChangeGroups                 changes   = new ChangeGroups();

        private Planning(ResolvedRollout aRollout, Map<String, AppCheck> aChecks, Map<String, ObservedService> aServices, Map<String, PendingType> aPending) {
            rollout  = aRollout;
            checks   = aChecks;
            services = aServices;
            problems = new ArrayList<>(aRollout.problems());
            warnings = new ArrayList<>(aRollout.warnings());
            aRollout.targets().keySet().forEach(app -> {
                Simulated service = new Simulated();
                service.state   = aServices.get(app).state();
                service.pending = aPending.get(app);
                simulated.put(app, service);
            });
        }

        private RolloutPlan plan() {
            for (int i = 0; i < rollout.steps().size(); i++) {
                ResolvedStep step = rollout.steps().get(i);
                steps.add(switch (step.step().type()) {
                    case PAUSE  -> simple(step, StepEffect.PAUSE);
                    case WAIT   -> simple(step, StepEffect.WAIT);
                    case STOP   -> stop(step, i);
                    case UPDATE -> update(step, i);
                    case START  -> start(step);
                });
            }
            warnAboutImages();
            return new RolloutPlan(steps, changes.build(), problems, warnings, summary());
        }

        private static PlannedStep simple(ResolvedStep aStep, StepEffect aEffect) {
            return new PlannedStep(aStep.step(), aEffect, null, null, false, null, null, null, false, false, false, 0, null);
        }

        private PlannedStep stop(ResolvedStep aStep, int aIndex) {
            Simulated service = simulated.get(aStep.step().app());
            if (service.state == ServiceRunState.UNKNOWN) {
                return unknown(aStep);
            }
            if (service.state == ServiceRunState.STOPPED) {
                return planned(aStep, StepEffect.SKIP, service, aStep.settings(), null, "already stopped");
            }
            PlannedStep planned = planned(aStep, StepEffect.STOP, service, aStep.settings(), null, null)
                    .withStartLater(hasLater(aStep, aIndex, RolloutStepType.START));
            service.state       = ServiceRunState.STOPPED;
            service.stoppedHere = true;
            service.wasStopped  = true;
            return planned;
        }

        private PlannedStep update(ResolvedStep aStep, int aIndex) {
            AppTarget   target  = aStep.target();
            Simulated   service = simulated.get(target.appName());
            CheckReport report  = report(aStep);
            if (report == null) {
                return planned(aStep, StepEffect.SKIP, service, aStep.settings(), null, "the check has failed");
            }
            if (service.state == ServiceRunState.UNKNOWN) {
                return unknown(aStep);
            }
            if (report.hasChanges()) {
                changes.add(target, report.operations());
            }
            if (service.state == ServiceRunState.STOPPED) {
                return updateStopped(aStep, aIndex, service, report);
            }
            if (!report.hasChanges() && service.pending == null) {
                return planned(aStep, StepEffect.SKIP, service, aStep.settings(), report
                        , service.state == ServiceRunState.RESTARTING ? "no changes, but the service restarts in a loop" : "no changes");
            }

            if (aStep.settings().activate() == ActivateType.RELOAD) {
                checkReload(aStep, service, report);
            }
            String      note    = service.state == ServiceRunState.RESTARTING ? "now it restarts in a loop" : null;
            PlannedStep planned = planned(aStep, report.hasChanges() ? StepEffect.UPDATE : StepEffect.ACTIVATE, service, aStep.settings(), report, note)
                    .withStartLater(true);
            service.state     = ServiceRunState.RUNNING;
            service.pending   = null;
            service.files     = service.files || report.hasChanges();
            service.activated = true;
            return planned;
        }

        private PlannedStep updateStopped(ResolvedStep aStep, int aIndex, Simulated aService, CheckReport aReport) {
            RolloutStep step      = aStep.step();
            boolean     willStart = hasLater(aStep, aIndex, RolloutStepType.START);
            if (aReport.hasChanges() && !willStart) {
                add(problems, step, "'" + step.app() + "' is stopped, so an update would not reach a running service; add '- start: " + step.app() + "' after this step");
            }
            if (!aReport.hasChanges() && !willStart) {
                add(warnings, step, "'" + step.app() + "' is stopped and this rollout does not start it");
            }
            StepEffect  effect  = aReport.hasChanges() ? StepEffect.WRITE_FILES : StepEffect.SKIP;
            PlannedStep planned = planned(aStep, effect, aService, aStep.settings(), aReport
                    , aReport.hasChanges() ? "the service is stopped; checked after its start" : "no changes, the service is stopped");
            if (aReport.hasChanges()) {
                aService.pending = PendingType.RESTART;
                aService.files   = true;
            }
            aService.moved   = step.settings();
            return planned;
        }

        private PlannedStep start(ResolvedStep aStep) {
            RolloutStep        step     = aStep.step();
            Simulated          service  = simulated.get(step.app());
            ActivationSettings settings = startSettings(aStep, service);
            if (service.state == ServiceRunState.UNKNOWN) {
                return unknown(aStep);
            }
            if (service.state != ServiceRunState.STOPPED) {
                if (service.state == ServiceRunState.RESTARTING) {
                    add(problems, step, "'" + step.app() + "' already runs and restarts in a loop, a start changes nothing; use '- update: " + step.app() + "'");
                } else if (service.pending != null) {
                    add(problems, step, "'" + step.app() + "' already runs, with files it has not read; use '- update: " + step.app() + "'");
                } else if (!service.activated && !service.started && services.get(step.app()).last().mayBeStopping()) {
                    add(problems, step, "'" + step.app() + "' already runs, but its service has a 'down' file and the agent cannot tell whether the process is being stopped; remove this step");
                }
                return planned(aStep, StepEffect.SKIP, service, settings, null, "already running");
            }

            CheckReport report = report(aStep);
            // what this rollout has written itself is no surprise
            boolean     dirty  = report != null && report.hasChanges() && !service.files;
            if (dirty && service.pending != null) {
                add(problems, step, "The files of '" + step.app() + "' may be half-written and differ from the task; add '- update: " + step.app() + "' before the start");
            } else if (dirty) {
                add(warnings, step, "'" + step.app() + "' has changes that this rollout does not write: it starts with the files that are on the host");
            }
            PlannedStep planned = planned(aStep, StepEffect.START, service, settings, null, null);
            if (report != null) {
                // a start must not bring files to life that the user has not seen
                planned = planned.withCheck(report);
            }
            service.state       = ServiceRunState.RUNNING;
            service.pending     = null;
            service.stoppedHere = false;
            service.moved       = ActivationSettings.EMPTY;
            service.started     = true;
            return planned;
        }

        /** The checks of an update made while the service was stopped, unless the start has its own. */
        private ActivationSettings startSettings(ResolvedStep aStep, Simulated aService) {
            ActivationSettings settings = aStep.step().settings().over(aService.moved).over(aStep.settings());
            if (settings.stable().compareTo(settings.timeout()) >= 0) {
                add(problems, aStep.step(), "'verify.stable' (" + RolloutDurations.format(settings.stable()) + ") must be shorter than 'verify.timeout' ("
                        + RolloutDurations.format(settings.timeout()) + ")");
            }
            return settings;
        }

        private void checkReload(ResolvedStep aStep, Simulated aService, CheckReport aReport) {
            RolloutStep step = aStep.step();
            if (aService.state == ServiceRunState.RESTARTING) {
                add(problems, step, "'" + step.app() + "' restarts in a loop, there is no process to reload; use 'activate: HANGUP'");
            }
            ServiceSnapshot last = services.get(step.app()).last();
            if (last != null && last.hasDownFile()) {
                add(problems, step, "The service of '" + step.app() + "' has a 'down' file, its agent cannot tell a process that is being stopped, so RELOAD cannot be verified; use 'activate: HANGUP'");
            }
            if (aService.pending == PendingType.RESTART) {
                add(problems, step, "'" + step.app() + "' already waits for a restart from an earlier push, RELOAD is not enough; use 'activate: HANGUP'");
            }
            List<String> paths = aReport.operations().stream()
                    .filter(it -> !isSeenByRunningContainer(it, aStep.target()))
                    .map(CheckOperation::path)
                    .distinct()
                    .toList();
            if (!paths.isEmpty()) {
                add(problems, step, "RELOAD is not enough for '" + step.app() + "': a running container does not see the change of " + String.join(", ", paths)
                        + "; use 'activate: HANGUP'");
            }
        }

        /** Only what is certain: files inside a mounted directory, and owner or mode of a directory. */
        private static boolean isSeenByRunningContainer(CheckOperation aOperation, AppTarget aTarget) {
            return aOperation.type() == CheckOperationType.CHANGE_ATTRIBUTES && aOperation.path().startsWith("/")
                    && !aOperation.path().endsWith("/run")
                    || aTarget.archive().configDirs().stream().anyMatch(it -> aOperation.path().startsWith(it + "/"))
                    && !aTarget.archive().isMountedAlone(aOperation.path());
        }

        /** The report of the app; {@code null} with a problem when it cannot be relied on. */
        private CheckReport report(ResolvedStep aStep) {
            AppCheck check = checks.get(aStep.step().app());
            if (check.error() != null) {
                add(problems, aStep.step(), "Cannot check '" + aStep.step().app() + "': " + check.error());
                return null;
            }
            if (!check.report().unknown().isEmpty()) {
                add(problems, aStep.step(), "The check of '" + aStep.step().app() + "' has lines this operator does not understand: "
                        + String.join(" | ", check.report().unknown()));
                return null;
            }
            return check.report();
        }

        private PlannedStep unknown(ResolvedStep aStep) {
            String app = aStep.step().app();
            add(problems, aStep.step(), "Cannot work with the service " + aStep.target().address().label() + " of '" + app + "': " + services.get(app).detail()
                    + ". A new service is created by a push from the App page first");
            return planned(aStep, StepEffect.SKIP, simulated.get(app), aStep.settings(), null, "the state of the service is not known");
        }

        private static PlannedStep planned(ResolvedStep aStep, StepEffect aEffect, Simulated aService, ActivationSettings aSettings, CheckReport aReport, String aNote) {
            boolean runChanges = aReport != null && aReport.operations().stream().anyMatch(it -> ChangeGroups.isRunFile(it, aStep.target()));
            return new PlannedStep(aStep.step(), aEffect, aStep.target(), aSettings, aStep.overridden(), aService.state, aService.pending
                    , aReport == null ? null : aReport.fingerprint(), aReport != null && aReport.hasChanges(), false, runChanges
                    , aReport == null ? 0 : aReport.operations().size(), aNote);
        }

        private boolean hasLater(ResolvedStep aStep, int aIndex, RolloutStepType aType) {
            return rollout.steps().stream().skip(aIndex + 1L).map(ResolvedStep::step)
                    .anyMatch(it -> it.type() == aType && aStep.step().app().equals(it.app()));
        }

        private void warnAboutImages() {
            List<PlannedStep> withRun = steps.stream().filter(PlannedStep::runChanges).toList();
            if (withRun.isEmpty()) {
                return;
            }
            int     first     = steps.indexOf(withRun.get(0));
            boolean hasPause  = steps.stream().skip(first).anyMatch(it -> it.effect() == StepEffect.PAUSE);
            String  advice    = "";
            if (withRun.size() > 1) {
                advice = hasPause ? "; at the pause look whether the app itself works" : "; add a 'pause' step after the first host to look at the app itself";
            }
            add(warnings, withRun.get(0).step(), "'run' changes (the image or its arguments). While an image is being pulled the process already counts as running" + advice);
        }

        private String summary() {
            List<String> parts   = new ArrayList<>();
            addPart(parts, "update %d %s"   , simulated.values().stream().filter(it -> it.files).count());
            addPart(parts, "restart %d %s"  , simulated.values().stream().filter(it -> !it.files && (it.activated || it.wasStopped && it.started)).count());
            addPart(parts, "start %d %s"    , simulated.values().stream().filter(it -> !it.files && !it.activated && !it.wasStopped && it.started).count());
            long stopped = simulated.values().stream().filter(it -> it.stoppedHere).count();
            if (stopped > 0) {
                parts.add("leave " + stopped + " stopped");
            }
            return String.join(", ", parts);
        }

        private static void addPart(List<String> aParts, String aFormat, long aCount) {
            if (aCount > 0) {
                aParts.add(aFormat.formatted(aCount, aCount == 1 ? "app" : "apps"));
            }
        }

        private static void add(List<RolloutProblem> aList, RolloutStep aStep, String aMessage) {
            RolloutProblem problem = new RolloutProblem(aStep.line(), aMessage);
            if (!aList.contains(problem)) {
                aList.add(problem);
            }
        }
    }
}
