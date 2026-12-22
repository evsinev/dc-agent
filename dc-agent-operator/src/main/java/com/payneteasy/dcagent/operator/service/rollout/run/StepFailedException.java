package com.payneteasy.dcagent.operator.service.rollout.run;

/** A step has not reached its goal; the run stops. */
class StepFailedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    StepFailedException(String aMessage) {
        super(aMessage);
    }
}
