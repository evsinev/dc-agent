package com.payneteasy.dcagent.operator.service.rollout.plan;

import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutProblem;

import java.util.List;

/**
 * @param problems why it cannot run now
 * @param summary  what Run does in a few words, e.g. {@code update 3 apps, leave 1 stopped}; empty — nothing to do
 */
public record RolloutPlan(List<PlannedStep> steps, List<ChangeGroup> changes, List<RolloutProblem> problems, List<RolloutProblem> warnings, String summary) {

    public RolloutPlan {
        steps    = List.copyOf(steps);
        changes  = List.copyOf(changes);
        problems = List.copyOf(problems);
        warnings = List.copyOf(warnings);
    }

    public boolean isReady() {
        return problems.isEmpty() && !summary.isEmpty();
    }
}
