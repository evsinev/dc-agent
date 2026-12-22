package com.payneteasy.dcagent.jetty;

import org.eclipse.jetty.http.HttpStatus;
import org.eclipse.jetty.http.UriCompliance;
import org.eclipse.jetty.server.Handler;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.util.Callback;

/**
 * {@code /fetch-url/https://host/...} has an empty path segment, which Jetty 12 refuses by default.
 * The connector accepts it ({@link #URI_COMPLIANCE}) and this handler, in front of the context,
 * refuses it again everywhere but under the one prefix: no other servlet or filter mapping sees
 * such a path. The canonical path is checked, so dot segments cannot lead out of the prefix.
 */
public final class EmptySegmentGuard extends Handler.Wrapper {

    /** Jetty's default plus the empty segment. */
    public static final UriCompliance URI_COMPLIANCE = UriCompliance.DEFAULT.with("DC_AGENT",
            UriCompliance.Violation.AMBIGUOUS_EMPTY_SEGMENT);

    private final String allowedPrefix;

    /** @param aAllowedPrefix with the context path and a trailing slash */
    public EmptySegmentGuard(String aAllowedPrefix, Handler aHandler) {
        super(aHandler);
        allowedPrefix = aAllowedPrefix;
    }

    @Override
    public boolean handle(Request aRequest, Response aResponse, Callback aCallback) throws Exception {
        if (aRequest.getHttpURI().hasViolation(UriCompliance.Violation.AMBIGUOUS_EMPTY_SEGMENT)) {
            String path = aRequest.getHttpURI().getCanonicalPath();
            if (path == null || !path.startsWith(allowedPrefix)) {
                Response.writeError(aRequest, aResponse, aCallback, HttpStatus.BAD_REQUEST_400, "Ambiguous URI empty segment");
                return true;
            }
        }
        return super.handle(aRequest, aResponse, aCallback);
    }
}
