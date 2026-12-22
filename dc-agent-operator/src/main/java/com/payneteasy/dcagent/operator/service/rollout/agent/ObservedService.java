package com.payneteasy.dcagent.operator.service.rollout.agent;

/**
 * @param last    the last answer, {@code null} when the state is {@code UNKNOWN}
 * @param detail why the state is {@code UNKNOWN}, otherwise what the agent said
 */
public record ObservedService(ServiceRunState state, ServiceSnapshot last, String detail) {

    public static ObservedService unknown(String aDetail) {
        return new ObservedService(ServiceRunState.UNKNOWN, null, aDetail);
    }
}
