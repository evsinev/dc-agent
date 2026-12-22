package com.payneteasy.dcagent.operator.service.rollout.messages;

import com.payneteasy.dcagent.operator.service.rollout.run.RunSummary;

import java.util.List;

public record RolloutRunsResponse(List<RunSummary> runs) {
}
