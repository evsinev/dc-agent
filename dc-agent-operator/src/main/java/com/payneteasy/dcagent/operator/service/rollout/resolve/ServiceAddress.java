package com.payneteasy.dcagent.operator.service.rollout.resolve;

/**
 * Where a service is, resolved once.
 *
 * @param host     the agent's name in the operator config
 * @param agentUrl the URL that name had; a call is refused when it has changed since
 */
public record ServiceAddress(String host, String agentUrl, String serviceName) {

    public ServiceKey key() {
        return new ServiceKey(agentUrl != null ? agentUrl : host, serviceName);
    }

    /** For messages. */
    public String label() {
        return serviceName + " on " + host;
    }
}
