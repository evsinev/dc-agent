package com.payneteasy.dcagent.operator.service.rollout.run;

import com.payneteasy.dcagent.operator.service.rollout.agent.ServiceRunState;
import com.payneteasy.dcagent.operator.service.rollout.plan.PlannedStep;
import com.payneteasy.dcagent.operator.service.rollout.plan.StepEffect;
import com.payneteasy.dcagent.operator.service.rollout.yaml.ActivateType;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutStepType;
import lombok.AccessLevel;
import lombok.Data;
import lombok.NoArgsConstructor;

/** A step as the UI shows it, in a preview and in a run; kept in the run's file. */
@Data
@NoArgsConstructor(access = AccessLevel.PACKAGE)
public class StepRecord {

    private int             line;
    private RolloutStepType type;
    private StepEffect      effect;
    private String          appName;
    private String          taskName;
    private String          host;
    private String          serviceName;

    /** What the step does, for a person. */
    private String          action;
    /** What is verified, for a person; {@code null} — nothing. */
    private String          verify;
    private ActivateType    activate;
    private boolean         overridden;
    /** The service had no process before the step. */
    private boolean         onStopped;
    private boolean         runChanges;
    private int             changes;
    /** The text of a pause. */
    private String          text;
    private long            waitSeconds;
    private String          note;

    private StepStatus      status = StepStatus.PENDING;
    private String          statusText;
    private long            startedAt;
    private long            finishedAt;
    /** The last lines of the service's log, only after a failure. */
    private String          logLines;

    public static StepRecord of(PlannedStep aStep) {
        StepRecord record = new StepRecord();
        record.line   = aStep.step().line();
        record.type   = aStep.step().type();
        record.effect = aStep.effect();
        record.text   = aStep.step().text();
        record.note   = aStep.note();
        if (aStep.step().duration() != null) {
            record.waitSeconds = aStep.step().duration().toSeconds();
        }
        if (aStep.target() != null) {
            record.appName     = aStep.target().appName();
            record.taskName    = aStep.target().taskName();
            record.host        = aStep.target().host();
            record.serviceName = aStep.target().serviceName();
            record.overridden  = aStep.overridden();
            record.onStopped   = aStep.expectedState() == ServiceRunState.STOPPED;
            record.runChanges  = aStep.runChanges();
            record.changes     = aStep.changes();
            record.activate    = aStep.step().type() == RolloutStepType.UPDATE ? aStep.settings().activate() : null;
        }
        record.action = StepTexts.action(aStep);
        record.verify = StepTexts.verify(aStep);
        return record;
    }
}
