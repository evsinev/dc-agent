package com.payneteasy.dcagent.operator.service.rollout.yaml;

import org.snakeyaml.engine.v2.api.LoadSettings;
import org.snakeyaml.engine.v2.api.lowlevel.Compose;
import org.snakeyaml.engine.v2.exceptions.Mark;
import org.snakeyaml.engine.v2.exceptions.MarkedYamlEngineException;
import org.snakeyaml.engine.v2.exceptions.YamlEngineException;
import org.snakeyaml.engine.v2.nodes.MappingNode;
import org.snakeyaml.engine.v2.nodes.Node;
import org.snakeyaml.engine.v2.nodes.NodeTuple;
import org.snakeyaml.engine.v2.nodes.ScalarNode;
import org.snakeyaml.engine.v2.nodes.SequenceNode;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Reads a rollout file. Strict: an unknown or repeated key, a wrong type or a value out of range is
 * a problem, and all of them are reported at once with their lines — the author is usually an AI
 * agent that fixes the file from this list. Knows nothing about apps and agents.
 */
public class RolloutParser {

    public static final int MAX_BYTES = 32 * 1024;
    public static final int MAX_STEPS = 200;

    /** File names of apps and tasks: never a path. */
    public static final Pattern NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");

    private static final Pattern COMMIT = Pattern.compile("[0-9a-f]{7,40}");

    private static final int      MAX_TITLE   = 200;
    private static final int      MAX_PAUSE   = 1000;
    private static final Duration MIN_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration MAX_TIMEOUT = Duration.ofMinutes(15);
    private static final Duration MIN_STABLE  = Duration.ofSeconds(2);
    private static final Duration MAX_STABLE  = Duration.ofMinutes(5);
    private static final Duration MIN_WAIT    = Duration.ofSeconds(1);
    private static final Duration MAX_WAIT    = Duration.ofMinutes(60);

    private static final String TITLE    = "title";
    private static final String REQUIRES = "requires";
    private static final String DEFAULTS = "defaults";
    private static final String TASKS    = "tasks";
    private static final String STEPS    = "steps";
    private static final String COMMIT_KEY = "commit";
    private static final String ACTIVATE = "activate";
    private static final String VERIFY   = "verify";
    private static final String TIMEOUT  = "timeout";
    private static final String STABLE   = "stable";

    private static final String STEP_FORMS =
            "a step is one of: '- update: <app>', '- stop: <app>', '- start: <app>', '- pause: \"text\"', '- wait: 10s'";

    public RolloutParseResult parse(String aYaml) {
        return new Parsing().parse(aYaml);
    }

    /** One file: collects the problems. */
    private static final class Parsing {

        private final List<RolloutProblem> problems = new ArrayList<>();

        private RolloutParseResult parse(String aYaml) {
            if (aYaml.getBytes(UTF_8).length > MAX_BYTES) {
                add(0, "The file is larger than " + MAX_BYTES / 1024 + " KiB; split it into several rollouts");
                return invalid(null);
            }

            Optional<Node> root;
            try {
                root = new Compose(LoadSettings.builder().setLabel("rollout").build()).composeString(aYaml);
            } catch (MarkedYamlEngineException e) {
                add(e.getProblemMark().map(Parsing::line).orElse(0), "Not valid YAML: " + e.getProblem());
                return invalid(null);
            } catch (YamlEngineException e) {
                add(0, "Not valid YAML: " + e.getMessage());
                return invalid(null);
            }
            if (root.isEmpty()) {
                add(0, "The file is empty; expected keys: title, steps, and usually defaults");
                return invalid(null);
            }
            return parseRoot(root.get());
        }

