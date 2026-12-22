package com.payneteasy.dcagent.operator.service.rollout.impl;

import com.payneteasy.apiservlet.VoidRequest;
import com.payneteasy.dcagent.operator.service.command.error.CommandApiError;
import com.payneteasy.dcagent.operator.service.error.ReadableException;
import com.payneteasy.dcagent.operator.service.gate.OperatorGate;
import com.payneteasy.dcagent.operator.service.git.impl.RepoInspector;
import com.payneteasy.dcagent.operator.service.git.model.RepoHead;
import com.payneteasy.dcagent.operator.service.rollout.IRolloutService;
import com.payneteasy.dcagent.operator.service.rollout.agent.ObservedService;
import com.payneteasy.dcagent.operator.service.rollout.agent.RolloutClock;
import com.payneteasy.dcagent.operator.service.rollout.agent.ServiceRunState;
import com.payneteasy.dcagent.operator.service.rollout.files.RolloutFiles;
import com.payneteasy.dcagent.operator.service.rollout.mark.PendingType;
import com.payneteasy.dcagent.operator.service.rollout.mark.ServiceMark;
import com.payneteasy.dcagent.operator.service.rollout.mark.ServiceMarkStore;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutContinueRequest;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutListResponse;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutListResponse.UnfinishedService;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutNameRequest;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutPreviewRequest;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutPreviewResponse;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutPreviewResponse.RawCheck;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutRunIdRequest;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutRunRequest;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutRunResponse;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutRunsRequest;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutRunsResponse;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutStatusResponse;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutStatusType;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutValidateRequest;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutYamlResponse;
import com.payneteasy.dcagent.operator.service.rollout.plan.AppCheck;
import com.payneteasy.dcagent.operator.service.rollout.plan.RolloutPlan;
import com.payneteasy.dcagent.operator.service.rollout.plan.RolloutPlanner;
import com.payneteasy.dcagent.operator.service.rollout.preview.AgentCalls;
import com.payneteasy.dcagent.operator.service.rollout.preview.PreviewCache;
import com.payneteasy.dcagent.operator.service.rollout.preview.RolloutPreview;
import com.payneteasy.dcagent.operator.service.rollout.resolve.AppTarget;
import com.payneteasy.dcagent.operator.service.rollout.resolve.ResolvedRollout;
import com.payneteasy.dcagent.operator.service.rollout.resolve.RolloutResolver;
import com.payneteasy.dcagent.operator.service.rollout.run.ResumeYaml;
import com.payneteasy.dcagent.operator.service.rollout.run.RolloutRuns;
import com.payneteasy.dcagent.operator.service.rollout.run.RunRecord;
import com.payneteasy.dcagent.operator.service.rollout.run.RunStatus;
import com.payneteasy.dcagent.operator.service.rollout.run.RunSummary;
import com.payneteasy.dcagent.operator.service.rollout.run.StepRecord;
import com.payneteasy.dcagent.operator.service.rollout.validate.RolloutValidation;
import com.payneteasy.dcagent.operator.service.rollout.validate.RolloutValidator;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutDefinition;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutParseResult;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutParser;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutProblem;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutStep;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutStepType;
import com.payneteasy.mini.core.error.exception.ApiErrorException;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

public class RolloutServiceImpl implements IRolloutService {

    private static final long INTERRUPTED_FOR_MS = 7 * 24 * 3_600_000L;

    private final RolloutParser    parser   = new RolloutParser();
    private final RolloutPlanner   planner  = new RolloutPlanner();
    private final PreviewCache     previews = new PreviewCache();
    private final RolloutFiles     files;
    private final RepoInspector    repo;
    private final List<String>     repoDirs;
    private final RolloutResolver  resolver;
    private final RolloutValidator validator;
    private final AgentCalls       calls;
    private final ServiceMarkStore marks;
    private final RolloutRuns      runs;
    private final OperatorGate     gate;
    private final RolloutClock     clock;

    /** @param aRepoDirs directories of the repository a rollout is made of: apps, tasks, rollouts */
    public RolloutServiceImpl(
              RolloutFiles     aFiles
            , RepoInspector    aRepo
            , List<String>     aRepoDirs
            , RolloutResolver  aResolver
            , RolloutValidator aValidator
            , AgentCalls       aCalls
            , ServiceMarkStore aMarks
            , RolloutRuns      aRuns
            , OperatorGate     aGate
            , RolloutClock     aClock
    ) {
        files     = aFiles;
        repo      = aRepo;
        repoDirs  = List.copyOf(aRepoDirs);
        resolver  = aResolver;
        validator = aValidator;
        calls     = aCalls;
        marks     = aMarks;
        runs      = aRuns;
        gate      = aGate;
        clock     = aClock;
    }

