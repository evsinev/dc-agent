package com.payneteasy.dcagent.operator.service.rollout.validate;

import com.payneteasy.dcagent.operator.service.git.impl.RepoInspector;
import com.payneteasy.dcagent.operator.service.rollout.resolve.ResolvedRollout;
import com.payneteasy.dcagent.operator.service.rollout.resolve.RolloutResolver;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutParseResult;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutParser;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutProblem;

import java.util.ArrayList;
import java.util.List;

/** Everything that can be said about a rollout without asking an agent. */
public class RolloutValidator {

    private final RolloutParser   parser = new RolloutParser();
    private final RolloutResolver resolver;
    private final RepoInspector   repo;
    private final String          contextPath;

    public RolloutValidator(RolloutResolver aResolver, RepoInspector aRepo, String aContextPath) {
        resolver    = aResolver;
        repo        = aRepo;
        contextPath = aContextPath;
    }

    public RolloutValidation validate(String aFile, String aYaml) {
        RolloutParseResult parsed = parser.parse(aYaml);
        if (!parsed.isValid()) {
            return new RolloutValidation(aFile, false, parsed.title(), resolver.allProblems(parsed), List.of(), List.of(), null);
        }

        ResolvedRollout      resolved = resolver.resolve(parsed.definition());
        List<RolloutProblem> warnings = new ArrayList<>(resolved.warnings());
        String               commit   = parsed.definition().requiredCommit();
        if (commit != null) {
            addCommitWarning(commit, warnings);
        }
        boolean valid = resolved.problems().isEmpty();
        return new RolloutValidation(
                  aFile
                , valid
                , parsed.title()
                , resolved.problems()
                , warnings
                , resolved.steps().stream().map(ValidatedStep::of).toList()
                , valid ? OneOffLink.path(contextPath, aYaml) : null
        );
    }

    /** Not a problem: the operator may simply not have pulled the commit yet. */
    private void addCommitWarning(String aCommit, List<RolloutProblem> aWarnings) {
        try {
            if (!repo.isInHead(aCommit)) {
                aWarnings.add(new RolloutProblem(0, "The commit " + aCommit + " from 'requires' is not in HEAD of this repository; it cannot run before a pull brings it"));
            }
        } catch (RuntimeException e) {
            aWarnings.add(new RolloutProblem(0, "Cannot look for the commit " + aCommit + " from 'requires': there is no git history here"));
        }
    }
}
