package com.payneteasy.dcagent.operator.service.rollout.run;

import com.payneteasy.dcagent.operator.service.rollout.plan.PlannedStep;
import com.payneteasy.dcagent.operator.service.rollout.plan.StepEffect;
import com.payneteasy.dcagent.operator.service.rollout.yaml.ActivateType;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutDurations;

/** What a step does, in words of svc: the user sees exactly which signals are sent. */
final class StepTexts {

    private StepTexts() {
    }

    static String action(PlannedStep aStep) {
        return switch (aStep.effect()) {
            case UPDATE      -> activate(aStep.settings().activate(), "write files");
            case ACTIVATE    -> activate(aStep.settings().activate(), null);
            case WRITE_FILES -> "write files, the service stays stopped";
            case STOP        -> aStep.startLater() ? "svc -d" : "svc -d, stays stopped";
            case START       -> "svc -u";
            case SKIP        -> "nothing: " + aStep.note();
            case PAUSE       -> "pause";
            case WAIT        -> "wait " + RolloutDurations.format(aStep.step().duration());
        };
    }

    private static String activate(ActivateType aType, String aWrite) {
        return switch (aType) {
            case HANGUP, RELOAD -> aWrite == null ? "svc -h" : aWrite + ", svc -h";
            case TERMINATE      -> aWrite == null ? "svc -t" : aWrite + ", svc -t";
            case STOP_START     -> aWrite == null ? "svc -d, svc -u" : "svc -d, " + aWrite + ", svc -u";
        };
    }

    static String verify(PlannedStep aStep) {
        StepEffect effect = aStep.effect();
        if (effect == StepEffect.STOP) {
            return "no process, within " + RolloutDurations.format(aStep.settings().timeout());
        }
        if (effect != StepEffect.UPDATE && effect != StepEffect.ACTIVATE && effect != StepEffect.START) {
            return null;
        }
        boolean reload = effect != StepEffect.START && aStep.settings().activate() == ActivateType.RELOAD;
        return (reload ? "the same process runs " : "a new process runs ") + RolloutDurations.format(aStep.settings().stable())
                + ", within " + RolloutDurations.format(aStep.settings().timeout());
    }
}