    //region list

    @Override
    public RolloutListResponse list(VoidRequest aRequest) {
        return readable(this::doList);
    }

    private RolloutListResponse doList() {
        List<RunSummary> history = runs.list();
        return gate.readRepository(() -> new RolloutListResponse(
                  repoDirs.get(repoDirs.size() - 1)
                , repo.head()
                , files.names().stream().map(it -> item(it, history)).toList()
                , files.ignoredFiles()
                , history.stream().filter(it -> it.status().isActive()).findFirst().orElse(null)
                , unfinished(history)
                , interrupted(history)
                , marks.version()
        ));
    }

    private RolloutListResponse.Item item(String aName, List<RunSummary> aHistory) {
        RolloutParseResult parsed = parser.parse(files.read(aName).orElse(""));
        List<String>       apps   = parsed.isValid()
                ? parsed.definition().steps().stream().map(RolloutStep::app).filter(Objects::nonNull).distinct().toList()
                : List.of();
        RunSummary lastRun = aHistory.stream().filter(it -> aName.equals(it.name())).findFirst().orElse(null);
        return new RolloutListResponse.Item(aName, parsed.title(), apps, lastRun);
    }

    /**
     * One-off runs cut by a restart of the operator. Their services may all be in order, so no mark
     * tells that the rest was never done. Until later runs have done every step of it, or for a week.
     */
    private List<RunSummary> interrupted(List<RunSummary> aHistory) {
        List<RunSummary> result = new ArrayList<>();
        Set<String>      done   = new HashSet<>();
        long             oldest = clock.now() - INTERRUPTED_FOR_MS;
        // newest first
        for (RunSummary run : aHistory) {
            if (run.isOneOff() && run.status() == RunStatus.INTERRUPTED && run.startedAt() > oldest && !done.containsAll(run.unfinishedSteps())) {
                result.add(run);
            }
            done.addAll(run.doneSteps());
        }
        return result;
    }

    /** A process that was told to stop and is still ending is not a running service. */
    private Map<String, ObservedService> observe(Collection<AppTarget> aTargets) {
        Map<String, ObservedService> services = new HashMap<>(calls.observe(aTargets));
        for (AppTarget target : aTargets) {
            ObservedService service = services.get(target.appName());
            if (marks.isStopping(target.key(), service.last())) {
                services.put(target.appName(), ObservedService.unknown("it was told to stop, and its process has not ended yet; restart it by hand if it never does"));
            }
        }
        return services;
    }

    private List<UnfinishedService> unfinished(List<RunSummary> aHistory) {
        Map<String, RunSummary> ended = new HashMap<>();
        aHistory.stream().filter(it -> it.isOneOff() && !it.status().isActive()).forEach(it -> ended.put(it.runId(), it));
        return marks.all().stream()
                .filter(it -> ended.containsKey(it.runId()))
                .map(it -> unfinished(it, ended.get(it.runId()).title()))
                .toList();
    }

    private static UnfinishedService unfinished(ServiceMark aMark, String aTitle) {
        return new UnfinishedService(aMark.runId(), aTitle, aMark.appName(), aMark.host(), aMark.serviceName(), aMark.stopped(), aMark.pending());
    }

    private RolloutRunResponse runResponse(RunRecord aRun) {
        // while it runs, a mark is only a precaution
        List<UnfinishedService> left = aRun.getStatus().isActive() ? List.of()
                : marks.all().stream().filter(it -> aRun.getRunId().equals(it.runId())).map(it -> unfinished(it, aRun.getTitle())).toList();
        return new RolloutRunResponse(aRun, clock.now(), left);
    }

    @Override
    public RolloutStatusResponse status(RolloutNameRequest aRequest) {
        return readable(() -> doStatus(aRequest));
    }

