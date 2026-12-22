package com.payneteasy.dcagent.operator.service.rollout.agent;

/** @param detail why the state is {@code UNKNOWN}, otherwise what the agent said */
public record ObservedService(ServiceRunState state, String detail) {

    public static ObservedService unknown(String aDetail) {
        return new ObservedService(ServiceRunState.UNKNOWN, aDetail);
    }
}