        private RolloutParseResult parseRoot(Node aRoot) {
            Map<String, Entry> keys = mapping(aRoot, "the file", TITLE, REQUIRES, DEFAULTS, TASKS, STEPS);
            if (keys == null) {
                return invalid(null);
            }
            String title = parseTitle(aRoot, keys.get(TITLE));

            String commit = null;
            if (keys.containsKey(REQUIRES)) {
                commit = parseRequires(keys.get(REQUIRES));
            }

            ActivationSettings defaults = keys.containsKey(DEFAULTS)
                    ? parseSettings(keys.get(DEFAULTS).value, DEFAULTS)
                    : ActivationSettings.EMPTY;

            Map<String, ActivationSettings> tasks     = new LinkedHashMap<>();
            Map<String, Integer>            taskLines = new LinkedHashMap<>();
            if (keys.containsKey(TASKS)) {
                parseTasks(keys.get(TASKS).value, tasks, taskLines);
            }

            List<RolloutStep> steps = parseSteps(aRoot, keys.get(STEPS));
            if (!problems.isEmpty()) {
                return new RolloutParseResult(null, title, problems, steps);
            }
            return new RolloutParseResult(new RolloutDefinition(title, commit, defaults, tasks, taskLines, steps), title, List.of(), steps);
        }

        private RolloutParseResult invalid(String aTitle) {
            return new RolloutParseResult(null, aTitle, problems, List.of());
        }

        private String parseTitle(Node aRoot, Entry aTitle) {
            if (aTitle == null) {
                add(line(aRoot), "No 'title': add one line that says what is updated and why, e.g. 'title: deploy-agent 1.4.2'");
                return null;
            }
            return text(aTitle.value, TITLE, MAX_TITLE);
        }

        private String parseRequires(Entry aRequires) {
            Map<String, Entry> keys = mapping(aRequires.value, REQUIRES, COMMIT_KEY);
            if (keys == null) {
                return null;
            }
            Entry commit = keys.get(COMMIT_KEY);
            if (commit == null) {
                add(line(aRequires.key), "'requires' needs 'commit': the git commit this rollout was written for");
                return null;
            }
            String text = scalar(commit.value, "requires.commit");
            if (text != null && !COMMIT.matcher(text).matches()) {
                add(line(commit.value), "'requires.commit' must be 7 to 40 lowercase hex characters, got '" + shorten(text) + "'");
                return null;
            }
            return text;
        }

        private void parseTasks(Node aTasks, Map<String, ActivationSettings> aSettings, Map<String, Integer> aLines) {
            Map<String, Entry> keys = mapping(aTasks, TASKS);
            if (keys == null) {
                return;
            }
            keys.forEach((name, entry) -> {
                aSettings.put(name, parseSettings(entry.value, "tasks." + shorten(name)));
                aLines.put(name, line(entry.key));
            });
        }

        private ActivationSettings parseSettings(Node aNode, String aPath) {
            Map<String, Entry> keys = mapping(aNode, aPath, ACTIVATE, VERIFY);
            return keys == null ? ActivationSettings.EMPTY : settings(keys, aPath);
        }

        private ActivationSettings settings(Map<String, Entry> aKeys, String aPath) {
            ActivateType activate = null;
            if (aKeys.containsKey(ACTIVATE)) {
                activate = activate(aKeys.get(ACTIVATE).value, aPath + "." + ACTIVATE);
            }
            if (!aKeys.containsKey(VERIFY)) {
                return new ActivationSettings(activate, null, null);
            }
            String             path   = aPath + "." + VERIFY;
            Node               node   = aKeys.get(VERIFY).value;
            Map<String, Entry> verify = mapping(node, path, TIMEOUT, STABLE);
            if (verify == null) {
                return new ActivationSettings(activate, null, null);
            }
            Duration timeout = duration(verify.get(TIMEOUT), path + "." + TIMEOUT, MIN_TIMEOUT, MAX_TIMEOUT);
            Duration stable  = duration(verify.get(STABLE) , path + "." + STABLE , MIN_STABLE , MAX_STABLE);
            return new ActivationSettings(activate, timeout, stable);
        }

        private ActivateType activate(Node aNode, String aPath) {
            String text = scalar(aNode, aPath);
            if (text == null) {
                return null;
            }
            for (ActivateType type : ActivateType.values()) {
                if (type.name().equals(text)) {
                    return type;
                }
            }
            add(line(aNode), "'" + aPath + "' must be one of " + Arrays.toString(ActivateType.values()) + ", got '" + shorten(text) + "'");
            return null;
        }

