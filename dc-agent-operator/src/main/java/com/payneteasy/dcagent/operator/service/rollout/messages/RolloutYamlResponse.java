package com.payneteasy.dcagent.operator.service.rollout.messages;

/** @param yaml a one-off rollout to preview; empty when nothing is left to do */
public record RolloutYamlResponse(String yaml) {
}
