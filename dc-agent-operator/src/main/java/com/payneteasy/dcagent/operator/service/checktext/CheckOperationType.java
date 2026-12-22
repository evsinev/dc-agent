package com.payneteasy.dcagent.operator.service.checktext;

/** What one line of a {@code DOCKER_CHECK} answer announces. */
public enum CheckOperationType {
    CREATE_DIRECTORY,
    COPY_FILE,
    WRITE_FILE,
    WRITE_TEMPLATE,
    MAKE_EXECUTABLE,
    CHANGE_ATTRIBUTES,
    DELETE;

    /** Whether Check follows the operation with a diff when the file already exists. */
    public boolean writesContent() {
        return this == COPY_FILE || this == WRITE_FILE || this == WRITE_TEMPLATE;
    }
}
