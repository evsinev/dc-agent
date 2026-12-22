package com.payneteasy.dcagent.operator.service.rollout.plan;

import com.payneteasy.dcagent.operator.service.rollout.agent.ServiceRunState;
import com.payneteasy.dcagent.operator.service.rollout.mark.PendingType;
import com.payneteasy.dcagent.operator.service.rollout.resolve.AppTarget;
import com.payneteasy.dcagent.operator.service.rollout.yaml.ActivationSettings;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutStep;

/**
 * A step ready to be executed, with the state it was planned for: executed only if the state right
 * before the step is still this one.
 *
 * @param target          {@code null} for pause and wait
 * @param settings        {@code null} for pause and wait
 * @param overridden      the step has settings of its own
 * @param expectedState   the service before the step
 * @param expectedPending what is pending before the step
 * @param checkText       the normalized check the user has seen, {@code null} when there was none
 * @param writesFiles     the check has operations
 * @param requireClean    a start that is allowed only while the host matches the task
 * @param startLater      for stop and STOP_START: the rollout starts the service again
 * @param runChanges      the update changes {@code run}: the image or its arguments
 * @param changes         how many operations the check has
 * @param note            what the user should notice, or {@code null}
 */
public record PlannedStep(
          RolloutStep        step
        , StepEffect         effect
        , AppTarget          target
        , ActivationSettings settings
        , boolean            overridden
        , ServiceRunState    expectedState
        , PendingType        expectedPending
        , String             checkText
        , boolean            writesFiles
        , boolean            requireClean
        , boolean            startLater
        , boolean            runChanges
        , int                changes
        , String             note
) {

    PlannedStep withStartLater(boolean aStartLater) {
        return new PlannedStep(step, effect, target, settings, overridden, expectedState, expectedPending, checkText, writesFiles, requireClean, aStartLater, runChanges, changes, note);
    }

    PlannedStep withRequireClean(boolean aRequireClean) {
        return new PlannedStep(step, effect, target, settings, overridden, expectedState, expectedPending, checkText, writesFiles, aRequireClean, startLater, runChanges, changes, note);
    }
}
