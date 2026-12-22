package com.payneteasy.dcagent.operator.service.rollout.validate;

import java.util.Base64;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * The page that previews a YAML passed in the link. It is in the fragment: not sent to the server,
 * so it stays out of access logs and has no header size limit.
 */
public final class OneOffLink {

    private static final String PATH = "/rollouts/one-off#y=";

    private OneOffLink() {
    }

    public static String path(String aContextPath, String aYaml) {
        return aContextPath + PATH + Base64.getUrlEncoder().withoutPadding().encodeToString(aYaml.getBytes(UTF_8));
    }
}
