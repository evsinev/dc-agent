package com.payneteasy.dcagent.operator.service.rollout.run;

import com.payneteasy.dcagent.operator.service.rollout.plan.StepEffect;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** The result of a run in one sentence. */
final class RunMessages {

    private RunMessages() {
    }

    static String done(List<StepRecord> aSteps) {
        List<String> parts = finished(aSteps);
        return parts.isEmpty() ? "nothing was changed" : String.join(", ", parts);
    }

    /** "2 updated; deploy-agent-ipro-1: files written, not confirmed; 2 not touched" */
    static String stopped(List<StepRecord> aSteps, int aIndex, boolean aWritten) {
        List<String> parts = finished(aSteps.subList(0, aIndex));
        StepRecord   step  = aSteps.get(aIndex);
        if (step.getAppName() != null) {
            parts.add(step.getAppName() + ": " + (aWritten ? "files written, not confirmed" : step.getType().key() + " not completed"));
        }
        long untouched = aSteps.subList(aIndex + 1, aSteps.size()).stream()
                .map(StepRecord::getAppName)
                .filter(Objects::nonNull)
                .distinct()
                .filter(app -> aSteps.subList(0, aIndex + 1).stream().noneMatch(it -> app.equals(it.getAppName())))
                .count();
        if (untouched > 0) {
            parts.add(untouched + " not touched");
        }
        return parts.isEmpty() ? "nothing was changed" : String.join("; ", parts);
    }

    private static List<String> finished(List<StepRecord> aSteps) {
        List<String> parts = new ArrayList<>();
        add(parts, aSteps, "updated"      , StepEffect.UPDATE);
        add(parts, aSteps, "restarted"    , StepEffect.ACTIVATE);
        add(parts, aSteps, "files written", StepEffect.WRITE_FILES);
        add(parts, aSteps, "stopped"      , StepEffect.STOP);
        add(parts, aSteps, "started"      , StepEffect.START);
        long skipped = aSteps.stream().filter(it -> it.getStatus() == StepStatus.SKIPPED).count();
        if (skipped > 0) {
            parts.add(skipped + " skipped");
        }
        return parts;
    }

    private static void add(List<String> aParts, List<StepRecord> aSteps, String aText, StepEffect aEffect) {
        long count = aSteps.stream().filter(it -> it.getStatus() == StepStatus.DONE && it.getEffect() == aEffect).count();
        if (count > 0) {
            aParts.add(count + " " + aText);
        }
    }
}
