package com.payneteasy.dcagent.operator.service.rollout.agent;

import com.payneteasy.dcagent.core.remote.agent.controlplane.IDcAgentControlPlaneRemoteService;
import com.payneteasy.dcagent.core.remote.agent.controlplane.messages.ServiceActionResponse;
import com.payneteasy.dcagent.core.remote.agent.controlplane.messages.ServiceViewResponse;
import com.payneteasy.dcagent.core.remote.agent.controlplane.model.ServiceActionType;
import com.payneteasy.dcagent.core.remote.agent.controlplane.model.ServiceInfoItem;
import com.payneteasy.dcagent.core.remote.agent.controlplane.model.ServiceStateType;
import com.payneteasy.dcagent.core.remote.agent.controlplane.model.ServiceStatus;
import com.payneteasy.dcagent.core.task.send.SendTaskResult;
import com.payneteasy.dcagent.operator.service.config.IOperatorConfigService;
import com.payneteasy.dcagent.operator.service.config.model.TAgentHost;
import com.payneteasy.dcagent.operator.service.rollout.resolve.AppTarget;
import com.payneteasy.dcagent.operator.service.rollout.resolve.ServiceAddress;
import com.payneteasy.dcagent.operator.service.rollout.resolve.TaskArchive;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

public class RolloutAgentImplTest {

    private static final ServiceAddress SERVICE = new ServiceAddress("host-1", "http://a", "api-svc");

    private final List<String> calledUrls = new ArrayList<>();
    private String             url        = "http://a";
    private String             nextUrl    = "http://a";
    private RuntimeException   failure;
    private int                taskStatus = 200;

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> aType, InvocationHandler aHandler) {
        return (T) Proxy.newProxyInstance(RolloutAgentImplTest.class.getClassLoader(), new Class[]{aType}, aHandler);
    }

    /** Every read of the config sees the next state of the file. */
    private TAgentHost readHost() {
        TAgentHost host = TAgentHost.builder().name("host-1").url(url).token("TASK-TOKEN").cpToken("CP-TOKEN").build();
        url = nextUrl;
        return host;
    }

    private IDcAgentControlPlaneRemoteService client(TAgentHost aHost) {
        return proxy(IDcAgentControlPlaneRemoteService.class, (proxy, method, args) -> {
            calledUrls.add(aHost.getUrl());
            if (failure != null) {
                throw failure;
            }
            return switch (method.getName()) {
                case "viewService" -> ServiceViewResponse.builder()
                        .serviceInfo(ServiceInfoItem.builder().status(ServiceStatus.builder().state(ServiceStateType.UP).build()).build())
                        .lastLogLines("connecting with CP-TOKEN")
                        .build();
                default -> ServiceActionResponse.builder().build();
            };
        });
    }

    private final RolloutAgentImpl agent = new RolloutAgentImpl(aTask -> SendTaskResult.builder().statusCode(taskStatus).text("  key: TASK-TOKEN").build(), proxy(IOperatorConfigService.class, (proxy, method, args) -> switch (method.getName()) {
        case "findAgentHost" -> Optional.of(readHost());
        case "agentClient"   -> client(args[0] instanceof TAgentHost host ? host : readHost());
        default              -> throw new UnsupportedOperationException(method.getName());
    }));

    private RolloutAgentException refused() {
        return catchThrowableOfType(RolloutAgentException.class, () -> agent.signal(SERVICE, ServiceActionType.DOWN));
    }

    @Test
    public void a_signal_goes_to_the_address_that_was_checked() {
        nextUrl = "http://b";

        agent.signal(SERVICE, ServiceActionType.DOWN);
        assertThat(calledUrls).containsExactly("http://a");

        assertThat(refused()).hasMessageContaining("has changed in the operator config");
        assertThat(calledUrls).hasSize(1);
    }

    @Test
    public void tokens_do_not_get_into_messages() {
        failure = new IllegalStateException("Cannot send task to http://a", new IllegalArgumentException("invalid header value: Bearer CP-TOKEN"));

        assertThat(refused()).hasMessageContaining("invalid header value: Bearer ***").hasMessageNotContaining("CP-TOKEN");
        // the log prints causes too
        assertThat(refused()).hasNoCause();

        failure = new IllegalStateException("connection refused");
        assertThat(refused()).hasCause(failure);
    }

    @Test
    public void tokens_do_not_get_into_the_history() {
        AppTarget target = new AppTarget("api-1", "api", "host-1", "http://a", archive());

        assertThat(agent.view(SERVICE).lastLogLines()).isEqualTo("connecting with ***");
        assertThat(agent.check(target).normalized()).contains("key: ***").doesNotContain("TASK-TOKEN");

        taskStatus = 500;
        assertThat(catchThrowableOfType(RolloutAgentException.class, () -> agent.check(target))).hasMessageContaining("key: ***").hasMessageNotContaining("TASK-TOKEN");
    }

    private static TaskArchive archive() {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("dc-docker.yml"));
            zip.write("name: api-svc\n".getBytes(UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return TaskArchive.read(bytes.toByteArray());
    }
}
