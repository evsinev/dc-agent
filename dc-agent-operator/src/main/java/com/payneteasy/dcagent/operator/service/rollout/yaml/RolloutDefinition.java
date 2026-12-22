package com.payneteasy.dcagent.operator.service.rollout.yaml;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A parsed rollout file.
 *
 * @param requiredCommit {@code null} when the file does not ask for one
 * @param tasks          settings per task name
 * @param taskLines      the line of every key of {@code tasks}
 */
public record RolloutDefinition(
          String                          title
        , String                          requiredCommit
        , ActivationSettings              defaults
        , Map<String, ActivationSettings> tasks
        , Map<String, Integer>            taskLines
        , List<RolloutStep>               steps
) {

    public RolloutDefinition {
        tasks     = Collections.unmodifiableMap(new LinkedHashMap<>(tasks));
        taskLines = Collections.unmodifiableMap(new LinkedHashMap<>(taskLines));
        steps     = List.copyOf(steps);
    }
}
