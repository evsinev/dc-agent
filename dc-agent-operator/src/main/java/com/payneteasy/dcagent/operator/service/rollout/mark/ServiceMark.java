package com.payneteasy.dcagent.operator.service.rollout.mark;

import com.payneteasy.dcagent.operator.service.rollout.agent.ServiceSnapshot;
import com.payneteasy.dcagent.operator.service.rollout.resolve.ServiceKey;

/**
 * What the operator has left unfinished with a service. Kept on disk and written before the change
 * itself, so a crash or a lost answer cannot hide it.
 *
 * @param version     changes with every write
 * @param pending     files may be newer than the process; {@code null} — no
 * @param stopped     a rollout has stopped the service
 * @param stoppedProcess what ran when the service was told to stop
 * @param startLater  that rollout was going to start it again
 * @param runId       the last rollout run that touched the mark, {@code null} for a manual push
 */
public record ServiceMark(
          String      agentUrl
        , String      serviceName
        , String      host
        , String      appName
        , String      version
        , PendingType pending
        , long        pendingSince
        , boolean     stopped
        , long        stoppedSince
        , ServiceSnapshot.Process stoppedProcess
        , boolean     startLater
        , String      runId
) {

    public ServiceKey key() {
        return new ServiceKey(agentUrl, serviceName);
    }

    boolean isEmpty() {
        return pending == null && !stopped;
    }
}
