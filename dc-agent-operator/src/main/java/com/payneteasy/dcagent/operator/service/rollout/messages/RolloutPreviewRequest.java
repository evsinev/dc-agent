package com.payneteasy.dcagent.operator.service.rollout.messages;

/** Either the name of a rollout in git or a one-off YAML. */
public record RolloutPreviewRequest(String name, String yaml) {
}
