package com.payneteasy.dcagent.operator.service.services.impl;

import com.payneteasy.dcagent.core.remote.agent.controlplane.IDcAgentControlPlaneRemoteService;
import com.payneteasy.dcagent.core.remote.agent.controlplane.messages.ServiceActionResponse;
import com.payneteasy.dcagent.operator.service.config.IOperatorConfigService;
import com.payneteasy.dcagent.operator.service.services.messages.HostServiceSendActionRequest;
import com.payneteasy.dcagent.operator.service.services.messages.HostServiceSendActionResponse;
import com.payneteasy.dcagent.core.remote.agent.controlplane.model.ServiceActionType;
import com.payneteasy.dcagent.operator.service.config.model.TAgentHost;
import com.payneteasy.dcagent.operator.service.gate.OperatorGate;
import com.payneteasy.dcagent.operator.service.rollout.agent.RolloutClock;
import com.payneteasy.dcagent.operator.service.rollout.manual.ManualChanges;
import com.payneteasy.dcagent.operator.service.rollout.mark.ServiceMarkStore;
import org.junit.Test;

import java.io.File;

import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

public class SendActionServiceDelegateTest {

    @Test
    public void forwards_the_action_to_the_agent_and_returns_a_response() {
        AtomicBoolean called = new AtomicBoolean(false);

        IDcAgentControlPlaneRemoteService client = (IDcAgentControlPlaneRemoteService) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class[]{IDcAgentControlPlaneRemoteService.class},
                (proxy, method, args) -> {
                    if ("sendAction".equals(method.getName())) {
                        called.set(true);
                        return ServiceActionResponse.builder().build();
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        IOperatorConfigService config = (IOperatorConfigService) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class[]{IOperatorConfigService.class},
                (proxy, method, args) -> {
                    if ("agentClient".equals(method.getName())) {
                        return client;
                    }
                    if ("findRequiredAgentHost".equals(method.getName())) {
                        return TAgentHost.builder().name("agent-1").url("http://agent-1").build();
                    }
                    throw new UnsupportedOperationException(method.getName());
                });

        HostServiceSendActionResponse response = new SendActionServiceDelegate(config, new ManualChanges(new OperatorGate(), new ServiceMarkStore(new File("target/no-marks")), null, RolloutClock.SYSTEM, Runnable::run))
                .sendAction(HostServiceSendActionRequest.builder().fqsn("agent-1/billing").serviceAction(ServiceActionType.HANGUP).build());

        assertThat(response).isNotNull();
        assertThat(called).isTrue();
    }
}
