package com.payneteasy.dcagent.operator.service.rollout.agent;

/** An agent did not do what was asked, or did not answer. */
public class RolloutAgentException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public RolloutAgentException(String aMessage) {
        super(aMessage);
    }

    public RolloutAgentException(String aMessage, Throwable aCause) {
        super(aMessage, aCause);
    }
}
