package com.payneteasy.dcagent.operator.service.rollout.run;

import com.payneteasy.dcagent.operator.service.rollout.agent.ServiceRunState;
import com.payneteasy.dcagent.operator.service.rollout.mark.ServiceMark;
import com.payneteasy.dcagent.operator.service.rollout.yaml.ActivateType;
import com.payneteasy.dcagent.operator.service.rollout.yaml.ActivationSettings;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutDefinition;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutDurations;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutParser;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutStep;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutStepType;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * The rest of an unfinished run as a one-off rollout. It is previewed like any other YAML, so it
 * has to be a sensible proposal, not a guarantee: every unfinished step, and for a service that the
 * run left stopped - its files first, then its start.
 */
public class ResumeYaml {

    /** What is known about a service now. */
    public record Service(ServiceRunState state, ServiceMark mark) {
    }

    /** Only for an app that the run had nothing but a stop for; the user sees it in the preview. */
    private static final Duration DEFAULT_STABLE = Duration.ofSeconds(5);

    private final Function<String, Service> services;

    /** @param aServices by app name; {@code null} when the app cannot be resolved any more */
    public ResumeYaml(Function<String, Service> aServices) {
        services = aServices;
    }

    /** @return empty when nothing is left to do; without the last apps when all of them do not fit into one rollout */
    public Optional<String> create(RunRecord aRecord, RolloutDefinition aDefinition) {
        List<RolloutStep> steps  = remaining(aRecord, aDefinition);
        boolean           isPart = false;
        while (!steps.isEmpty()) {
            String yaml = yaml(aRecord, aDefinition, steps, isPart);
            if (steps.size() <= RolloutParser.MAX_STEPS && yaml.getBytes(UTF_8).length <= RolloutParser.MAX_BYTES) {
                return Optional.of(yaml);
            }
            isPart = true;
            // all steps of an app: a stop must not be left without its start
            String last = steps.stream().map(RolloutStep::app).filter(Objects::nonNull).reduce((a, b) -> b).orElseThrow();
            steps.removeIf(it -> last.equals(it.app()));
            while (!steps.isEmpty() && !steps.get(steps.size() - 1).type().hasApp()) {
                steps.remove(steps.size() - 1);
            }
        }
        return Optional.empty();
    }

    private String yaml(RunRecord aRecord, RolloutDefinition aDefinition, List<RolloutStep> aSteps, boolean aPart) {
        StringBuilder yaml  = new StringBuilder();
        String        title = (aPart ? "Continue, a part: " : "Continue: ") + aRecord.getTitle().replaceFirst("^Continue(, a part)?: ", "");
        yaml.append("title: ").append(quote(title.length() > 200 ? title.substring(0, 200) : title)).append('\n');
        if (aDefinition.requiredCommit() != null) {
            yaml.append("requires: { commit: \"").append(aDefinition.requiredCommit()).append("\" }\n");
        }
        if (!aDefinition.defaults().isEmpty()) {
            yaml.append("defaults: ").append(inline(aDefinition.defaults())).append('\n');
        }
        appendTasks(yaml, aRecord, aDefinition, aSteps);
        yaml.append("steps:\n");
        aSteps.forEach(it -> appendStep(yaml, it));
        return yaml.toString();
    }

    private List<RolloutStep> remaining(RunRecord aRecord, RolloutDefinition aDefinition) {
        List<RolloutStep> remaining = new ArrayList<>();
        for (int i = 0; i < aDefinition.steps().size(); i++) {
            if (i >= aRecord.getSteps().size() || !aRecord.getSteps().get(i).getStatus().isFinished()) {
                remaining.add(aDefinition.steps().get(i));
            }
        }
        for (String app : remainingApps(aRecord, remaining)) {
            Service service = services.apply(app);
            if (service != null && service.mark() != null) {
                complete(app, service, aDefinition, remaining);
            }
        }
        // a pause or a wait has nothing to hold back any more
        while (!remaining.isEmpty() && !remaining.get(0).type().hasApp()) {
            remaining.remove(0);
        }
        return remaining;
    }

    /** Apps with unfinished steps, then the others of the run: a finished stop may have been waiting for a start. */
    private static List<String> remainingApps(RunRecord aRecord, List<RolloutStep> aRemaining) {
        List<String> apps = new ArrayList<>();
        aRemaining.stream().filter(it -> it.type().hasApp()).map(RolloutStep::app).forEach(apps::add);
        aRecord.getSteps().stream().map(StepRecord::getAppName).filter(Objects::nonNull).forEach(apps::add);
        return apps.stream().distinct().toList();
    }

    private static void complete(String aApp, Service aService, RolloutDefinition aDefinition, List<RolloutStep> aSteps) {
        ServiceMark mark      = aService.mark();
        int         start     = indexOf(aSteps, aApp, RolloutStepType.START);
        int         update    = indexOf(aSteps, aApp, RolloutStepType.UPDATE);
        // an agent that does not answer now: a start must not be lost, and one too many does nothing
        boolean     isStopped = aService.state() == ServiceRunState.STOPPED
                || aService.state() == ServiceRunState.UNKNOWN && (mark.stopped() || start >= 0);

        if (!isStopped) {
            // it runs already, a start would do nothing; an update brings what is pending
            if (start >= 0 && indexOf(aSteps, aApp, RolloutStepType.STOP) < 0) {
                aSteps.remove(start);
                update = indexOf(aSteps, aApp, RolloutStepType.UPDATE);
                if (update < 0) {
                    aSteps.add(start, updateStep(aApp, aDefinition));
                }
            } else if (update < 0 && mark.pending() != null) {
                aSteps.add(0, updateStep(aApp, aDefinition));
            }
            return;
        }
        if (mark.stopped() && mark.startLater() && start < 0) {
            start = update >= 0 ? update + 1 : 0;
            aSteps.add(start, new RolloutStep(0, RolloutStepType.START, aApp, null, null, verifyOf(aApp, aDefinition)));
        }
        if (mark.pending() != null && start >= 0 && (update < 0 || update > start)) {
            if (update >= 0) {
                aSteps.remove(update);
            }
            aSteps.add(start, updateStep(aApp, aDefinition));
        }
    }