    private RolloutStatusResponse doStatus(RolloutNameRequest aRequest) {
        Optional<RunRecord> active = runs.active();
        if (active.isPresent() && Objects.equals(aRequest.name(), active.get().getName())) {
            return new RolloutStatusResponse(RolloutStatusType.RUNNING, active.get().getStatus() == RunStatus.PAUSED ? "Paused" : null, 0, 0);
        }

        Loaded loaded = load(aRequest.name());
        if (loaded.rollout == null) {
            return new RolloutStatusResponse(RolloutStatusType.INVALID, text(loaded.problems), 0, 0);
        }
        Collection<AppTarget> targets = loaded.rollout.targets().values();
        int                   total   = targets.size();

        List<String> stopped = new ArrayList<>();
        List<String> pending = new ArrayList<>();
        for (AppTarget target : targets) {
            Optional<ServiceMark> mark = marks.find(target.key());
            if (mark.isPresent() && isStillStopped(target, mark.get())) {
                stopped.add(target.address().label());
            } else if (mark.isPresent() && mark.get().pending() != null) {
                pending.add(target.address().label());
            }
        }
        if (!stopped.isEmpty()) {
            return new RolloutStatusResponse(RolloutStatusType.STOPPED_BY_ROLLOUT, "May be stopped by a rollout: " + String.join(", ", stopped), 0, total);
        }
        if (!pending.isEmpty()) {
            return new RolloutStatusResponse(RolloutStatusType.RESTART_PENDING, "Files may be new, and the process older than them: " + String.join(", ", pending), 0, total);
        }

        Set<String>           updated = apps(loaded.rollout, RolloutStepType.UPDATE);
        // also of apps that are only stopped or started: OK must not hide a host that does not answer
        Map<String, AppCheck> checks  = calls.checkShared(targets, loaded.version());
        List<String>          errors  = new ArrayList<>();
        checks.forEach((app, check) -> {
            if (check.error() != null) {
                errors.add(app + ": " + check.error());
            } else if (!check.report().unknown().isEmpty()) {
                errors.add(app + ": unknown lines in the check");
            }
        });
        if (!errors.isEmpty()) {
            return new RolloutStatusResponse(RolloutStatusType.ERROR, String.join("\n", errors), 0, updated.size());
        }
        int drift = (int) updated.stream().filter(it -> checks.get(it).report().hasChanges()).count();
        return new RolloutStatusResponse(drift > 0 ? RolloutStatusType.DRIFT : RolloutStatusType.OK, null, drift, updated.size());
    }

    /** Somebody may have started it on the host itself. */
    private boolean isStillStopped(AppTarget aTarget, ServiceMark aMark) {
        if (!aMark.stopped()) {
            return false;
        }
        ServiceRunState state = observe(List.of(aTarget)).get(aTarget.appName()).state();
        if (state != ServiceRunState.RUNNING || runs.active().isPresent()) {
            return true;
        }
        if (aMark.pending() == null) {
            marks.clearIfSame(aMark);
        } else {
            marks.clearStoppedIfSame(aMark);
        }
        return false;
    }

    //endregion

    @Override
    public RolloutValidation validate(RolloutValidateRequest aRequest) {
        return readable(() -> doValidate(aRequest));
    }

    private RolloutValidation doValidate(RolloutValidateRequest aRequest) {
        return gate.readRepository(() -> validator.validate("-", required(aRequest.yaml(), "yaml")));
    }

    //region preview

    @Override
    public RolloutPreviewResponse preview(RolloutPreviewRequest aRequest) {
        return readable(() -> doPreview(aRequest));
    }

    private RolloutPreviewResponse doPreview(RolloutPreviewRequest aRequest) {
        Loaded loaded = aRequest.name() != null ? load(aRequest.name()) : loadOneOff(required(aRequest.yaml(), "name or yaml"));
        long   now    = clock.now();
        if (loaded.rollout == null) {
            return new RolloutPreviewResponse(null, loaded.name, loaded.title, loaded.yaml, loaded.head, now, false, "", loaded.needsPull, loaded.uncommitted
                    , loaded.problems, List.of(), List.of(), List.of(), List.of());
        }

        ResolvedRollout              rollout  = loaded.rollout;
        Collection<AppTarget>        targets  = rollout.targets().values();
        Set<String>                  toCheck  = apps(rollout, RolloutStepType.UPDATE, RolloutStepType.START);
        Map<String, PendingType>     pending  = pending(targets);
        Map<String, ObservedService> services = observe(targets);
        Map<String, AppCheck>        checks   = calls.check(targets.stream().filter(it -> toCheck.contains(it.appName())).toList());
        RolloutPlan                  plan     = planner.plan(rollout, checks, services, pending);

        String previewId = plan.isReady() ? UUID.randomUUID().toString() : null;
        if (previewId != null) {
            previews.put(new RolloutPreview(previewId, loaded.name, loaded.title, loaded.yaml, loaded.head, List.copyOf(targets), plan, now), now);
        }
        return new RolloutPreviewResponse(previewId, loaded.name, loaded.title, loaded.yaml, loaded.head, now, plan.isReady(), plan.summary(), false, loaded.uncommitted
                , plan.problems(), plan.warnings(), plan.steps().stream().map(StepRecord::of).toList(), plan.changes(), rawChecks(targets, checks));
    }

