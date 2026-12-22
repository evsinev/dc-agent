package com.payneteasy.dcagent.operator.service.rollout.messages;

import com.payneteasy.dcagent.operator.service.rollout.run.RunRecord;

/** @param now the operator's clock: times of the run are shown relative to it */
public record RolloutRunResponse(RunRecord run, long now) {
}
