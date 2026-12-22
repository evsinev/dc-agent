package com.payneteasy.dcagent.operator.service.rollout.yaml;

import org.junit.Test;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

public class RolloutParserTest {

    private final RolloutParser parser = new RolloutParser();

    private List<String> problems(String aYaml) {
        RolloutParseResult result = parser.parse(aYaml);
        assertThat(result.isValid()).isEqualTo(result.problems().isEmpty());
        return result.problems().stream().map(it -> it.line() + ": " + it.message()).toList();
    }

    private static String withStep(String aStep) {
        return "title: t\nsteps:\n  - " + aStep + "\n";
    }

    @Test
    public void a_full_file() {
        RolloutParseResult result = parser.parse("""
                title: billing
                requires: { commit: 7312345 }
                defaults:
                  activate: HANGUP
                  verify: { timeout: 2m, stable: 5s }
                tasks:
                  billing-api: { activate: STOP_START }
                steps:
                  - stop: worker-1
                  - update: api-1
                    activate: TERMINATE
                    verify: { stable: 1m30s }
                  - pause: "Check the API"
                  - wait: 10s
                  - start: worker-1
                """);

        assertThat(result.problems()).isEmpty();
        RolloutDefinition definition = result.definition();
        assertThat(definition.title()).isEqualTo("billing");
        // digits only: a YAML integer for other parsers
        assertThat(definition.requiredCommit()).isEqualTo("7312345");
        assertThat(definition.tasks()).containsOnlyKeys("billing-api");
        assertThat(definition.taskLines()).containsEntry("billing-api", 7);
        assertThat(definition.steps()).extracting(RolloutStep::type).containsExactly(
                RolloutStepType.STOP, RolloutStepType.UPDATE, RolloutStepType.PAUSE, RolloutStepType.WAIT, RolloutStepType.START);

        RolloutStep update = definition.steps().get(1);
        assertThat(update.line()).isEqualTo(10);
        assertThat(update.settings().over(definition.tasks().get("billing-api")).over(definition.defaults()))
                .isEqualTo(new ActivationSettings(ActivateType.TERMINATE, Duration.ofMinutes(2), Duration.ofSeconds(90)));
    }

    @Test
    public void all_problems_are_reported_at_once_with_their_lines() {
        assertThat(problems("""
                titel: billing
                defaults:
                  activate: hangup
                  verify: { stable: 1s, timeout: soon }
                steps:
                  - update: ../api
                  - restart: api-1
                  - update: api-2
                    stop: api-3
                  - update: api-2
                  - update: api-2
                """)).containsExactly(
                  "1: Unknown key 'titel' in 'the file'; allowed: title, requires, defaults, tasks, steps"
                , "1: No 'title': add one line that says what is updated and why, e.g. 'title: deploy-agent 1.4.2'"
                , "3: 'defaults.activate' must be one of [HANGUP, TERMINATE, STOP_START, RELOAD], got 'hangup'"
                , "4: 'defaults.verify.timeout' must be a duration like 45s, 2m or 1m30s (5s to 15m), got 'soon'"
                , "4: 'defaults.verify.stable' must be 2s to 5m, got '1s'"
                , "6: 'update' needs the name of a file in apps/ without '.yaml', got '../api'"
                , "7: Unknown key 'restart' in 'the step'; allowed: update, stop, start, pause, wait, activate, verify"
                , "7: The step does not say what to do; a step is one of: '- update: <app>', '- stop: <app>', '- start: <app>', '- pause: \"text\"', '- wait: 10s'"
                , "8: The step has several actions, split it; a step is one of: '- update: <app>', '- stop: <app>', '- start: <app>', '- pause: \"text\"', '- wait: 10s'"
                , "11: 'api-2' is already updated on line 10; an app can be updated once in a rollout"
        );
    }

    @Test
    public void log_and_http_checks_are_refused_with_the_way_out() {
        assertThat(problems("title: t\ndefaults:\n  verify: { http: \"http://127.0.0.1/health\" }\nsteps:\n  - update: a\n"))
                .containsExactly("3: 'http' is not supported yet: only 'stable' and 'timeout' can be verified. Remove it, or add a 'pause' step and check by hand");
    }

    @Test
    public void activate_and_verify_belong_to_their_steps() {
        assertThat(problems("title: t\nsteps:\n  - stop: a\n    activate: HANGUP\n  - pause: x\n    verify: { stable: 5s }\n"))
                .containsExactly(
                          "4: 'activate' belongs to 'update'; a 'stop' step does not have it"
                        , "6: A 'pause' step has nothing to verify; remove 'verify'");
    }

    @Test
    public void broken_yaml_names_the_line() {
        assertThat(problems("title: t\nsteps:\n  - update: [\n")).singleElement().asString().matches("\\d: Not valid YAML: .+");
    }

    @Test
    public void not_a_mapping_an_empty_file_and_a_repeated_key() {
        assertThat(problems("")).singleElement().asString().contains("The file is empty");
        assertThat(problems("- a\n")).singleElement().asString().contains("'the file' must be a mapping with keys");
        assertThat(problems("title: a\ntitle: b\nsteps:\n  - update: a\n")).containsExactly("2: The key 'title' is repeated in 'the file'");
    }

    @Test
    public void steps_are_required_and_must_touch_an_app() {
        assertThat(problems("title: t\n")).singleElement().asString().contains("No 'steps'");
        assertThat(problems("title: t\nsteps: []\n")).singleElement().asString().contains("'steps' is empty");
        assertThat(problems(withStep("pause: hi"))).singleElement().asString().contains("No step does anything with an app");
        assertThat(problems(withStep("api"))).singleElement().asString().startsWith("3: Not a step");
    }

    @Test
    public void limits() {
        assertThat(problems("title: t\n#" + "x".repeat(RolloutParser.MAX_BYTES))).singleElement().asString().contains("larger than 32 KiB");
        assertThat(problems("title: t\nsteps:\n" + "  - wait: 1s\n".repeat(RolloutParser.MAX_STEPS + 1))).singleElement().asString().contains("the limit is 200");
        assertThat(problems(withStep("wait: 61m"))).singleElement().asString().contains("must be 1s to 60m");
        assertThat(problems("title: t\nrequires: { commit: HEAD }\nsteps:\n  - update: a\n")).singleElement().asString().contains("7 to 40 lowercase hex");
    }

    @Test
    public void durations_round_trip() {
        for (String text : List.of("5s", "2m", "1m30s")) {
            assertThat(RolloutDurations.format(RolloutDurations.parse(text).orElseThrow())).isEqualTo(text);
        }
        assertThat(RolloutDurations.parse("")).isEmpty();
        assertThat(RolloutDurations.parse("5")).isEmpty();
        assertThat(RolloutDurations.parse("-5s")).isEmpty();
    }
}
