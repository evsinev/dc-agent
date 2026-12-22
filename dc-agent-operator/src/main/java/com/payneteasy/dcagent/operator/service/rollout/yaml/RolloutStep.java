package com.payneteasy.dcagent.operator.service.rollout.yaml;

import java.time.Duration;

/**
 * One item of {@code steps}.
 *
 * @param line     the line in YAML, from 1
 * @param app      for update / stop / start
 * @param text     for pause
 * @param duration for wait
 * @param settings overrides of the step, never {@code null}
 */
public record RolloutStep(int line, RolloutStepType type, String app, String text, Duration duration, ActivationSettings settings) {
}
