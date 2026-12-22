package com.payneteasy.dcagent.operator.service.rollout.resolve;

import com.payneteasy.dcagent.operator.service.rollout.yaml.ActivationSettings;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutStep;

/**
 * @param target     {@code null} for pause and wait
 * @param settings   merged from the step, the task and the defaults; {@code null} for pause and wait
 * @param overridden the step sets something itself
 */
public record ResolvedStep(RolloutStep step, AppTarget target, ActivationSettings settings, boolean overridden) {
}
