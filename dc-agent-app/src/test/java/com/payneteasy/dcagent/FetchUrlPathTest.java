package com.payneteasy.dcagent;

import org.eclipse.jetty.server.ServerConnector;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.lang.reflect.Proxy;
import java.net.Socket;
import java.nio.file.Files;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The documented {@code /fetch-url/https://host/...} through the real HTTP stack of the agent: Jetty 12
 * refuses the "//" with 400 before any servlet unless told otherwise. Raw sockets: a client may
 * normalize the path.
 */
public class FetchUrlPathTest {

    private static final String KEY = "fetch-key-0123456789abcdef0123456789";

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private DcAgentApplication app;
    private int                port;

    @Before
    public void setUp() throws Exception {
        File config = tmp.newFolder("config");
        Files.writeString(config.toPath().resolve("fetch-url.json"),
                "{\"type\":\"FETCH_URL\",\"apiKeys\":{\"" + TestConfigs.hash(KEY) + "\":\"ci\"}}");
        app = new DcAgentApplication();
        app.start(config(tmp.getRoot()), config);
        port = ((ServerConnector) app.jetty().getConnectors()[0]).getLocalPort();
    }

    @After
    public void tearDown() throws Exception {
        if (app.jetty() != null) {
            app.jetty().stop();
        }
        app.releaseConfigLock();
    }

    @Test
    public void the_target_url_reaches_the_servlet() throws Exception {
        assertThat(status("/dc-agent/fetch-url/https://127.0.0.1:1/x", null)).isEqualTo(401);
        // 403 is SsrfGuard's answer to a loopback address: it saw the whole url, host included
        assertThat(status("/dc-agent/fetch-url/https://127.0.0.1:1/x?a=b", KEY)).isEqualTo(403);
        assertThat(status("/dc-agent/fetch-url/http://127.0.0.1:1/a//b", KEY)).isEqualTo(403);
    }

    @Test
    public void an_empty_segment_is_refused_everywhere_else() throws Exception {
        for (String path : new String[]{
                "/dc-agent/health//", "/dc-agent//health", "//dc-agent/health", "/dc-agent/jar//app", "/dc-agent//fetch-url/x",
                "/dc-agent/fetch-url/../jar//app", "/dc-agent/fetch-url/https://a/../../../../jar//app"}) {
            assertThat(status(path, KEY)).as(path).isEqualTo(400);
        }
        assertThat(status("/dc-agent/health", null)).isEqualTo(200);
    }

    @Test
    public void other_ambiguous_paths_stay_refused_under_fetch_url() throws Exception {
        assertThat(status("/dc-agent/fetch-url/https://127.0.0.1:1/a%2Fb", KEY)).isEqualTo(400);
        assertThat(status("/dc-agent/fetch-url/%2e%2e/jar/app", KEY)).isEqualTo(400);
    }

    private int status(String aPath, String aKey) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(15_000);
            socket.getOutputStream().write(("GET " + aPath + " HTTP/1.1\r\nHost: localhost\r\n"
                    + (aKey == null ? "" : "api-key: " + aKey + "\r\n") + "Connection: close\r\n\r\n").getBytes(US_ASCII));
            String response = new String(socket.getInputStream().readAllBytes(), US_ASCII);
            return Integer.parseInt(response.split(" ")[1]);
        }
    }

    private static IStartupConfig config(File aDir) {
        return (IStartupConfig) Proxy.newProxyInstance(
                FetchUrlPathTest.class.getClassLoader(),
                new Class[]{IStartupConfig.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getJettyPort"          -> 0;
                    case "getJettyContext"       -> "/dc-agent";
                    case "getCommandDirs"        -> "/opt,/srv";
                    case "getJettyIdleTimeout"   -> "1m";
                    case "getOptDir", "getTempDir", "getServicesDefinitionDir",
                         "getServicesDir", "getServicesLogDir" -> aDir;
                    case "getContainerRuntime"   -> "docker";
                    case "appInstanceName"       -> "dc-agent-test";
                    case "appStatusToken"        -> "status-token";
                    default                      -> method.getReturnType() == boolean.class ? false
                            : method.getReturnType() == int.class ? (Object) 0 : null;
                });
    }
}
