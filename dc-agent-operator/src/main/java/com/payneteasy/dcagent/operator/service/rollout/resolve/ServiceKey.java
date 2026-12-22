package com.payneteasy.dcagent.operator.service.rollout.resolve;

/** A service in the fleet: two host names of one agent are the same place, so the agent's URL counts. */
public record ServiceKey(String agentUrl, String serviceName) {
}
