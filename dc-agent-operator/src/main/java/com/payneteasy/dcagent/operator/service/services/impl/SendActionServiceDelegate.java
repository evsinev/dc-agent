package com.payneteasy.dcagent.operator.service.services.impl;

import com.payneteasy.dcagent.core.remote.agent.controlplane.IDcAgentControlPlaneRemoteService;
import com.payneteasy.dcagent.core.remote.agent.controlplane.messages.ServiceActionRequest;
import com.payneteasy.dcagent.operator.service.config.IOperatorConfigService;
import com.payneteasy.dcagent.operator.service.config.model.TAgentHost;
import com.payneteasy.dcagent.operator.service.rollout.manual.ManualChanges;
import com.payneteasy.dcagent.operator.service.rollout.resolve.ServiceAddress;
import com.payneteasy.dcagent.operator.service.services.messages.HostServiceSendActionRequest;
import com.payneteasy.dcagent.operator.service.services.messages.HostServiceSendActionResponse;

public class SendActionServiceDelegate {

    private final IOperatorConfigService configService;
    private final ManualChanges          manualChanges;

    public SendActionServiceDelegate(IOperatorConfigService configService, ManualChanges manualChanges) {
        this.configService = configService;
        this.manualChanges = manualChanges;
    }

    public HostServiceSendActionResponse sendAction(HostServiceSendActionRequest aRequest) {
        Fqsn                              fqsn    = Fqsn.parseFqsn(aRequest.getFqsn());
        TAgentHost                        agent   = configService.findRequiredAgentHost(fqsn.getHost());
        IDcAgentControlPlaneRemoteService client  = configService.agentClient(agent);
        ServiceAddress                    service = new ServiceAddress(fqsn.getHost(), agent.getUrl(), fqsn.getServiceName());

        manualChanges.signal(service, aRequest.getServiceAction(), () -> client.sendAction(ServiceActionRequest.builder()
                .serviceName(fqsn.getServiceName())
                .serviceAction(aRequest.getServiceAction())
                .build()));

        return HostServiceSendActionResponse.builder()
                .build();
    }
}
