package com.payneteasy.dcagent.operator.service.rollout.yaml;

import java.util.List;

/**
 * @param definition {@code null} when there are problems
 * @param title      the title, also of a file with problems when it could be read
 * @param steps      those that could be read, also of a file with problems
 */
public record RolloutParseResult(RolloutDefinition definition, String title, List<RolloutProblem> problems, List<RolloutStep> steps) {

    public RolloutParseResult {
        problems = List.copyOf(problems);
        steps    = List.copyOf(steps);
    }

    public boolean isValid() {
        return definition != null;
    }
}