    /** The original step with its settings, or a plain one. */
    private static RolloutStep updateStep(String aApp, RolloutDefinition aDefinition) {
        return aDefinition.steps().stream()
                .filter(it -> it.type() == RolloutStepType.UPDATE && aApp.equals(it.app()))
                .findFirst()
                .orElseGet(() -> new RolloutStep(0, RolloutStepType.UPDATE, aApp, null, null
                        , new ActivationSettings(ActivateType.HANGUP, null, null).over(verifyOf(aApp, aDefinition))));
    }

    /** For a step the author has not written: verified like the start and the update of this app that they have. */
    private static ActivationSettings verifyOf(String aApp, RolloutDefinition aDefinition) {
        ActivationSettings settings = settingsOf(aApp, RolloutStepType.START, aDefinition).over(settingsOf(aApp, RolloutStepType.UPDATE, aDefinition));
        boolean            isNew    = aDefinition.steps().stream().noneMatch(it -> it.type() != RolloutStepType.STOP && aApp.equals(it.app()));
        // no value of its own is fine for a known step: it comes from 'defaults' or 'tasks', and they are copied
        Duration           stable   = isNew && aDefinition.defaults().stable() == null ? DEFAULT_STABLE : settings.stable();
        return new ActivationSettings(null, settings.timeout(), stable);
    }

    private static ActivationSettings settingsOf(String aApp, RolloutStepType aType, RolloutDefinition aDefinition) {
        int index = indexOf(aDefinition.steps(), aApp, aType);
        return index < 0 ? ActivationSettings.EMPTY : aDefinition.steps().get(index).settings();
    }

    private static int indexOf(List<RolloutStep> aSteps, String aApp, RolloutStepType aType) {
        for (int i = 0; i < aSteps.size(); i++) {
            if (aSteps.get(i).type() == aType && aApp.equals(aSteps.get(i).app())) {
                return i;
            }
        }
        return -1;
    }

    private static void appendTasks(StringBuilder aYaml, RunRecord aRecord, RolloutDefinition aDefinition, List<RolloutStep> aSteps) {
        List<String> apps  = aSteps.stream().map(RolloutStep::app).filter(Objects::nonNull).toList();
        List<String> tasks = aRecord.getSteps().stream()
                .filter(it -> it.getAppName() != null && apps.contains(it.getAppName()))
                .map(StepRecord::getTaskName)
                .distinct()
                .filter(aDefinition.tasks()::containsKey)
                .toList();
        if (tasks.isEmpty()) {
            return;
        }
        aYaml.append("tasks:\n");
        for (Map.Entry<String, ActivationSettings> task : aDefinition.tasks().entrySet()) {
            if (tasks.contains(task.getKey())) {
                aYaml.append("  ").append(quote(task.getKey())).append(": ").append(inline(task.getValue())).append('\n');
            }
        }
    }

    private static void appendStep(StringBuilder aYaml, RolloutStep aStep) {
        aYaml.append("  - ").append(aStep.type().key()).append(": ").append(switch (aStep.type()) {
            case PAUSE -> quote(aStep.text());
            case WAIT  -> RolloutDurations.format(aStep.duration());
            default    -> quote(aStep.app());
        }).append('\n');
        ActivationSettings settings = aStep.settings();
        if (settings.activate() != null) {
            aYaml.append("    activate: ").append(settings.activate()).append('\n');
        }
        if (settings.timeout() != null || settings.stable() != null) {
            aYaml.append("    verify: ").append(verify(settings)).append('\n');
        }
    }

    private static String inline(ActivationSettings aSettings) {
        List<String> parts = new ArrayList<>();
        if (aSettings.activate() != null) {
            parts.add("activate: " + aSettings.activate());
        }
        if (aSettings.timeout() != null || aSettings.stable() != null) {
            parts.add("verify: " + verify(aSettings));
        }
        return "{ " + String.join(", ", parts) + " }";
    }

    private static String verify(ActivationSettings aSettings) {
        List<String> parts = new ArrayList<>();
        if (aSettings.timeout() != null) {
            parts.add("timeout: " + RolloutDurations.format(aSettings.timeout()));
        }
        if (aSettings.stable() != null) {
            parts.add("stable: " + RolloutDurations.format(aSettings.stable()));
        }
        return "{ " + String.join(", ", parts) + " }";
    }

    /** A plain name as it is, anything else as a double-quoted YAML string. */
    private static String quote(String aText) {
        if (aText.matches("[A-Za-z][A-Za-z0-9._-]*") && !aText.matches("(?i)y|n|yes|no|on|off|true|false|null")) {
            return aText;
        }
        StringBuilder quoted = new StringBuilder("\"");
        for (char c : aText.toCharArray()) {
            switch (c) {
                case '"'  -> quoted.append("\\\"");
                case '\\' -> quoted.append("\\\\");
                case '\n' -> quoted.append("\\n");
                case '\t' -> quoted.append("\\t");
                default   -> {
                    if (c < ' ' || c == 0x7f || c == 0x85 || c == 0x2028 || c == 0x2029) {
                        quoted.append(String.format("\\u%04x", (int) c));
                    } else {
                        quoted.append(c);
                    }
                }
            }
        }
        return quoted.append('"').toString();
    }
}
