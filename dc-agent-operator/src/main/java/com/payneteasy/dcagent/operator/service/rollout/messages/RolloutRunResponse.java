package com.payneteasy.dcagent.operator.service.rollout.messages;

import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutListResponse.UnfinishedService;
import com.payneteasy.dcagent.operator.service.rollout.run.RunRecord;

import java.util.List;

/**
 * @param now        the operator's clock: times of the run are shown relative to it
 * @param unfinished what an ended run has left stopped or without a restart, as far as the operator knows
 */
public record RolloutRunResponse(RunRecord run, long now, List<UnfinishedService> unfinished) {
}
