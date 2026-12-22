package com.payneteasy.dcagent.operator.service.checktext;

import java.util.List;

/**
 * One change a push would make.
 *
 * @param path       the path on the host
 * @param attributes owner/mode as Check describes them, empty when it says nothing
 * @param diff       lines of the diff without its header; empty when Check shows no content
 */
public record CheckOperation(CheckOperationType type, String path, String attributes, List<String> diff) {

    public CheckOperation {
        diff = List.copyOf(diff);
    }
}
