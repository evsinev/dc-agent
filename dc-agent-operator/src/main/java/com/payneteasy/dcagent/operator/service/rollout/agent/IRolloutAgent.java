package com.payneteasy.dcagent.operator.service.rollout.agent;

import com.payneteasy.dcagent.core.remote.agent.controlplane.model.ServiceActionType;
import com.payneteasy.dcagent.operator.service.checktext.CheckReport;
import com.payneteasy.dcagent.operator.service.rollout.resolve.AppTarget;
import com.payneteasy.dcagent.operator.service.rollout.resolve.ServiceAddress;

/** What a rollout asks agents to do. Every method throws {@link RolloutAgentException} on a failure. */
public interface IRolloutAgent {

    CheckReport check(AppTarget aTarget);

    /** After an exception the files may be partly written: also a timeout is not a "no". */
    void push(AppTarget aTarget);

    ServiceSnapshot view(ServiceAddress aService);

    void signal(ServiceAddress aService, ServiceActionType aAction);
}
