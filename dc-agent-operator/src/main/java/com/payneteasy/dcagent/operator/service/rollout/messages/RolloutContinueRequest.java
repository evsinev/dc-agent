package com.payneteasy.dcagent.operator.service.rollout.messages;

/** @param stepIndex the pause the user has seen, from 0 */
public record RolloutContinueRequest(String runId, Integer stepIndex) {
}