    private static List<RawCheck> rawChecks(Collection<AppTarget> aTargets, Map<String, AppCheck> aChecks) {
        return aTargets.stream()
                .filter(it -> aChecks.containsKey(it.appName()))
                .map(it -> {
                    AppCheck check = aChecks.get(it.appName());
                    return new RawCheck(it.appName(), it.host(), check.error() != null ? check.error() : check.report().normalized());
                })
                .toList();
    }

    private Map<String, PendingType> pending(Collection<AppTarget> aTargets) {
        Map<String, PendingType> pending = new HashMap<>();
        for (AppTarget target : aTargets) {
            marks.find(target.key()).map(ServiceMark::pending).ifPresent(it -> pending.put(target.appName(), it));
        }
        return pending;
    }

    private static Set<String> apps(ResolvedRollout aRollout, RolloutStepType... aTypes) {
        Set<RolloutStepType> types = Set.of(aTypes);
        Set<String>          apps  = new LinkedHashSet<>();
        aRollout.steps().stream().filter(it -> types.contains(it.step().type())).forEach(it -> apps.add(it.step().app()));
        return apps;
    }

    private Loaded load(String aName) {
        return gate.readRepository(() -> {
            String yaml = files.read(required(aName, "name"))
                    .orElseThrow(() -> new ApiErrorException(CommandApiError.of(404, "No rollout '" + aName + "' in the repository")));
            return load(aName, yaml);
        });
    }

    private Loaded loadOneOff(String aYaml) {
        return gate.readRepository(() -> load(null, aYaml));
    }

    /** Everything from the working copy at one moment: a pull waits. */
    private Loaded load(String aName, String aYaml) {
        Loaded loaded = new Loaded();
        loaded.name        = aName;
        loaded.yaml        = aYaml;
        loaded.head        = repo.head();
        loaded.uncommitted = repo.uncommitted(repoDirs);

        RolloutParseResult parsed = parser.parse(aYaml);
        loaded.title = parsed.title();
        if (!parsed.isValid()) {
            loaded.problems = resolver.allProblems(parsed);
            return loaded;
        }
        String commit = parsed.definition().requiredCommit();
        if (commit != null && !repo.isInHead(commit)) {
            loaded.needsPull = true;
            loaded.problems  = List.of(new RolloutProblem(0, "The commit " + commit + " this rollout was written for is not in the operator's working copy; pull from git"));
            return loaded;
        }
        ResolvedRollout rollout = resolver.resolve(parsed.definition());
        loaded.problems = rollout.problems();
        loaded.rollout  = rollout.problems().isEmpty() ? rollout : null;
        return loaded;
    }

    //endregion

    //region run

    @Override
    public RolloutRunResponse run(RolloutRunRequest aRequest) {
        return readable(() -> doRun(aRequest));
    }

    private synchronized RolloutRunResponse doRun(RolloutRunRequest aRequest) {
        RolloutPreview preview = previews.find(aRequest.previewId(), clock.now())
                .orElseThrow(() -> conflict("This preview has expired or has already been run; check again"));

        Set<Object> resources = new LinkedHashSet<>();
        resources.add(OperatorGate.REPOSITORY);
        preview.targets().forEach(it -> resources.add(it.key()));
        OperatorGate.Lease lease   = gate.acquire("the rollout '" + preview.title() + "' is running", resources);
        boolean            started = false;
        try {
            // the working copy cannot change from here on
            RepoHead head = gate.readRepository(repo::head);
            if (!head.commit().equals(preview.head().commit())) {
                throw conflict("The repository has moved from " + preview.head().shortCommit() + " to " + head.shortCommit() + " since the preview; check again");
            }
            previews.remove(preview.previewId());
            RunRecord record = record(preview);
            runs.start(record, preview.plan().steps(), lease);
            started = true;
            return viewRun(new RolloutRunIdRequest(record.getRunId()));
        } finally {
            if (!started) {
                lease.close();
            }
        }
    }

