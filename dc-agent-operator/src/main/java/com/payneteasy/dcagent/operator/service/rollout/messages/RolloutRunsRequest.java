package com.payneteasy.dcagent.operator.service.rollout.messages;

/** @param name runs of this rollout; {@code null} — one-off runs */
public record RolloutRunsRequest(String name) {
}
