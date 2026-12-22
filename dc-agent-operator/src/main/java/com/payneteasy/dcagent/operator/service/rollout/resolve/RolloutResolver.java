package com.payneteasy.dcagent.operator.service.rollout.resolve;

import com.payneteasy.dcagent.core.config.model.TaskType;
import com.payneteasy.dcagent.core.modules.zipachive.TempFile;
import com.payneteasy.dcagent.operator.service.app.IAppService;
import com.payneteasy.dcagent.operator.service.app.model.TApp;
import com.payneteasy.dcagent.operator.service.config.model.TAgentHost;
import com.payneteasy.dcagent.operator.service.rollout.yaml.ActivationSettings;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutDefinition;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutDurations;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutParser;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutParseResult;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutProblem;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutStep;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutStepType;
import com.payneteasy.dcagent.operator.service.taskcreate.ITaskCreateService;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Turns the app names of a rollout into tasks, hosts and services, and merges the settings of every
 * step. Reads only the operator's own files: used before a preview, by {@code /api/rollout/validate}
 * and by {@code check-rollout}.
 */
public class RolloutResolver {

    /** All previews kept for a run take several times as much, see PreviewCache. */
    private static final long MAX_ARCHIVES = 64L * 1024 * 1024;

    public static final Duration DEFAULT_TIMEOUT = Duration.ofMinutes(2);

    private static final Set<TaskType> DOCKER_TYPES = EnumSet.of(TaskType.DOCKER, TaskType.DOCKER_PUSH, TaskType.DOCKER_CHECK);

    private final IAppService                            appService;
    private final ITaskCreateService                     taskCreateService;
    private final Function<String, Optional<TAgentHost>> hosts;
    private final long maxArchives;

    /** @param aHosts {@code null} — there is no operator config, hosts are not checked */
    public RolloutResolver(IAppService aAppService, ITaskCreateService aTaskCreateService, Function<String, Optional<TAgentHost>> aHosts) {
        this(aAppService, aTaskCreateService, aHosts, MAX_ARCHIVES);
    }

    RolloutResolver(IAppService aAppService, ITaskCreateService aTaskCreateService, Function<String, Optional<TAgentHost>> aHosts, long aMaxArchives) {
        maxArchives       = aMaxArchives;
        appService        = aAppService;
        taskCreateService = aTaskCreateService;
        hosts             = aHosts;
    }

    public ResolvedRollout resolve(RolloutDefinition aDefinition) {
        return new Resolving(aDefinition).resolve();
    }

    /**
     * Problems of a file that could not be parsed, with those of the steps that could be read, so
     * that they are fixed in one go. Settings are not looked at: they may be what is broken.
     */
    public List<RolloutProblem> allProblems(RolloutParseResult aParsed) {
        Resolving resolving = new Resolving(new RolloutDefinition(aParsed.title(), null, ActivationSettings.EMPTY, Map.of(), Map.of(), aParsed.steps()));
        resolving.resolveTargets();
        resolving.checkSameService();
        List<RolloutProblem> all = new ArrayList<>(aParsed.problems());
        all.addAll(resolving.problems);
        all.sort(Comparator.comparingInt(RolloutProblem::line));
        return all;
    }

    /** One rollout: collects targets, problems and warnings. */
    private final class Resolving {

        private final RolloutDefinition        definition;
        private final Map<String, AppTarget>   targets  = new LinkedHashMap<>();
        private final Map<String, TaskArchive> archives = new HashMap<>();
        private final List<RolloutProblem>     problems = new ArrayList<>();
        private final List<RolloutProblem>     warnings = new ArrayList<>();
        private long                           archivesSize;

        private Resolving(RolloutDefinition aDefinition) {
            definition = aDefinition;
        }

        private ResolvedRollout resolve() {
            resolveTargets();
            checkSameService();
            checkTasksAreUsed();

            List<ResolvedStep> steps = new ArrayList<>();
            for (RolloutStep step : definition.steps()) {
                AppTarget target = step.type().hasApp() ? targets.get(step.app()) : null;
                if (target != null) {
                    steps.add(new ResolvedStep(step, target, settings(step, target), !step.settings().isEmpty()));
                } else if (!step.type().hasApp()) {
                    steps.add(new ResolvedStep(step, null, null, false));
                }
            }
            warnLeftStopped();
            return new ResolvedRollout(definition, targets, problems.isEmpty() ? steps : List.of(), problems, warnings);
        }

        private void resolveTargets() {
            Set<String> failed = new LinkedHashSet<>();
            for (RolloutStep step : definition.steps()) {
                if (!step.type().hasApp() || targets.containsKey(step.app()) || failed.contains(step.app())) {
                    continue;
                }
                AppTarget target = resolveTarget(step);
                if (target == null) {
                    failed.add(step.app());
                } else {
                    targets.put(step.app(), target);
                }
            }
        }

