package com.payneteasy.dcagent.operator.service.rollout.preview;

import com.payneteasy.dcagent.operator.service.git.model.RepoHead;
import com.payneteasy.dcagent.operator.service.rollout.plan.RolloutPlan;
import com.payneteasy.dcagent.operator.service.rollout.resolve.AppTarget;

import java.util.List;

/**
 * What the user has seen, with the bytes and addresses it was made of: Run executes this, not the
 * files as they are by then.
 *
 * @param name {@code null} — a one-off YAML
 */
public record RolloutPreview(
          String          previewId
        , String          name
        , String          title
        , String          yaml
        , RepoHead        head
        , List<AppTarget> targets
        , RolloutPlan     plan
        , long            createdAt
) {
}
