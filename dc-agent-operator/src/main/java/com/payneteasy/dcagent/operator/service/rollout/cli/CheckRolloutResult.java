package com.payneteasy.dcagent.operator.service.rollout.cli;

import com.payneteasy.dcagent.operator.service.rollout.validate.RolloutValidation;

import java.util.List;

/**
 * What {@code check-rollout --json} prints.
 *
 * @param hostsChecked false where there is no operator config: normal for a config repository
 */
public record CheckRolloutResult(boolean valid, boolean hostsChecked, List<String> warnings, List<RolloutValidation> rollouts) {

    public CheckRolloutResult {
        warnings = List.copyOf(warnings);
        rollouts = List.copyOf(rollouts);
    }
}
