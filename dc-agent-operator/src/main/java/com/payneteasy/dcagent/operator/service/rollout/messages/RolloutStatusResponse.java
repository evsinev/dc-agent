package com.payneteasy.dcagent.operator.service.rollout.messages;

/** @param message details for a tooltip, or {@code null} */
public record RolloutStatusResponse(RolloutStatusType status, String message, int driftApps, int totalApps) {
}