        private List<RolloutStep> parseSteps(Node aRoot, Entry aSteps) {
            List<RolloutStep> steps = new ArrayList<>();
            if (aSteps == null) {
                add(line(aRoot), "No 'steps'; " + STEP_FORMS);
                return steps;
            }
            if (!(aSteps.value instanceof SequenceNode sequence)) {
                add(line(aSteps.value), "'steps' must be a list; " + STEP_FORMS);
                return steps;
            }
            if (sequence.getValue().isEmpty()) {
                add(line(sequence), "'steps' is empty; " + STEP_FORMS);
            }
            if (sequence.getValue().size() > MAX_STEPS) {
                add(line(sequence), "'steps' has " + sequence.getValue().size() + " items, the limit is " + MAX_STEPS);
                return steps;
            }
            Map<String, Integer> updates = new LinkedHashMap<>();
            for (Node node : sequence.getValue()) {
                RolloutStep step = parseStep(node);
                if (step == null) {
                    continue;
                }
                steps.add(step);
                if (step.type() == RolloutStepType.UPDATE) {
                    Integer first = updates.putIfAbsent(step.app(), step.line());
                    if (first != null) {
                        add(step.line(), "'" + step.app() + "' is already updated on line " + first + "; an app can be updated once in a rollout");
                    }
                }
            }
            if (problems.isEmpty() && steps.stream().noneMatch(it -> it.type().hasApp())) {
                add(line(sequence), "No step does anything with an app; " + STEP_FORMS);
            }
            return steps;
        }

        private RolloutStep parseStep(Node aNode) {
            if (!(aNode instanceof MappingNode)) {
                add(line(aNode), "Not a step; " + STEP_FORMS);
                return null;
            }
            Map<String, Entry> keys = mapping(aNode, "the step", stepKeys());
            if (keys == null) {
                return null;
            }
            List<RolloutStepType> types = EnumSet.allOf(RolloutStepType.class).stream()
                    .filter(it -> keys.containsKey(it.key()))
                    .toList();
            if (types.size() != 1) {
                add(line(aNode), (types.isEmpty() ? "The step does not say what to do; " : "The step has several actions, split it; ") + STEP_FORMS);
                return null;
            }

            RolloutStepType type  = types.get(0);
            Node            value = keys.get(type.key()).value;
            checkAllowed(type, keys);
            ActivationSettings settings = settings(keys, "the step");

            if (type.hasApp()) {
                String app = scalar(value, type.key());
                if (app == null) {
                    return null;
                }
                if (!NAME.matcher(app).matches()) {
                    add(line(value), "'" + type.key() + "' needs the name of a file in apps/ without '.yaml', got '" + shorten(app) + "'");
                    return null;
                }
                return new RolloutStep(line(aNode), type, app, null, null, settings);
            }
            if (type == RolloutStepType.PAUSE) {
                String text = text(value, type.key(), MAX_PAUSE);
                return text == null ? null : new RolloutStep(line(aNode), type, null, text, null, settings);
            }
            Duration wait = duration(keys.get(type.key()), type.key(), MIN_WAIT, MAX_WAIT);
            return wait == null ? null : new RolloutStep(line(aNode), type, null, null, wait, settings);
        }

        private void checkAllowed(RolloutStepType aType, Map<String, Entry> aKeys) {
            Entry activate = aKeys.get(ACTIVATE);
            if (activate != null && aType != RolloutStepType.UPDATE) {
                add(line(activate.key), "'activate' belongs to 'update'; a '" + aType.key() + "' step does not have it");
            }
            Entry verify = aKeys.get(VERIFY);
            if (verify != null && !aType.hasApp()) {
                add(line(verify.key), "A '" + aType.key() + "' step has nothing to verify; remove 'verify'");
            }
        }

        private static String[] stepKeys() {
            List<String> keys = EnumSet.allOf(RolloutStepType.class).stream().map(RolloutStepType::key).collect(Collectors.toList());
            keys.add(ACTIVATE);
            keys.add(VERIFY);
            return keys.toArray(new String[0]);
        }

