package com.payneteasy.dcagent.operator.service.rollout.run;

import com.payneteasy.dcagent.operator.service.rollout.plan.ChangeGroup;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/** One run of a rollout: what the user has reviewed and what came of it. A JSON file per run. */
@Data
@Builder
@NoArgsConstructor(access = AccessLevel.PACKAGE)
@AllArgsConstructor(access = AccessLevel.PACKAGE)
public class RunRecord {
    private String            runId;
    /** The name of the file in {@code rollouts/}; {@code null} — a one-off YAML. */
    private String            name;
    private String            title;
    private String            yaml;
    private String            commit;
    private String            commitMessage;
    /** What Run promised, e.g. {@code update 5 apps}. */
    private String            summary;
    private RunStatus         status;
    /** The result in one sentence. */
    private String            message;
    private long              startedAt;
    private long              finishedAt;
    private List<StepRecord>  steps;
    private List<ChangeGroup> changes;

    public boolean isOneOff() {
        return name == null;
    }
}
