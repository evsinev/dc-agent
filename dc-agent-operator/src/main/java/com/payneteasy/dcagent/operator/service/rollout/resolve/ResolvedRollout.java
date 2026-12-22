package com.payneteasy.dcagent.operator.service.rollout.resolve;

import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutDefinition;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutProblem;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A rollout checked against apps, tasks and hosts; no agent has been asked anything.
 *
 * @param targets  every app of the file, in the order of first use
 * @param steps    empty when there are problems
 * @param problems why it cannot run
 * @param warnings what the author may have missed
 */
public record ResolvedRollout(
          RolloutDefinition      definition
        , Map<String, AppTarget> targets
        , List<ResolvedStep>     steps
        , List<RolloutProblem>   problems
        , List<RolloutProblem>   warnings
) {

    public ResolvedRollout {
        targets  = Collections.unmodifiableMap(new LinkedHashMap<>(targets));
        steps    = List.copyOf(steps);
        problems = List.copyOf(problems);
        warnings = List.copyOf(warnings);
    }
}
