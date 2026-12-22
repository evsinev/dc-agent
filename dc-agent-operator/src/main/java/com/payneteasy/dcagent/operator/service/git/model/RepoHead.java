package com.payneteasy.dcagent.operator.service.git.model;

/** The commit the working copy is on. */
public record RepoHead(String commit, String shortMessage, String author, long time) {

    public String shortCommit() {
        return commit.substring(0, 8);
    }
}
