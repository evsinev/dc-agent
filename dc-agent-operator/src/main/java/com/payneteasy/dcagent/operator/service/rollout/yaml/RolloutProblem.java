package com.payneteasy.dcagent.operator.service.rollout.yaml;

/**
 * Why a rollout cannot be run. Written for the author of the YAML (usually an AI agent): says what
 * is wrong and what would be right.
 *
 * @param line the line in YAML, 0 when the problem is not in one place
 */
public record RolloutProblem(int line, String message) {
}
