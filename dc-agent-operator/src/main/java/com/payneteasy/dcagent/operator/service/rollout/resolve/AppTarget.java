package com.payneteasy.dcagent.operator.service.rollout.resolve;

/**
 * An app of a rollout with everything resolved: what is sent, where, and which service gets signals.
 *
 * @param host     the agent's name in the operator config
 * @param agentUrl {@code null} only when validating without an operator config
 */
public record AppTarget(String appName, String taskName, String host, String agentUrl, TaskArchive archive) {

    public String serviceName() {
        return archive.serviceName();
    }

    public ServiceAddress address() {
        return new ServiceAddress(host, agentUrl, serviceName());
    }

    public ServiceKey key() {
        return address().key();
    }
}
