package com.payneteasy.dcagent.operator.service.rollout.yaml;

import java.util.List;

/**
 * @param definition {@code null} when there are problems
 * @param title      the title, also of a file with problems when it could be read
 */
public record RolloutParseResult(RolloutDefinition definition, String title, List<RolloutProblem> problems) {

    public RolloutParseResult {
        problems = List.copyOf(problems);
    }

    public boolean isValid() {
        return definition != null;
    }
}
