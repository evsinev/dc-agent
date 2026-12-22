package com.payneteasy.dcagent.operator.service.checktext;

import java.util.List;

/**
 * A parsed {@code DOCKER_CHECK} answer.
 *
 * @param operations what a push would change; empty — the host matches the task
 * @param info       known lines that are printed whether or not anything changes
 * @param unknown    lines this version does not know: the answer must not be read as "no changes"
 * @param normalized the text without the parts that differ between two checks of the same task
 */
public record CheckReport(List<CheckOperation> operations, List<String> info, List<String> unknown, String normalized) {

    public CheckReport {
        operations = List.copyOf(operations);
        info       = List.copyOf(info);
        unknown    = List.copyOf(unknown);
    }

    public boolean hasChanges() {
        return !operations.isEmpty();
    }

    /** The host matches the task, and every line of the answer is known. */
    public boolean isClean() {
        return operations.isEmpty() && unknown.isEmpty();
    }
}