        /** The entries of a mapping, {@code null} when it is not one. No allowed keys — any name is allowed. */
        private Map<String, Entry> mapping(Node aNode, String aPath, String... aAllowed) {
            if (!(aNode instanceof MappingNode mapping)) {
                add(line(aNode), "'" + aPath + "' must be a mapping" + (aAllowed.length == 0 ? " of names" : " with keys: " + String.join(", ", aAllowed)));
                return null;
            }
            Map<String, Entry> entries = new LinkedHashMap<>();
            for (NodeTuple tuple : mapping.getValue()) {
                String key = tuple.getKeyNode() instanceof ScalarNode scalar ? scalar.getValue() : null;
                int    line = line(tuple.getKeyNode());
                if (key == null) {
                    add(line, "A key of '" + aPath + "' must be a plain name");
                } else if (aAllowed.length > 0 && !Arrays.asList(aAllowed).contains(key)) {
                    add(line, unknownKey(key, aPath, aAllowed));
                } else if (aAllowed.length == 0 && !NAME.matcher(key).matches()) {
                    add(line, "'" + shorten(key) + "' in '" + aPath + "' is not a task name");
                } else if (entries.putIfAbsent(key, new Entry(tuple.getKeyNode(), tuple.getValueNode())) != null) {
                    add(line, "The key '" + shorten(key) + "' is repeated in '" + aPath + "'");
                }
            }
            return entries;
        }

        private static String unknownKey(String aKey, String aPath, String... aAllowed) {
            if ("log".equals(aKey) || "http".equals(aKey)) {
                return "'" + aKey + "' is not supported yet: only 'stable' and 'timeout' can be verified. Remove it, or add a 'pause' step and check by hand";
            }
            return "Unknown key '" + shorten(aKey) + "' in '" + aPath + "'; allowed: " + String.join(", ", aAllowed);
        }

        private Duration duration(Entry aEntry, String aPath, Duration aMin, Duration aMax) {
            if (aEntry == null) {
                return null;
            }
            String text = scalar(aEntry.value, aPath);
            if (text == null) {
                return null;
            }
            String             range  = RolloutDurations.format(aMin) + " to " + RolloutDurations.format(aMax);
            Optional<Duration> parsed = RolloutDurations.parse(text);
            if (parsed.isEmpty()) {
                add(line(aEntry.value), "'" + aPath + "' must be a duration like 45s, 2m or 1m30s (" + range + "), got '" + shorten(text) + "'");
                return null;
            }
            if (parsed.get().compareTo(aMin) < 0 || parsed.get().compareTo(aMax) > 0) {
                add(line(aEntry.value), "'" + aPath + "' must be " + range + ", got '" + shorten(text) + "'");
                return null;
            }
            return parsed.get();
        }

        private String text(Node aNode, String aPath, int aMaxLength) {
            String text = scalar(aNode, aPath);
            if (text != null && text.length() > aMaxLength) {
                add(line(aNode), "'" + aPath + "' is longer than " + aMaxLength + " characters");
                return null;
            }
            return text;
        }

        private String scalar(Node aNode, String aPath) {
            if (!(aNode instanceof ScalarNode scalar)) {
                add(line(aNode), "'" + aPath + "' must be a single value");
                return null;
            }
            String value = scalar.getValue().trim();
            if (value.isEmpty()) {
                add(line(aNode), "'" + aPath + "' is empty");
                return null;
            }
            return value;
        }

        private void add(int aLine, String aMessage) {
            problems.add(new RolloutProblem(aLine, aMessage));
        }

        private static int line(Node aNode) {
            return aNode.getStartMark().map(Parsing::line).orElse(0);
        }

        private static int line(Mark aMark) {
            return aMark.getLine() + 1;
        }

        private static String shorten(String aText) {
            return aText.length() <= 80 ? aText : aText.substring(0, 80) + "…";
        }
    }

    private record Entry(Node key, Node value) {
    }
}