        private AppTarget resolveTarget(RolloutStep aStep) {
            List<String> names = appService.listAppNames();
            if (!names.contains(aStep.app())) {
                add(aStep, "No app '" + aStep.app() + "' in apps/" + SimilarNames.hint(aStep.app(), names));
                return null;
            }
            TApp app;
            try {
                app = appService.getApp(aStep.app());
            } catch (RuntimeException e) {
                add(aStep, "Cannot read apps/" + aStep.app() + ".yaml: " + rootMessage(e));
                return null;
            }
            if (app.getTaskType() != null && !DOCKER_TYPES.contains(app.getTaskType())) {
                add(aStep, "'" + aStep.app() + "' is " + app.getTaskType() + "; a rollout updates only DOCKER apps");
                return null;
            }
            if (app.getTaskName() == null || !RolloutParser.NAME.matcher(app.getTaskName()).matches() || app.getTaskHost() == null) {
                add(aStep, "apps/" + aStep.app() + ".yaml must have taskName and taskHost");
                return null;
            }

            String url = null;
            if (hosts != null) {
                Optional<TAgentHost> host = hosts.apply(app.getTaskHost());
                if (host.isEmpty()) {
                    add(aStep, "The host '" + app.getTaskHost() + "' of '" + aStep.app() + "' is not in the operator config");
                    return null;
                }
                url = host.get().getUrl();
            }
            TaskArchive archive = archive(aStep, app.getTaskName());
            return archive == null ? null : new AppTarget(aStep.app(), app.getTaskName(), app.getTaskHost(), url, archive);
        }

        /** Packed once per task: apps of one task share the bytes. */
        private TaskArchive archive(RolloutStep aStep, String aTaskName) {
            if (archives.containsKey(aTaskName)) {
                return archives.get(aTaskName);
            }
            TaskArchive archive = null;
            if (archivesSize > maxArchives) {
                archives.put(aTaskName, null);
                return null;
            }
            try (TempFile zip = taskCreateService.createTaskZipFile(aTaskName)) {
                archivesSize += zip.getFile().length();
                if (archivesSize > maxArchives) {
                    // a preview keeps them all until it is run
                    problems.add(new RolloutProblem(0, "The packed tasks of this rollout take more than " + maxArchives / 1024 / 1024
                            + " MiB together, '" + aTaskName + "' has " + zip.getFile().length() / 1024 / 1024 + " MiB; split the rollout or make the tasks smaller"));
                } else {
                    archive = TaskArchive.read(Files.readAllBytes(zip.getFile().toPath()));
                }
            } catch (IOException | RuntimeException e) {
                add(aStep, "The task '" + aTaskName + "' of '" + aStep.app() + "' cannot be sent: " + rootMessage(e));
            }
            archives.put(aTaskName, archive);
            return archive;
        }

        private void checkSameService() {
            Map<ServiceKey, String> seen = new HashMap<>();
            for (RolloutStep step : definition.steps()) {
                AppTarget target = step.app() == null ? null : targets.get(step.app());
                if (target == null) {
                    continue;
                }
                String first = seen.putIfAbsent(target.key(), step.app());
                if (first != null && !first.equals(step.app())) {
                    add(step, "'" + step.app() + "' and '" + first + "' are the same service " + target.serviceName() + " on " + target.host() + "; keep one of them");
                }
            }
        }

        private void checkTasksAreUsed() {
            Set<String> used = new LinkedHashSet<>();
            targets.values().forEach(it -> used.add(it.taskName()));
            // an app that could not be resolved may belong to any of the tasks
            boolean allResolved = definition.steps().stream().allMatch(it -> it.app() == null || targets.containsKey(it.app()));
            if (!allResolved) {
                return;
            }
            for (String task : definition.tasks().keySet()) {
                if (!used.contains(task)) {
                    problems.add(new RolloutProblem(definition.taskLines().get(task), "No step uses the task '" + task + "' from 'tasks'"
                            + "; tasks of this rollout: " + String.join(", ", used)));
                }
            }
        }

        private ActivationSettings settings(RolloutStep aStep, AppTarget aTarget) {
            ActivationSettings merged = aStep.settings()
                    .over(definition.tasks().getOrDefault(aTarget.taskName(), ActivationSettings.EMPTY))
                    .over(definition.defaults());

            if (aStep.type() == RolloutStepType.UPDATE && merged.activate() == null) {
                add(aStep, "No 'activate' for '" + aStep.app() + "'; set it in defaults, tasks." + aTarget.taskName()
                        + " or the step: HANGUP (svc -h, new process), TERMINATE (svc -t), STOP_START (stopped while files change), RELOAD (svc -h, same process)");
            }
            if (aStep.type() != RolloutStepType.STOP && merged.stable() == null) {
                add(aStep, "No 'verify.stable' for '" + aStep.app() + "'; set it in defaults.verify, tasks." + aTarget.taskName()
                        + ".verify or the step, e.g. 'verify: { stable: 5s }'");
            }
            Duration timeout = merged.timeout() == null ? DEFAULT_TIMEOUT : merged.timeout();
            if (merged.stable() != null && merged.stable().compareTo(timeout) >= 0) {
                add(aStep, "'verify.stable' (" + RolloutDurations.format(merged.stable()) + ") of '" + aStep.app() + "' must be shorter than 'verify.timeout' ("
                        + RolloutDurations.format(timeout) + ")");
            }
            return new ActivationSettings(merged.activate(), timeout, merged.stable());
        }

        private void warnLeftStopped() {
            Map<String, RolloutStep> stopped = new LinkedHashMap<>();
            for (RolloutStep step : definition.steps()) {
                if (step.type() == RolloutStepType.STOP) {
                    stopped.put(step.app(), step);
                } else if (step.type() == RolloutStepType.START) {
                    stopped.remove(step.app());
                }
            }
            stopped.values().forEach(it -> warnings.add(new RolloutProblem(it.line(), "'" + it.app() + "' is stopped and never started: it will stay stopped")));
        }

        private void add(RolloutStep aStep, String aMessage) {
            RolloutProblem problem = new RolloutProblem(aStep.line(), aMessage);
            if (!problems.contains(problem)) {
                problems.add(problem);
            }
        }
    }

    static String rootMessage(Throwable aError) {
        Throwable cause = aError;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
    }
}