    private RunRecord record(RolloutPreview aPreview) {
        return RunRecord.builder()
                .runId         ( runs.newRunId()                )
                .name          ( aPreview.name()                )
                .title         ( aPreview.title()               )
                .yaml          ( aPreview.yaml()                )
                .commit        ( aPreview.head().commit()       )
                .commitMessage ( aPreview.head().shortMessage() )
                .summary       ( aPreview.plan().summary()      )
                .status        ( RunStatus.RUNNING              )
                .startedAt     ( clock.now()                    )
                .steps         ( aPreview.plan().steps().stream().map(StepRecord::of).toList() )
                .changes       ( aPreview.plan().changes()      )
                .build();
    }

    @Override
    public RolloutRunResponse viewRun(RolloutRunIdRequest aRequest) {
        return readable(() -> runResponse(findRun(aRequest.runId())));
    }

    @Override
    public RolloutRunResponse continueRun(RolloutContinueRequest aRequest) {
        if (aRequest.stepIndex() == null || !runs.continueRun(required(aRequest.runId(), "runId"), aRequest.stepIndex())) {
            throw conflict("The run is not at this pause any more");
        }
        return viewRun(new RolloutRunIdRequest(aRequest.runId()));
    }

    @Override
    public RolloutRunResponse stopRun(RolloutRunIdRequest aRequest) {
        if (!runs.stopRun(required(aRequest.runId(), "runId"))) {
            throw conflict("The run is already finished");
        }
        return viewRun(aRequest);
    }

    @Override
    public RolloutRunsResponse runs(RolloutRunsRequest aRequest) {
        return new RolloutRunsResponse(runs.list().stream().filter(it -> Objects.equals(it.name(), aRequest.name())).toList());
    }

    @Override
    public RolloutYamlResponse resume(RolloutRunIdRequest aRequest) {
        return readable(() -> doResume(aRequest));
    }

    private RolloutYamlResponse doResume(RolloutRunIdRequest aRequest) {
        RunRecord run = findRun(aRequest.runId());
        if (run.getStatus().isActive()) {
            throw conflict("The run is still in progress");
        }
        RolloutDefinition definition = parser.parse(run.getYaml()).definition();
        if (definition == null) {
            throw conflict("The YAML of this run is not valid for this version of the operator");
        }
        ResolvedRollout              rollout  = gate.readRepository(() -> resolver.resolve(definition));
        Map<String, ObservedService> services = observe(rollout.targets().values());
        ResumeYaml resume = new ResumeYaml(app -> {
            AppTarget target = rollout.targets().get(app);
            return target == null ? null : new ResumeYaml.Service(services.get(app).state(), marks.find(target.key()).orElse(null));
        });
        return new RolloutYamlResponse(resume.create(run, definition).orElse(""));
    }

    private RunRecord findRun(String aRunId) {
        return runs.find(aRunId).orElseThrow(() -> new ApiErrorException(CommandApiError.of(404, "No such run")));
    }

    //endregion

    /** Errors made to be read are shown; the others may quote anything, they are only in the log. */
    private static <T> T readable(Supplier<T> aCall) {
        try {
            return aCall.get();
        } catch (ApiErrorException e) {
            throw e;
        } catch (ReadableException e) {
            throw new ApiErrorException(CommandApiError.of(500, e.getMessage()), e);
        }
    }

    private static ApiErrorException conflict(String aMessage) {
        return new ApiErrorException(CommandApiError.of(409, aMessage));
    }

    private static String required(String aValue, String aName) {
        if (aValue == null || aValue.isBlank()) {
            throw new ApiErrorException(CommandApiError.of(400, "No " + aName + " in the request"));
        }
        return aValue;
    }

    private static String text(List<RolloutProblem> aProblems) {
        return String.join("\n", aProblems.stream().map(it -> (it.line() > 0 ? "line " + it.line() + ": " : "") + it.message()).toList());
    }

    /** A rollout and the working copy it was read from. */
    private static final class Loaded {
        private String               name;
        private String               title;
        private String               yaml;
        private RepoHead             head;
        private List<String>         uncommitted;
        private boolean              needsPull;
        private List<RolloutProblem> problems;
        /** {@code null} when there are problems. */
        private ResolvedRollout      rollout;

        /** Uncommitted edits do not change HEAD, so nothing is reused while there are any. */
        private String version() {
            return uncommitted.isEmpty() ? head.commit() : UUID.randomUUID().toString();
        }
    }
}
