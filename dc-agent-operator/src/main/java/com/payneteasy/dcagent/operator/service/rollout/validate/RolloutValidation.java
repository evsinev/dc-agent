package com.payneteasy.dcagent.operator.service.rollout.validate;

import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutProblem;

import java.util.List;

/**
 * The answer of {@code check-rollout --json} and {@code /api/rollout/validate}. A contract for the
 * agents that write rollouts: fields are added, not renamed.
 *
 * @param file       the file or name that was checked, {@code -} for text that is not a file
 * @param steps      what the steps resolve to; empty when there are problems
 * @param oneOffPath path and fragment of the page that previews this YAML, {@code null} when there are problems
 */
public record RolloutValidation(
          String               file
        , boolean              valid
        , String               title
        , List<RolloutProblem> problems
        , List<RolloutProblem> warnings
        , List<ValidatedStep>  steps
        , String               oneOffPath
) {

    public RolloutValidation {
        problems = List.copyOf(problems);
        warnings = List.copyOf(warnings);
        steps    = List.copyOf(steps);
    }
}
