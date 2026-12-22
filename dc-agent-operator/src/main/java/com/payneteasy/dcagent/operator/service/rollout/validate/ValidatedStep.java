package com.payneteasy.dcagent.operator.service.rollout.validate;

import com.payneteasy.dcagent.operator.service.rollout.resolve.ResolvedStep;
import com.payneteasy.dcagent.operator.service.rollout.yaml.ActivateType;
import com.payneteasy.dcagent.operator.service.rollout.yaml.ActivationSettings;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutDurations;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutStep;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutStepType;

import java.time.Duration;

/** One step after merging the settings; fields that do not belong to the step are {@code null}. */
public record ValidatedStep(
          int          line
        , String       type
        , String       app
        , String       task
        , String       host
        , String       service
        , ActivateType activate
        , String       stable
        , String       timeout
        , String       text
        , String       duration
) {

    static ValidatedStep of(ResolvedStep aStep) {
        RolloutStep step = aStep.step();
        if (aStep.target() == null) {
            return new ValidatedStep(step.line(), step.type().key(), null, null, null, null, null, null, null, step.text(), format(step.duration()));
        }
        ActivationSettings settings = aStep.settings();
        return new ValidatedStep(
                  step.line()
                , step.type().key()
                , step.app()
                , aStep.target().taskName()
                , aStep.target().host()
                , aStep.target().serviceName()
                , step.type() == RolloutStepType.UPDATE ? settings.activate() : null
                , step.type() == RolloutStepType.STOP ? null : format(settings.stable())
                , format(settings.timeout())
                , null
                , null
        );
    }

    private static String format(Duration aDuration) {
        return aDuration == null ? null : RolloutDurations.format(aDuration);
    }
}
