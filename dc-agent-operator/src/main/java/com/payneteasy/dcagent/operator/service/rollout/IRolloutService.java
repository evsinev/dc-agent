package com.payneteasy.dcagent.operator.service.rollout;

import com.payneteasy.apiservlet.VoidRequest;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutContinueRequest;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutListResponse;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutNameRequest;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutPreviewRequest;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutPreviewResponse;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutRunIdRequest;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutRunRequest;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutRunResponse;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutRunsRequest;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutRunsResponse;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutStatusResponse;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutValidateRequest;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutYamlResponse;
import com.payneteasy.dcagent.operator.service.rollout.validate.RolloutValidation;

/** Group updates of apps, see {@code tools/dc-operator} in the documentation. */
public interface IRolloutService {

    RolloutListResponse list(VoidRequest aRequest);

    /** Asks the agents of one rollout. */
    RolloutStatusResponse status(RolloutNameRequest aRequest);

    /** Checks a YAML without asking agents. */
    RolloutValidation validate(RolloutValidateRequest aRequest);

    /** Checks every app; changes nothing on hosts and sends no signals. */
    RolloutPreviewResponse preview(RolloutPreviewRequest aRequest);

    RolloutRunResponse run(RolloutRunRequest aRequest);

    RolloutRunResponse viewRun(RolloutRunIdRequest aRequest);

    RolloutRunResponse continueRun(RolloutContinueRequest aRequest);

    RolloutRunResponse stopRun(RolloutRunIdRequest aRequest);

    /** The rest of an unfinished run as a YAML to preview. */
    RolloutYamlResponse resume(RolloutRunIdRequest aRequest);

    RolloutRunsResponse runs(RolloutRunsRequest aRequest);
}
