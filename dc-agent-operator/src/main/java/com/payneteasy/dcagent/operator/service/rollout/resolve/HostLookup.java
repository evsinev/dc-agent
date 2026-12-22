package com.payneteasy.dcagent.operator.service.rollout.resolve;

import com.payneteasy.dcagent.operator.service.config.IOperatorConfigService;
import com.payneteasy.dcagent.operator.service.config.model.TAgentHost;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Optional;
import java.util.function.Function;

/** Hosts of the operator config. A YAML error may quote the file, and the file holds agent keys. */
public class HostLookup implements Function<String, Optional<TAgentHost>> {

    private static final Logger LOG = LoggerFactory.getLogger(HostLookup.class);

    private final IOperatorConfigService configService;

    public HostLookup(IOperatorConfigService aConfigService) {
        configService = aConfigService;
    }

    @Override
    public Optional<TAgentHost> apply(String aHost) {
        try {
            return configService.findAgentHost(aHost);
        } catch (RuntimeException e) {
            LOG.error("Cannot read the operator config: {}", e.getClass().getName());
            // without the cause on purpose
            throw new IllegalStateException("The operator cannot read its config with hosts");
        }
    }
}
