package com.payneteasy.dcagent.operator.service.error;

/**
 * Its message is written for the user of the operator: no local paths, no text of files, no foreign
 * exception messages. The rest is in the cause and goes to the log only.
 */
public class ReadableException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public ReadableException(String aMessage, Throwable aCause) {
        super(aMessage, aCause);
    }
}
