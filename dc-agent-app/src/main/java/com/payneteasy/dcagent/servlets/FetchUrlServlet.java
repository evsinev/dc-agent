package com.payneteasy.dcagent.servlets;

import com.payneteasy.dcagent.core.config.model.TJarConfig;
import com.payneteasy.dcagent.core.config.service.IConfigService;
import com.payneteasy.dcagent.core.modules.jar.DaemontoolsServiceImpl;
import com.payneteasy.dcagent.core.modules.jar.ILog;
import com.payneteasy.dcagent.core.util.SsrfBlockedException;
import com.payneteasy.dcagent.core.util.SsrfGuard;
import com.payneteasy.dcagent.core.util.Streams;
import com.payneteasy.dcagent.core.util.Strings;
import com.payneteasy.dcagent.core.config.model.TaskType;
import com.payneteasy.dcagent.jetty.CommandAuth;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.servlet.ServletOutputStream;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class FetchUrlServlet extends HttpServlet {

    private static final Logger   LOG           = LoggerFactory.getLogger(FetchUrlServlet.class);
    private static final Duration TIMEOUT       = Duration.ofSeconds(30);
    private static final int      MAX_REDIRECTS = 5;

    private static final Set<String> HOP_BY_HOP = Set.of("connection", "keep-alive", "proxy-connection", "te", "trailer",
            "transfer-encoding", "upgrade");

    private final IConfigService configService;
    private final HttpClient     httpClient;
    private final CommandAuth    commandAuth;

    public FetchUrlServlet(IConfigService aConfigService) {
        commandAuth = new CommandAuth(aConfigService);
        configService = aConfigService;
        // Do NOT auto-follow redirects: we follow them manually so every hop is SSRF-validated
        // (a public URL could otherwise 3xx-redirect to an internal address). Long-lived client
        // => connection reuse.
        httpClient = HttpClient.newBuilder()
                .connectTimeout(TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    protected void doGet(HttpServletRequest aRequest, HttpServletResponse aResponse) {
        // nothing — the target url, the log — before the command is authorized
        commandAuth.authorize(aRequest, "fetch-url", TaskType.FETCH_URL, name -> configService.getFetchUrlConfig());

        String url = createTargetUrl(aRequest);
        String id  = com.payneteasy.dcagent.jetty.AuditFilter.requestId(aRequest);

        if (LOG.isDebugEnabled()) {
            LOG.debug("{}: Fetching url {} ...", id, Strings.forLog(url));
        }

        HttpResponse<InputStream> response;
        try {
            response = fetch(url, id);
        } catch (SsrfBlockedException e) {
            LOG.warn("{}: blocked url {}: {}", id, Strings.forLog(url), Strings.forLog(e.getMessage()));
            aResponse.setStatus(HttpServletResponse.SC_FORBIDDEN);
            return;
        }

        if (LOG.isDebugEnabled()) {
            LOG.debug("{}: got status {} for {}", id, response.statusCode(), Strings.forLog(url));
        }

        aResponse.setStatus(response.statusCode());
        for (Map.Entry<String, List<String>> header : response.headers().map().entrySet()) {
            if (isConnectionHeader(header.getKey())) {
                continue;
            }
            for (String value : header.getValue()) {
                aResponse.addHeader(header.getKey(), value);
            }
        }

        ServletOutputStream outputStream;
        try {
            outputStream = aResponse.getOutputStream();
        } catch (IOException e) {
            throw new IllegalStateException("Cannot get output stream");
        }

        try (InputStream inputStream = response.body()) {
            Streams.copy(inputStream, outputStream);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot copy streams");
        }
    }

    /** Headers of the upstream connection, not of the response: HTTP/2 pseudo-headers and hop-by-hop ones. */
    static boolean isConnectionHeader(String aName) {
        return aName.startsWith(":") || HOP_BY_HOP.contains(aName.toLowerCase(Locale.ROOT));
    }

    private String createTargetUrl(HttpServletRequest aRequest) {
        StringBuilder url = new StringBuilder();
        url.append(aRequest.getPathInfo().substring(1));
        if (Strings.hasText(aRequest.getQueryString())) {
            url.append('?');
            url.append(aRequest.getQueryString());
        }
        return Strings.forLog(url.toString());
    }

    // Follow redirects manually so every hop is SSRF-validated (the client does NOT auto-follow).
    private HttpResponse<InputStream> fetch(String aStartUrl, String aId) {
        // fetch-url is an intentional, api-key-gated proxy of a caller-supplied URL (see
        // website/src/content/docs/commands/fetch-url.mdx). SsrfGuard validates the initial URL and
        // every redirect hop below (rejects non-http(s), loopback, private, link-local incl. cloud
        // metadata). CodeQL can't see the custom guard as a sanitizer, so the sink is suppressed with
        // the codeql[java/ssrf] comment on the line directly above the .uri(target) call.
        URI target = SsrfGuard.validate(aStartUrl);

        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            HttpRequest request = HttpRequest.newBuilder()
                    // target is SsrfGuard-validated (initial URL + every redirect hop); suppress the
                    // SSRF sink on the next line. A codeql[<id>] comment applies to the following line.
                    // codeql[java/ssrf]
                    .uri(target)
                    .timeout(TIMEOUT)
                    .GET()
                    .build();

            HttpResponse<InputStream> response = send(request, target);

            String location = isRedirect(response.statusCode())
                    ? response.headers().firstValue("Location").orElse(null)
                    : null;
            if (location == null) {
                return response;
            }

            try (InputStream ignored = response.body()) {
                // drain/close the redirect body before following the next hop
            } catch (IOException e) {
                LOG.debug("{}: cannot close redirect body", aId, e);
            }
            target = SsrfGuard.validate(target.resolve(location).toString());
        }
        throw new SsrfBlockedException("Too many redirects");
    }

    private HttpResponse<InputStream> send(HttpRequest aRequest, URI aTarget) {
        try {
            return httpClient.send(aRequest, HttpResponse.BodyHandlers.ofInputStream());
        } catch (IOException e) {
            throw new IllegalStateException("Cannot get " + aTarget, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while fetching " + aTarget, e);
        }
    }

    private static boolean isRedirect(int aStatus) {
        return aStatus == 301 || aStatus == 302 || aStatus == 303 || aStatus == 307 || aStatus == 308;
    }


    public static class JarServlet extends AbstractJarServlet {

        public JarServlet(IConfigService configService, DaemontoolsServiceImpl aDaemontoolsService) {
            super(configService, aDaemontoolsService);
        }

        @Override
        protected TaskType expectedType() {
            return TaskType.JAR;
        }

        @Override
        protected File getJarFile(TJarConfig jarConfig) {
            return new File(jarConfig.getJarFilename());
        }

        @Override
        protected void postProcessJarFile(ILog log, File aWarFile) {

        }
    }
}
