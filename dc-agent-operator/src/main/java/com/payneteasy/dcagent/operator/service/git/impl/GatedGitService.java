package com.payneteasy.dcagent.operator.service.git.impl;

import com.payneteasy.apiservlet.VoidRequest;
import com.payneteasy.dcagent.operator.service.gate.OperatorGate;
import com.payneteasy.dcagent.operator.service.git.IGitService;
import com.payneteasy.dcagent.operator.service.git.messages.GitLogResponse;
import com.payneteasy.dcagent.operator.service.git.messages.GitPullResponse;
import com.payneteasy.dcagent.operator.service.git.messages.GitStatusResponse;

/** Pulls only when nobody reads the working copy and no rollout is running. */
public class GatedGitService implements IGitService {

    private final IGitService  delegate;
    private final OperatorGate gate;

    public GatedGitService(IGitService aDelegate, OperatorGate aGate) {
        delegate = aDelegate;
        gate     = aGate;
    }

    @Override
    public GitLogResponse log(VoidRequest aRequest) {
        return delegate.log(aRequest);
    }

    @Override
    public GitPullResponse pull(VoidRequest aRequest) {
        return gate.changeRepository("the repository is being pulled", () -> delegate.pull(aRequest));
    }

    @Override
    public GitStatusResponse status(VoidRequest aRequest) {
        return delegate.status(aRequest);
    }
}
