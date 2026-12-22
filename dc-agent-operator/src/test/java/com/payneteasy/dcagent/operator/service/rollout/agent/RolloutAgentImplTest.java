package com.payneteasy.dcagent.operator.service.rollout.agent;

import com.payneteasy.dcagent.core.remote.agent.controlplane.IDcAgentControlPlaneRemoteService;
import com.payneteasy.dcagent.core.remote.agent.controlplane.messages.ServiceActionResponse;
import com.payneteasy.dcagent.core.remote.agent.controlplane.model.ServiceActionType;
import com.payneteasy.dcagent.operator.service.config.IOperatorConfigService;
import com.payneteasy.dcagent.operator.service.config.model.TAgentHost;
import com.payneteasy.dcagent.operator.service.rollout.resolve.ServiceAddress;
import org.junit.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

public class RolloutAgentImplTest {

    private static final ServiceAddress SERVICE = new ServiceAddress("host-1", "http://a", "api-svc");

    private final List<String> calledUrls = new ArrayList<>();
    private String             url        = "http://a";
    private String             nextUrl    = "http://a";
    private RuntimeException   failure;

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
            return ServiceActionResponse.builder().build();
        });
    }

    private final RolloutAgentImpl agent = new RolloutAgentImpl(null, proxy(IOperatorConfigService.class, (proxy, method, args) -> switch (method.getName()) {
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
}
