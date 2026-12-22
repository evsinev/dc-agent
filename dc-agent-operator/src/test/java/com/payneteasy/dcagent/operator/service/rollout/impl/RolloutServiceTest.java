package com.payneteasy.dcagent.operator.service.rollout.impl;

import com.payneteasy.apiservlet.VoidRequest;
import com.payneteasy.dcagent.core.remote.agent.controlplane.model.ServiceActionType;
import com.payneteasy.dcagent.core.task.send.SendTaskResult;
import com.payneteasy.dcagent.operator.service.app.impl.AppServiceImpl;
import com.payneteasy.dcagent.operator.service.command.error.CommandApiError;
import com.payneteasy.dcagent.operator.service.config.model.TAgentHost;
import com.payneteasy.dcagent.operator.service.gate.OperatorGate;
import com.payneteasy.dcagent.operator.service.git.impl.RepoInspector;
import com.payneteasy.dcagent.operator.service.rollout.FakeAgent;
import com.payneteasy.dcagent.operator.service.rollout.RepoFixture;
import com.payneteasy.dcagent.operator.service.rollout.TestClock;
import com.payneteasy.dcagent.operator.service.rollout.files.RolloutFiles;
import com.payneteasy.dcagent.operator.service.rollout.manual.ManualChanges;
import com.payneteasy.dcagent.operator.service.rollout.mark.PendingType;
import com.payneteasy.dcagent.operator.service.rollout.mark.ServiceMark;
import com.payneteasy.dcagent.operator.service.rollout.mark.ServiceMarkStore;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutContinueRequest;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutListResponse;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutNameRequest;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutPreviewRequest;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutPreviewResponse;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutRunIdRequest;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutRunRequest;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutRunsRequest;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutStatusResponse;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutStatusType;
import com.payneteasy.dcagent.operator.service.rollout.plan.StepEffect;
import com.payneteasy.dcagent.operator.service.rollout.preview.AgentCalls;
import com.payneteasy.dcagent.operator.service.rollout.preview.PreviewCache;
import com.payneteasy.dcagent.operator.service.rollout.resolve.AppTarget;
import com.payneteasy.dcagent.operator.service.rollout.resolve.RolloutResolver;
import com.payneteasy.dcagent.operator.service.rollout.resolve.ServiceAddress;
import com.payneteasy.dcagent.operator.service.rollout.resolve.TaskArchive;
import com.payneteasy.dcagent.operator.service.rollout.run.RolloutRuns;
import com.payneteasy.dcagent.operator.service.rollout.run.RunRecord;
import com.payneteasy.dcagent.operator.service.rollout.run.RunStatus;
import com.payneteasy.dcagent.operator.service.rollout.run.RunStore;
import com.payneteasy.dcagent.operator.service.rollout.resolve.ServiceKey;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutListResponse.UnfinishedService;
import com.payneteasy.dcagent.operator.service.rollout.messages.RolloutValidateRequest;
import com.payneteasy.dcagent.operator.service.rollout.agent.ServiceSnapshot;
import com.payneteasy.dcagent.operator.service.rollout.run.RunSummary;
import com.payneteasy.dcagent.operator.service.rollout.run.StepRecord;
import com.payneteasy.dcagent.operator.service.rollout.run.StepStatus;
import com.payneteasy.dcagent.operator.service.rollout.validate.RolloutValidator;
import com.payneteasy.dcagent.operator.service.taskcreate.impl.TaskCreateServiceImpl;
import com.payneteasy.mini.core.error.exception.ApiErrorException;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

import static com.payneteasy.dcagent.operator.service.rollout.FakeAgent.change;
import static com.payneteasy.dcagent.operator.service.rollout.FakeAgent.configChange;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/** The whole service against hosts with a simulated supervise. */
public class RolloutServiceTest {

    private static final String HEAD = "title: deploy\ndefaults: { activate: HANGUP, verify: { stable: 5s, timeout: 20s } }\n";
    private static final String TWO  = HEAD + "steps:\n  - update: api-1\n  - update: api-2\n";

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    private final TestClock    clock = new TestClock();
    private final FakeAgent    agent = new FakeAgent(clock);
    private OperatorGate       gate  = new OperatorGate();

    private RepoFixture        repo;
    private File               runsDir;
    private ServiceMarkStore   marks;
    private RolloutRuns        runs;
    private RolloutServiceImpl service;
    private ManualChanges      manual;
    /** Called while a mark is being written. */
    private Runnable           onMark = () -> { };

    @Before
    public void setUp() throws Exception {
        repo = new RepoFixture(folder.newFolder("repo")).task("api")
                .app("api-1", "api", "host-1").app("api-2", "api", "host-2").app("api-3", "api", "host-3")
                .rollout("deploy", TWO);
        repo.commit("first");
        runsDir = new File(folder.getRoot(), "runs-dir");
        for (int i = 1; i <= 3; i++) {
            agent.running("host-" + i);
        }
        start();
    }

    /** A new operator process over the same files. */
    private void start() {
        marks = new ServiceMarkStore(runsDir) {
            @Override
            public void markPending(ServiceAddress aService, String aAppName, PendingType aType, String aRunId, long aNow) {
                onMark.run();
                super.markPending(aService, aAppName, aType, aRunId, aNow);
            }

            @Override
            public void renew(ServiceKey aKey, String aRunId) {
                onMark.run();
                super.renew(aKey, aRunId);
            }

            @Override
            public void markStopped(ServiceAddress aService, String aAppName, boolean aStartLater, String aRunId, long aNow, ServiceSnapshot.Process aProcess) {
                onMark.run();
                super.markStopped(aService, aAppName, aStartLater, aRunId, aNow, aProcess);
            }
        };
        runs  = new RolloutRuns(new RunStore(runsDir, 200), marks, agent, clock);
        runs.markInterrupted();
        RepoInspector   inspector = new RepoInspector(repo.dir());
        RolloutResolver resolver  = new RolloutResolver(new AppServiceImpl(new File(repo.dir(), "apps")), new TaskCreateServiceImpl(new File(repo.dir(), "tasks"))
                , host -> Optional.of(TAgentHost.builder().name(host).url("http://" + host).build()));
        service = new RolloutServiceImpl(new RolloutFiles(new File(repo.dir(), "rollouts")), inspector, List.of("apps", "tasks", "rollouts"), resolver
                , new RolloutValidator(resolver, inspector, "/dc-operator"), new AgentCalls(agent, clock), marks, runs, gate, clock);
        manual  = new ManualChanges(gate, marks, agent, clock, Runnable::run);
    }

    //region helpers

    private RolloutPreviewResponse preview(String aYaml) {
        return service.preview(new RolloutPreviewRequest(null, aYaml));
    }

    private String startRun(RolloutPreviewResponse aPreview) {
        assertThat(aPreview.problems()).isEmpty();
        return service.run(new RolloutRunRequest(aPreview.previewId())).run().getRunId();
    }

    private RunRecord await(String aRunId, Predicate<RunRecord> aCondition) throws Exception {
        long deadline = System.currentTimeMillis() + 20_000;
        while (true) {
            RunRecord run = service.viewRun(new RolloutRunIdRequest(aRunId)).run();
            if (aCondition.test(run)) {
                return run;
            }
            assertThat(System.currentTimeMillis()).as("still " + run.getStatus()).isLessThan(deadline);
            Thread.sleep(5);
        }
    }

    private RunRecord finish(String aRunId) throws Exception {
        RunRecord run = await(aRunId, it -> !it.getStatus().isActive());
        // the lease goes right after the last save
        long deadline = System.currentTimeMillis() + 5_000;
        while (System.currentTimeMillis() < deadline) {
            try (OperatorGate.Lease lease = gate.acquire("test", List.of(OperatorGate.REPOSITORY))) {
                return run;
            } catch (ApiErrorException e) {
                Thread.sleep(5);
            }
        }
        throw new AssertionError("The run holds the repository after its end");
    }

    private RunRecord run(String aYaml) throws Exception {
        return finish(startRun(preview(aYaml)));
    }

    private static List<StepStatus> statuses(RunRecord aRun) {
        return aRun.getSteps().stream().map(StepRecord::getStatus).toList();
    }

    private static List<StepEffect> effects(RolloutPreviewResponse aPreview) {
        return aPreview.steps().stream().map(StepRecord::getEffect).toList();
    }

    private static List<String> problems(RolloutPreviewResponse aPreview) {
        return aPreview.problems().stream().map(it -> it.line() + ": " + it.message()).toList();
    }

    private RolloutStatusResponse status() {
        return service.status(new RolloutNameRequest("deploy"));
    }

    private String resume(String aRunId) {
        String yaml = service.resume(new RolloutRunIdRequest(aRunId)).yaml();
        if (!yaml.isEmpty()) {
            assertThat(service.validate(new RolloutValidateRequest(yaml)).problems()).as(yaml).isEmpty();
        }
        return yaml;
    }

    private static ServiceAddress address(int aHost) {
        return new ServiceAddress("host-" + aHost, "http://host-" + aHost, "api-svc");
    }

    private Optional<ServiceMark> mark(int aHost) {
        return marks.find(address(aHost).key());
    }

    private AppTarget target(int aHost) throws Exception {
        try (var zip = new TaskCreateServiceImpl(new File(repo.dir(), "tasks")).createTaskZipFile("api")) {
            return new AppTarget("api-" + aHost, "api", "host-" + aHost, "http://host-" + aHost, TaskArchive.read(Files.readAllBytes(zip.getFile().toPath())));
        }
    }

    private static CommandApiError error(ThrowingCallable aCall) {
        return (CommandApiError) catchThrowableOfType(ApiErrorException.class, aCall).getError();
    }

    //endregion

    @Test
    public void updates_only_what_differs_and_verifies_a_new_process() throws Exception {
        agent.checks.put("host-2", configChange("api"));
        assertThat(status()).isEqualTo(new RolloutStatusResponse(RolloutStatusType.DRIFT, null, 1, 2));

        RolloutPreviewResponse preview = service.preview(new RolloutPreviewRequest("deploy", null));

        assertThat(preview.ready()).isTrue();
        assertThat(preview.summary()).isEqualTo("update 1 app");
        assertThat(effects(preview)).containsExactly(StepEffect.SKIP, StepEffect.UPDATE);
        assertThat(preview.changes()).hasSize(1);
        assertThat(agent.changes).as("a preview changes nothing").isEmpty();

        List<PendingType> pendingAtPush = new ArrayList<>();
        agent.before = it -> pendingAtPush.add(new ServiceMarkStore(runsDir).find(address(2).key()).map(ServiceMark::pending).orElse(null));
        RunRecord run = finish(startRun(preview));

        assertThat(run.getStatus()).isEqualTo(RunStatus.DONE);
        assertThat(run.getMessage()).isEqualTo("1 updated, 1 skipped");
        assertThat(run.getName()).isEqualTo("deploy");
        assertThat(statuses(run)).containsExactly(StepStatus.SKIPPED, StepStatus.DONE);
        assertThat(agent.changes).containsExactly("push host-2", "svc -h host-2");
        assertThat(pendingAtPush).as("on disk before the push").containsExactly(PendingType.RESTART, PendingType.RESTART);
        assertThat(marks.all()).isEmpty();
        assertThat(status().status()).isEqualTo(RolloutStatusType.OK);
        assertThat(service.runs(new RolloutRunsRequest("deploy")).runs()).hasSize(1);
        assertThat(service.runs(new RolloutRunsRequest(null)).runs()).isEmpty();
    }

    @Test
    public void nothing_to_do_cannot_run() {
        RolloutPreviewResponse preview = preview(TWO);

        assertThat(preview.ready()).isFalse();
        assertThat(preview.previewId()).isNull();
        assertThat(preview.problems()).isEmpty();
        assertThat(preview.summary()).isEmpty();
    }

    @Test
    public void a_crash_after_the_update_stops_the_run_and_the_rest_can_be_continued() throws Exception {
        agent.checks.put("host-1", configChange("api"));
        agent.checks.put("host-2", configChange("api"));
        RolloutPreviewResponse preview = preview(TWO);
        agent.before = it -> {
            if (it.equals("svc -h host-1")) {
                agent.crashing.add("host-1");
            }
        };

        RunRecord run = finish(startRun(preview));

        assertThat(run.getStatus()).isEqualTo(RunStatus.FAILED);
        assertThat(statuses(run)).containsExactly(StepStatus.FAILED, StepStatus.PENDING);
        assertThat(run.getMessage()).isEqualTo("api-1: files written, not confirmed; 1 not touched");
        assertThat(run.getSteps().get(0).getStatusText()).contains("does not stay up").contains("files on api-svc on host-1 may already be new");
        assertThat(run.getSteps().get(0).getLogLines()).isEqualTo("log of host-1");
        assertThat(agent.changes).containsExactly("push host-1", "svc -h host-1");
        assertThat(mark(1).orElseThrow().pending()).isEqualTo(PendingType.RESTART);
        assertThat(status().status()).as("the files are the same, the process is not").isEqualTo(RolloutStatusType.RESTART_PENDING);

        RolloutListResponse list = service.list(VoidRequest.VOID_REQUEST);
        assertThat(list.unfinished()).hasSize(1);
        assertThat(list.unfinished().get(0).runId()).isEqualTo(run.getRunId());

        agent.crashing.clear();
        agent.before = it -> { };
        RolloutPreviewResponse rest = preview(resume(run.getRunId()));
        assertThat(rest.title()).isEqualTo("Continue: deploy");
        assertThat(effects(rest)).containsExactly(StepEffect.ACTIVATE, StepEffect.UPDATE);
        assertThat(rest.summary()).isEqualTo("update 1 app, restart 1 app");
        assertThat(finish(startRun(rest)).getStatus()).isEqualTo(RunStatus.DONE);
        assertThat(marks.all()).isEmpty();
    }

    @Test
    public void stop_start_writes_files_while_the_service_is_stopped() throws Exception {
        agent.checks.put("host-1", configChange("api"));
        List<Boolean> running = new ArrayList<>();
        agent.before = it -> running.add(agent.isRunning("host-1"));

        RunRecord run = run(HEAD + "steps:\n  - update: api-1\n    activate: STOP_START\n");

        assertThat(run.getStatus()).isEqualTo(RunStatus.DONE);
        assertThat(agent.changes).containsExactly("svc -d host-1", "push host-1", "svc -u host-1");
        assertThat(running).containsExactly(true, false, false);
        assertThat(marks.all()).isEmpty();
    }

    @Test
    public void a_service_left_stopped_by_a_failure_is_loud_and_continues_with_its_files_first() throws Exception {
        agent.checks.put("host-1", configChange("api"));
        agent.brokenPush.add("host-1");
        repo.rollout("deploy", HEAD + "steps:\n  - update: api-1\n    activate: STOP_START\n");
        repo.commit("stop start");

        RunRecord run = finish(startRun(service.preview(new RolloutPreviewRequest("deploy", null))));

        assertThat(run.getStatus()).isEqualTo(RunStatus.FAILED);
        assertThat(agent.changes).as("never started by itself").containsExactly("svc -d host-1", "push host-1");
        assertThat(run.getSteps().get(0).getStatusText()).contains("No space left").contains("may be stopped by this rollout");
        assertThat(status().status()).isEqualTo(RolloutStatusType.STOPPED_BY_ROLLOUT);

        // a bare start could run half-written files
        assertThat(problems(preview(HEAD + "steps:\n  - start: api-1\n"))).hasSize(1).allMatch(it -> it.contains("half-written"));

        String yaml = resume(run.getRunId());
        assertThat(yaml.indexOf("update: api-1")).isPositive().isLessThan(yaml.indexOf("start: api-1"));
        agent.brokenPush.clear();
        agent.changes.clear();
        assertThat(run(yaml).getStatus()).isEqualTo(RunStatus.DONE);
        assertThat(agent.changes).containsExactly("push host-1", "svc -u host-1");
        assertThat(marks.all()).isEmpty();
    }

    @Test
    public void stop_update_start_of_different_services() throws Exception {
        agent.checks.put("host-1", configChange("api"));

        RolloutPreviewResponse preview = preview(HEAD + "steps:\n  - stop: api-3\n  - stop: api-1\n  - update: api-1\n  - update: api-2\n  - start: api-1\n");
        assertThat(effects(preview)).containsExactly(StepEffect.STOP, StepEffect.STOP, StepEffect.WRITE_FILES, StepEffect.SKIP, StepEffect.START);
        assertThat(preview.summary()).isEqualTo("update 1 app, leave 1 stopped");
        RunRecord run = finish(startRun(preview));

        assertThat(run.getStatus()).isEqualTo(RunStatus.DONE);
        assertThat(agent.changes).containsExactly("svc -d host-3", "svc -d host-1", "push host-1", "svc -u host-1");
        assertThat(marks.all()).as("host-3 is stopped on purpose").isEmpty();
    }

    @Test
    public void an_update_of_a_stopped_service_needs_a_start() {
        agent.stopped("host-1");
        agent.checks.put("host-1", configChange("api"));

        assertThat(problems(preview(TWO))).hasSize(1).allMatch(it -> it.startsWith("4: ") && it.contains("add '- start: api-1'"));
    }

    @Test
    public void a_crash_loop_is_not_a_stopped_service() throws Exception {
        agent.crashing.add("host-1");

        RolloutPreviewResponse preview = preview(TWO);
        assertThat(preview.steps().get(0).getNote()).contains("restarts in a loop");

        agent.checks.put("host-1", configChange("api"));
        preview = preview(TWO);
        assertThat(effects(preview)).containsExactly(StepEffect.UPDATE, StepEffect.SKIP);
        agent.before = it -> {
            if (it.startsWith("svc")) {
                agent.crashing.clear();
            }
        };
        assertThat(finish(startRun(preview)).getStatus()).isEqualTo(RunStatus.DONE);
    }

    @Test
    public void a_pause_waits_for_its_own_click_and_stop_works_there() throws Exception {
        agent.checks.put("host-1", configChange("api"));
        agent.checks.put("host-2", configChange("api"));
        String yaml = HEAD + "steps:\n  - update: api-1\n  - pause: look at the graphs\n  - wait: 30s\n  - pause: again\n  - update: api-2\n";
        String id   = startRun(preview(yaml));

        await(id, it -> it.getStatus() == RunStatus.PAUSED);
        assertThat(error(() -> service.continueRun(new RolloutContinueRequest(id, 3))).getHttpReasonCode()).isEqualTo(409);
        service.continueRun(new RolloutContinueRequest(id, 1));
        RunRecord second = await(id, it -> it.getSteps().get(3).getStatus() == StepStatus.PAUSED);
        assertThat(statuses(second)).containsExactly(StepStatus.DONE, StepStatus.DONE, StepStatus.DONE, StepStatus.PAUSED, StepStatus.PENDING);
        assertThat(error(() -> service.continueRun(new RolloutContinueRequest(id, 1))).getHttpReasonCode()).as("a late click").isEqualTo(409);

        service.stopRun(new RolloutRunIdRequest(id));
        RunRecord run = finish(id);

        assertThat(run.getStatus()).isEqualTo(RunStatus.STOPPED);
        assertThat(run.getMessage()).isEqualTo("1 updated; 1 not touched");
        assertThat(agent.changes).containsExactly("push host-1", "svc -h host-1");
        assertThat(error(() -> service.stopRun(new RolloutRunIdRequest(id))).getHttpReasonCode()).isEqualTo(409);
        assertThat(resume(id)).contains("- update: api-2").doesNotContain("pause").doesNotContain("api-1");
    }

    @Test
    public void a_host_that_has_changed_since_the_preview_is_not_touched() throws Exception {
        agent.checks.put("host-1", configChange("api"));
        RolloutPreviewResponse preview = preview(TWO);
        agent.checks.put("host-1", change("/opt/api/conf/other.yaml"));

        RunRecord run = finish(startRun(preview));

        assertThat(run.getStatus()).isEqualTo(RunStatus.FAILED);
        assertThat(run.getSteps().get(0).getStatusText()).contains("The host has changed since the preview");
        assertThat(agent.changes).isEmpty();
        assertThat(marks.all()).isEmpty();
    }

    @Test
    public void a_skipped_host_that_has_changed_stops_the_run_too() throws Exception {
        agent.checks.put("host-2", configChange("api"));
        RolloutPreviewResponse preview = preview(TWO);
        agent.checks.put("host-1", configChange("api"));

        assertThat(finish(startRun(preview)).getStatus()).isEqualTo(RunStatus.FAILED);
        assertThat(agent.changes).isEmpty();
    }

    @Test
    public void a_service_that_has_stopped_since_the_preview_is_not_touched() throws Exception {
        agent.checks.put("host-1", configChange("api"));
        RolloutPreviewResponse preview = preview(TWO);
        agent.stopped("host-1");

        RunRecord run = finish(startRun(preview));

        assertThat(run.getSteps().get(0).getStatusText()).contains("expected to be RUNNING, but it is STOPPED");
        assertThat(agent.changes).isEmpty();
    }

    @Test
    public void a_lost_answer_is_a_failure_with_the_mark_left() throws Exception {
        agent.checks.put("host-1", configChange("api"));
        agent.lostAnswer.add("host-1");

        RunRecord run = run(TWO);

        assertThat(run.getStatus()).isEqualTo(RunStatus.FAILED);
        assertThat(mark(1)).isPresent();
    }

    @Test
    public void a_preview_runs_once_and_only_from_the_same_commit() throws Exception {
        agent.checks.put("host-1", configChange("api"));
        RolloutPreviewResponse preview = preview(TWO);
        RolloutPreviewResponse late    = preview(TWO);
        finish(startRun(preview));

        assertThat(error(() -> startRun(preview)).getHttpReasonCode()).isEqualTo(409);
        assertThat(error(() -> service.run(new RolloutRunRequest(null))).getHttpReasonCode()).isEqualTo(409);

        repo.file("tasks/api/conf/app.yaml", "a: 2\n").commit("second");
        assertThat(error(() -> startRun(late)).getErrorMessage()).contains("The repository has moved");

        agent.checks.put("host-1", configChange("api"));
        RolloutPreviewResponse expired = preview(TWO);
        clock.sleep(PreviewCache.TTL_MS + 1);
        assertThat(error(() -> startRun(expired)).getErrorMessage()).contains("expired");
        assertThat(agent.changes).containsExactly("push host-1", "svc -h host-1");
    }

    @Test
    public void nothing_else_changes_its_services_or_the_repository_during_a_run() throws Exception {
        agent.checks.put("host-1", configChange("api"));
        RolloutPreviewResponse other = preview(TWO);
        String id = startRun(preview(HEAD + "steps:\n  - pause: wait\n  - update: api-1\n"));
        await(id, it -> it.getStatus() == RunStatus.PAUSED);

        assertThat(error(() -> startRun(other)).getErrorMessage()).contains("the rollout 'deploy' is running");
        assertThat(error(() -> gate.changeRepository("pull", () -> null)).getHttpReasonCode()).isEqualTo(409);
        AppTarget target = target(1);
        assertThat(error(() -> manual.push(target, () -> null)).getHttpReasonCode()).isEqualTo(409);
        assertThat(error(() -> manual.signal(address(1), ServiceActionType.DOWN, () -> agent.signal(address(1), ServiceActionType.DOWN))).getHttpReasonCode()).isEqualTo(409);
        manual.signal(address(3), ServiceActionType.HANGUP, () -> agent.signal(address(3), ServiceActionType.HANGUP));
        assertThat(service.list(VoidRequest.VOID_REQUEST).active().runId()).isEqualTo(id);

        service.stopRun(new RolloutRunIdRequest(id));
        finish(id);
        assertThat(agent.changes).containsExactly("svc -h host-3");
        startRun(other);
    }

    @Test
    public void reload_keeps_the_process() throws Exception {
        agent.checks.put("host-1", configChange("api"));
        agent.reloading.add("host-1");
        String yaml = HEAD + "steps:\n  - update: api-1\n    activate: RELOAD\n";
        assertThat(run(yaml).getStatus()).isEqualTo(RunStatus.DONE);

        // this one exits on HUP: the user was wrong about it
        agent.checks.put("host-1", configChange("api"));
        agent.reloading.clear();
        RunRecord run = run(yaml);
        assertThat(run.getStatus()).isEqualTo(RunStatus.FAILED);
        assertThat(mark(1).orElseThrow().pending()).isEqualTo(PendingType.RELOAD);
    }

    @Test
    public void reload_is_refused_for_what_a_running_container_does_not_see() {
        agent.checks.put("host-1", change("/service/api-svc/run"));

        assertThat(problems(preview(HEAD + "steps:\n  - update: api-1\n    activate: RELOAD\n"))).hasSize(1).allMatch(it -> it.contains("/service/api-svc/run"));
    }

    @Test
    public void reload_is_refused_for_a_file_that_is_also_mounted_by_itself() throws Exception {
        repo.file("tasks/api/dc-docker.yml", """
                name: api-svc
                directories: { sourceBaseDir: /opt/api, destinationBaseDir: /app }
                volumes:
                  - dirConfig: { source: ./conf, destination: ./conf }
                  - fileConfig: { source: /opt/api/conf/app.yaml, destination: /etc/app.yaml }
                """);
        repo.commit("a second mount");
        agent.checks.put("host-1", configChange("api"));

        assertThat(problems(preview(HEAD + "steps:\n  - update: api-1\n    activate: RELOAD\n"))).hasSize(1).allMatch(it -> it.contains("/opt/api/conf/app.yaml"));
    }

    @Test
    public void an_answer_without_the_time_proves_nothing() throws Exception {
        // the same process, but its answer looks different
        agent.reloading.add("host-1");
        agent.checks.put("host-1", configChange("api"));
        RolloutPreviewResponse preview = preview(HEAD + "steps:\n  - update: api-1\n");
        agent.before = it -> {
            if (it.startsWith("svc")) {
                agent.timeless.add("host-1");
            }
        };

        RunRecord run = finish(startRun(preview));

        assertThat(run.getStatus()).isEqualTo(RunStatus.FAILED);
        assertThat(mark(1).orElseThrow().pending()).isEqualTo(PendingType.RESTART);

        // nor is a service without a process a stopped one
        agent.stopped("host-2");
        agent.timeless.add("host-2");
        assertThat(problems(preview(HEAD + "steps:\n  - update: api-2\n  - start: api-2\n"))).anyMatch(it -> it.contains("Cannot work with the service"));
    }

    @Test
    public void a_status_that_is_late_does_not_clear_a_newer_stop() {
        marks.markPending(address(1), "api-1", PendingType.RESTART, null, clock.now());
        marks.markStopped(address(1), "api-1", true, "old", clock.now(), null);
        AtomicBoolean isNew = new AtomicBoolean();
        agent.onView = it -> {
            if (isNew.compareAndSet(false, true)) {
                marks.markStopped(address(1), "api-1", true, "new", clock.now(), null);
            }
        };

        status();

        assertThat(mark(1).orElseThrow().stopped()).isTrue();
        assertThat(mark(1).orElseThrow().runId()).isEqualTo("new");
        // and without anybody else it is cleared
        status();
        assertThat(mark(1).orElseThrow().stopped()).isFalse();
    }

    @Test
    public void ok_is_said_only_when_every_host_has_answered() throws Exception {
        repo.rollout("restart", HEAD + "steps:\n  - stop: api-1\n  - start: api-1\n");
        repo.commit("restart");
        assertThat(service.status(new RolloutNameRequest("restart"))).isEqualTo(new RolloutStatusResponse(RolloutStatusType.OK, null, 0, 0));

        // files that this rollout does not bring are not its drift
        agent.checks.put("host-1", configChange("api"));
        assertThat(service.status(new RolloutNameRequest("restart")).status()).isEqualTo(RolloutStatusType.OK);

        agent.unreachable.add("host-1");
        assertThat(service.status(new RolloutNameRequest("restart")).status()).isEqualTo(RolloutStatusType.ERROR);
    }

    @Test
    public void an_interrupted_one_off_run_is_listed_until_its_rest_is_done() throws Exception {
        agent.checks.put("host-1", configChange("api"));
        agent.checks.put("host-2", configChange("api"));
        String yaml = HEAD + "steps:\n  - update: api-1\n  - pause: look\n  - update: api-2\n";
        startRun(preview(yaml));
        RunRecord record = await(runs.list().get(0).runId(), it -> it.getStatus() == RunStatus.PAUSED);
        assertThat(service.list(VoidRequest.VOID_REQUEST).interrupted()).isEmpty();
        // the process dies here: only its file is left
        runsDir = new File(folder.getRoot(), "after-restart");
        gate    = new OperatorGate();
        new RunStore(runsDir, 200).save(record);
        start();

        assertThat(service.list(VoidRequest.VOID_REQUEST).unfinished()).isEmpty();
        assertThat(interrupted()).containsExactly(record.getRunId());

        agent.checks.put("host-3", configChange("api"));
        assertThat(run(HEAD + "steps:\n  - update: api-3\n").getStatus()).isEqualTo(RunStatus.DONE);
        assertThat(interrupted()).as("a run of other apps").containsExactly(record.getRunId());
        agent.checks.put("host-3", configChange("api"));
        assertThat(run(HEAD + "steps:\n  - start: api-2\n  - update: api-3\n").getStatus()).isEqualTo(RunStatus.DONE);
        assertThat(interrupted()).as("another step of the same app").containsExactly(record.getRunId());
        agent.crashing.add("host-2");
        agent.checks.remove("host-2");
        agent.checks.put("host-3", configChange("api"));
        assertThat(run(HEAD + "steps:\n  - update: api-2\n  - update: api-3\n").getStatus()).isEqualTo(RunStatus.DONE);
        assertThat(interrupted()).as("skipped, and restarts in a loop").containsExactly(record.getRunId());
        agent.crashing.clear();
        agent.checks.put("host-2", configChange("api"));

        // the app is on another host for a while
        agent.running("host-4");
        agent.checks.put("host-4", configChange("api"));
        repo.app("api-2", "api", "host-4").commit("moved");
        assertThat(run(HEAD + "steps:\n  - update: api-2\n").getStatus()).isEqualTo(RunStatus.DONE);
        assertThat(interrupted()).as("another host").containsExactly(record.getRunId());
        repo.app("api-2", "api", "host-2").commit("moved back");

        assertThat(run(resume(record.getRunId())).getStatus()).isEqualTo(RunStatus.DONE);
        assertThat(interrupted()).isEmpty();
    }

    @Test
    public void a_skipped_update_does_not_stand_for_an_interrupted_start() throws Exception {
        agent.stopped("host-2");
        startRun(preview(HEAD + "steps:\n  - update: api-1\n  - pause: look\n  - start: api-2\n"));
        RunRecord record = await(runs.list().get(0).runId(), it -> it.getStatus() == RunStatus.PAUSED);
        runsDir = new File(folder.getRoot(), "after-restart");
        gate    = new OperatorGate();
        new RunStore(runsDir, 200).save(record);
        start();
        agent.running("host-2");

        agent.checks.put("host-3", configChange("api"));
        assertThat(run(HEAD + "steps:\n  - update: api-2\n  - update: api-3\n").getStatus()).isEqualTo(RunStatus.DONE);
        assertThat(interrupted()).as("only its files were looked at").containsExactly(record.getRunId());

        agent.checks.put("host-2", configChange("api"));
        assertThat(run(HEAD + "steps:\n  - update: api-2\n").getStatus()).isEqualTo(RunStatus.DONE);
        assertThat(interrupted()).as("a new process is verified").isEmpty();
    }

    private List<String> interrupted() {
        return service.list(VoidRequest.VOID_REQUEST).interrupted().stream().map(RunSummary::runId).toList();
    }

    @Test
    public void a_service_that_is_still_stopping_is_not_running() throws Exception {
        agent.slowStop.add("host-1");
        agent.downFile.add("host-1");
        RunRecord run = run(HEAD + "steps:\n  - stop: api-1\n  - start: api-1\n");
        assertThat(run.getStatus()).isEqualTo(RunStatus.FAILED);
        repo.rollout("restart", HEAD + "steps:\n  - stop: api-1\n  - start: api-1\n");
        repo.commit("restart");

        assertThat(service.status(new RolloutNameRequest("restart")).status()).isEqualTo(RolloutStatusType.STOPPED_BY_ROLLOUT);
        assertThat(mark(1).orElseThrow().stopped()).isTrue();
        assertThat(problems(preview(HEAD + "steps:\n  - update: api-1\n"))).anyMatch(it -> it.contains("told to stop"));
        assertThat(resume(run.getRunId())).contains("- start: api-1");

        // started by hand: another process
        agent.running("host-1");
        assertThat(service.status(new RolloutNameRequest("restart")).status()).isEqualTo(RolloutStatusType.OK);
        assertThat(marks.all()).isEmpty();
    }

    @Test
    public void an_older_preview_does_not_touch_a_service_that_is_still_stopping() throws Exception {
        agent.slowStop.add("host-1");
        agent.downFile.add("host-1");
        agent.checks.put("host-1", configChange("api"));
        RolloutPreviewResponse preview = preview(HEAD + "steps:\n  - update: api-1\n");
        assertThat(run(HEAD + "steps:\n  - stop: api-1\n  - start: api-1\n").getStatus()).isEqualTo(RunStatus.FAILED);
        agent.changes.clear();

        RunRecord run = finish(startRun(preview));

        assertThat(run.getSteps().get(0).getStatusText()).contains("told to stop");
        assertThat(agent.changes).isEmpty();
    }

    @Test
    public void a_service_that_never_got_the_signal_to_stop_is_running() throws Exception {
        agent.slowStop.add("host-1");
        assertThat(run(HEAD + "steps:\n  - stop: api-1\n  - start: api-1\n").getStatus()).isEqualTo(RunStatus.FAILED);

        // no 'down' file: an agent would have said UP_WANT_DOWN
        assertThat(problems(preview(HEAD + "steps:\n  - update: api-1\n"))).isEmpty();
    }

    @Test
    public void the_rest_of_stop_start_is_verified_as_the_update_was() throws Exception {
        agent.checks.put("host-1", configChange("api"));
        agent.before = it -> {
            if (it.startsWith("svc -d")) {
                agent.unreachable.add("host-1");
            }
        };
        String id = startRun(preview("title: roll\nsteps:\n  - update: api-1\n    activate: STOP_START\n    verify: { stable: 10s, timeout: 20s }\n"));
        assertThat(finish(id).getStatus()).isEqualTo(RunStatus.FAILED);
        agent.before = it -> { };
        agent.unreachable.clear();
        agent.stopped("host-1");

        String yaml = resume(id);

        assertThat(yaml).endsWith("  - start: api-1\n    verify: { timeout: 20s, stable: 10s }\n");
        assertThat(run(yaml).getStatus()).isEqualTo(RunStatus.DONE);
        assertThat(agent.isRunning("host-1")).isTrue();
    }

    @Test
    public void a_start_expects_the_files_as_this_rollout_has_left_them() throws Exception {
        String yaml = HEAD + "steps:\n  - update: api-1\n  - stop: api-1\n  - start: api-1\n";
        agent.checks.put("host-1", configChange("api"));

        assertThat(run(yaml).getStatus()).isEqualTo(RunStatus.DONE);
        assertThat(agent.isRunning("host-1")).isTrue();

        // a check that is never clean must not keep the service down
        agent.onCheck = it -> agent.checks.put("host-1", configChange("api"));
        assertThat(run(yaml).getStatus()).isEqualTo(RunStatus.DONE);
        assertThat(run(HEAD + "steps:\n  - stop: api-1\n  - update: api-1\n  - start: api-1\n").getStatus()).isEqualTo(RunStatus.DONE);
        assertThat(agent.isRunning("host-1")).isTrue();
    }

    @Test
    public void a_start_sees_that_another_step_has_changed_its_files() throws Exception {
        agent.stopped("host-1");
        agent.checks.put("host-2", configChange("api"));
        agent.before = it -> {
            if (it.equals("push host-2")) {
                agent.checks.put("host-1", configChange("api"));
            }
        };

        RunRecord run = run(HEAD + "steps:\n  - update: api-1\n  - update: api-2\n  - start: api-1\n");

        assertThat(statuses(run)).containsExactly(StepStatus.SKIPPED, StepStatus.DONE, StepStatus.FAILED);
        assertThat(agent.isRunning("host-1")).isFalse();
    }

    @Test
    public void reload_is_refused_when_a_stopping_process_cannot_be_told() throws Exception {
        String yaml = "title: t\nsteps:\n  - update: api-1\n    activate: RELOAD\n    verify: { stable: 5s }\n";
        agent.reloading.add("host-1");
        agent.slowStop.add("host-1");
        agent.checks.put("host-1", configChange("api"));
        assertThat(problems(preview(yaml))).isEmpty();
        RolloutPreviewResponse preview = preview(yaml);

        // a 'down' file, and then a stop by hand that has not ended yet
        agent.downFile.add("host-1");
        manual.signal(address(1), ServiceActionType.DOWN, () -> agent.signal(address(1), ServiceActionType.DOWN));

        assertThat(problems(preview(yaml))).singleElement().asString().contains("'down' file", "use 'activate: HANGUP'");
        RunRecord run = finish(startRun(preview));
        assertThat(run.getStatus()).isEqualTo(RunStatus.FAILED);
        assertThat(agent.changes).doesNotContain("svc -h host-1");
        assertThat(agent.changes).as("nothing is written either").doesNotContain("push host-1");

        // the same during the push
        agent.downFile.clear();
        preview = preview(yaml);
        agent.before = it -> agent.downFile.add("host-1");
        assertThat(finish(startRun(preview)).getStatus()).isEqualTo(RunStatus.FAILED);
        assertThat(agent.changes).contains("push host-1").doesNotContain("svc -h host-1");
        assertThat(mark(1).orElseThrow().pending()).isEqualTo(PendingType.RELOAD);
    }

    @Test
    public void a_running_service_is_not_started_when_it_may_be_stopping() throws Exception {
        String yaml = HEAD + "steps:\n  - start: api-1\n  - start: api-2\n";
        agent.stopped("host-2");
        RolloutPreviewResponse preview = preview(yaml);
        assertThat(preview.problems()).isEmpty();
        agent.downFile.add("host-1");
        agent.slowStop.add("host-1");
        manual.signal(address(1), ServiceActionType.DOWN, () -> agent.signal(address(1), ServiceActionType.DOWN));

        assertThat(finish(startRun(preview)).getStatus()).isEqualTo(RunStatus.FAILED);
        assertThat(agent.isRunning("host-2")).isFalse();
        assertThat(problems(preview(yaml))).singleElement().asString().contains("'down' file");

        // a process that this rollout has started itself is no question
        agent.slowStop.clear();
        agent.checks.put("host-1", configChange("api"));
        assertThat(run(HEAD + "steps:\n  - update: api-1\n  - start: api-1\n").getStatus()).isEqualTo(RunStatus.DONE);
    }

    @Test
    public void a_start_is_not_skipped_for_another_process_than_the_verified_one() throws Exception {
        for (String first : List.of("update", "start", "reload")) {
            for (boolean hasDownFile : new boolean[]{false, true}) {
                if (first.equals("reload") && hasDownFile) {
                    // refused before anything is done
                    continue;
                }
                agent.downFile.clear();
                if (first.equals("start")) {
                    agent.stopped("host-1");
                } else {
                    agent.running("host-1");
                    agent.checks.put("host-1", configChange("api"));
                }
                if (hasDownFile) {
                    agent.downFile.add("host-1");
                }
                agent.reloading.clear();
                String step = first + ": api-1";
                if (first.equals("reload")) {
                    agent.reloading.add("host-1");
                    step = "update: api-1\n    activate: RELOAD";
                }
                String id = startRun(preview(HEAD + "steps:\n  - " + step + "\n  - pause: look\n  - start: api-1\n"));
                await(id, it -> it.getStatus() == RunStatus.PAUSED);
                // the verified process has crashed, supervise has started the next one; the host may give it the same pid
                agent.restartedWithSamePid("host-1");
                service.continueRun(new RolloutContinueRequest(id, 1));

                RunRecord record = finish(id);
                assertThat(record.getStatus()).as(first + ", down file " + hasDownFile).isEqualTo(RunStatus.FAILED);
                assertThat(record.getSteps().get(2).getStatusText()).contains("another one runs");
            }
        }
    }

    @Test
    public void files_are_not_written_when_a_reload_will_not_be_possible() throws Exception {
        String yaml = "title: t\nsteps:\n  - start: api-1\n    verify: { stable: 5s }\n  - update: api-1\n    activate: RELOAD\n    verify: { stable: 5s }\n";
        agent.stopped("host-1");
        agent.checks.put("host-1", configChange("api"));
        RolloutPreviewResponse preview = preview(yaml);
        assertThat(preview.problems()).isEmpty();
        agent.downFile.add("host-1");

        assertThat(problems(preview(yaml))).singleElement().asString().contains("'down' file");
        assertThat(finish(startRun(preview)).getStatus()).isEqualTo(RunStatus.FAILED);
        assertThat(agent.changes).containsExactly("svc -u host-1");
    }

    @Test
    public void stop_during_the_write_of_a_mark_prevents_a_signal_without_a_push() throws Exception {
        marks.markPending(address(1), "api-1", PendingType.RESTART, null, clock.now());
        List<ServiceMark> before = marks.all();
        AtomicBoolean once = new AtomicBoolean();
        onMark = () -> {
            if (once.compareAndSet(false, true)) {
                runs.active().ifPresent(it -> runs.stopRun(it.getRunId()));
            }
        };

        String id = startRun(preview(HEAD + "steps:\n  - update: api-1\n"));

        assertThat(finish(id).getStatus()).isEqualTo(RunStatus.STOPPED);
        assertThat(agent.changes).isEmpty();
        assertThat(marks.all()).as("neither its version nor its run is changed").isEqualTo(before);
        assertThat(new ServiceMarkStore(runsDir).all()).isEqualTo(before);
    }

    @Test
    public void a_watcher_of_an_older_signal_does_not_clear_the_mark_of_a_run() throws Exception {
        List<Runnable> watchers = new ArrayList<>();
        ManualChanges  changes  = new ManualChanges(gate, marks, agent, clock, watchers::add);
        marks.markPending(address(1), "api-1", PendingType.RESTART, null, clock.now());
        changes.signal(address(1), ServiceActionType.UP, () -> agent.signal(address(1), ServiceActionType.UP));
        agent.before = it -> {
            if (it.startsWith("svc -t")) {
                agent.crashing.add("host-1");
            }
        };
        RunRecord run = run("title: t\nsteps:\n  - update: api-1\n    activate: TERMINATE\n    verify: { stable: 5s, timeout: 10s }\n");
        assertThat(run.getStatus()).isEqualTo(RunStatus.FAILED);

        watchers.forEach(Runnable::run);

        assertThat(mark(1).orElseThrow().pending()).isEqualTo(PendingType.RESTART);
    }

    @Test
    public void files_that_cannot_be_verified_later_end_the_run_before_the_stop() throws Exception {
        agent.checks.put("host-1", configChange("api"));
        RolloutPreviewResponse preview = preview(HEAD + "steps:\n  - update: api-1\n  - stop: api-1\n  - start: api-1\n");
        agent.onCheck = it -> {
            if (agent.changes.contains("push host-1")) {
                agent.checks.put("host-1", "Something new\n");
            }
        };

        RunRecord run = finish(startRun(preview));

        assertThat(statuses(run)).containsExactly(StepStatus.FAILED, StepStatus.PENDING, StepStatus.PENDING);
        assertThat(agent.isRunning("host-1")).isTrue();
    }

    @Test
    public void the_rest_that_does_not_fit_is_refused_with_a_reason() throws Exception {
        StringBuilder yaml = new StringBuilder(HEAD + "steps:\n  - update: api-1\n    activate: STOP_START\n");
        for (int i = 0; i < 199; i++) {
            repo.app("many-" + i, "api", "host-" + (i + 10));
            // nothing to watch: hundreds of watchers would push the common clock past their deadline
            agent.runningForHours("host-" + (i + 10));
            yaml.append("  - update: many-").append(i).append('\n');
        }
        repo.commit("many");
        agent.checks.put("host-1", configChange("api"));
        agent.before = it -> {
            if (it.startsWith("svc -d")) {
                agent.unreachable.add("host-1");
            }
        };
        String id = startRun(preview(yaml.toString()));
        assertThat(finish(id).getStatus()).isEqualTo(RunStatus.FAILED);
        agent.before = it -> { };
        agent.unreachable.clear();
        agent.stopped("host-1");

        assertThat(error(() -> resume(id)).toString()).contains("201 steps", "the limits are 200");
        assertThat(service.viewRun(new RolloutRunIdRequest(id)).unfinished()).extracting(UnfinishedService::appName).containsExactly("api-1");
    }

    @Test
    public void a_start_does_not_bring_files_to_life_that_nobody_has_seen() throws Exception {
        agent.stopped("host-1");
        RolloutPreviewResponse preview = preview(HEAD + "steps:\n  - start: api-1\n");
        agent.checks.put("host-1", configChange("api"));

        assertThat(finish(startRun(preview)).getStatus()).isEqualTo(RunStatus.FAILED);
        assertThat(agent.changes).isEmpty();

        // the same with changes that the user has seen
        assertThat(run(HEAD + "steps:\n  - start: api-1\n").getStatus()).isEqualTo(RunStatus.DONE);
    }

    @Test
    public void the_list_tells_that_statuses_may_have_changed() {
        Set<String> versions = new HashSet<>();
        versions.add(service.list(VoidRequest.VOID_REQUEST).marksVersion());
        marks.markPending(address(1), "api-1", PendingType.RESTART, null, clock.now());
        versions.add(service.list(VoidRequest.VOID_REQUEST).marksVersion());
        marks.markStopped(address(1), "api-1", true, "run", clock.now(), null);
        versions.add(service.list(VoidRequest.VOID_REQUEST).marksVersion());

        assertThat(versions).hasSize(3);
        assertThat(versions).contains(service.list(VoidRequest.VOID_REQUEST).marksVersion());
    }

    @Test
    public void a_repeated_signal_prolongs_the_watch() {
        List<Runnable> watchers = new ArrayList<>();
        ManualChanges  changes  = new ManualChanges(gate, marks, agent, clock, watchers::add);
        agent.reloading.add("host-1");
        marks.markPending(address(1), "api-1", PendingType.RESTART, null, clock.now());
        Runnable hangup = () -> agent.signal(address(1), ServiceActionType.HANGUP);
        changes.signal(address(1), ServiceActionType.HANGUP, hangup);
        clock.sleep(100_000);
        changes.signal(address(1), ServiceActionType.HANGUP, hangup);
        long second = clock.now();

        watchers.get(0).run();

        assertThat(clock.now()).isGreaterThanOrEqualTo(second + 120_000);
    }

    @Test
    public void a_run_interrupted_by_a_restart_is_not_resumed_by_itself() throws Exception {
        agent.checks.put("host-2", configChange("api"));
        String id = startRun(preview(HEAD + "steps:\n  - stop: api-1\n  - pause: wait\n  - update: api-2\n  - start: api-1\n"));
        await(id, it -> it.getStatus() == RunStatus.PAUSED);

        RolloutRuns old = runs;
        start();

        RunRecord run = service.viewRun(new RolloutRunIdRequest(id)).run();
        assertThat(run.getStatus()).isEqualTo(RunStatus.INTERRUPTED);
        assertThat(statuses(run)).containsExactly(StepStatus.DONE, StepStatus.FAILED, StepStatus.PENDING, StepStatus.PENDING);
        assertThat(status().status()).isEqualTo(RolloutStatusType.STOPPED_BY_ROLLOUT);
        assertThat(resume(id)).contains("- update: api-2").contains("- start: api-1").doesNotContain("- stop");
        old.stopRun(id);
    }

    @Test
    public void a_mark_that_cannot_be_written_prevents_the_change() throws Exception {
        agent.checks.put("host-1", configChange("api"));
        RolloutPreviewResponse preview = preview(TWO);
        // a directory in place of the file: a write fails
        Files.createDirectories(new File(runsDir, "marks.json/x").toPath());

        RunRecord run = finish(startRun(preview));

        assertThat(run.getStatus()).isEqualTo(RunStatus.FAILED);
        assertThat(run.getSteps().get(0).getStatusText()).contains("cannot").contains("marks.json").doesNotContain(folder.getRoot().getPath());
        assertThat(agent.changes).isEmpty();

        SendTaskResult manualPush = manual.push(target(1), () -> {
            throw new AssertionError("sent without a mark");
        });
        assertThat(manualPush.getText()).startsWith("Not pushed: ");
    }

    @Test
    public void stop_pressed_during_the_check_prevents_the_push() throws Exception {
        for (String activate : List.of("HANGUP", "STOP_START")) {
            agent.runningForHours("host-1");
            agent.checks.put("host-1", configChange("api"));
            RolloutPreviewResponse preview = preview(HEAD + "steps:\n  - update: api-1\n    activate: " + activate + "\n");
            CountDownLatch checking = new CountDownLatch(1);
            CountDownLatch stopped  = new CountDownLatch(1);
            agent.onCheck = it -> {
                checking.countDown();
                try {
                    stopped.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            };
            String id = startRun(preview);
            assertThat(checking.await(10, TimeUnit.SECONDS)).isTrue();
            service.stopRun(new RolloutRunIdRequest(id));
            stopped.countDown();

            assertThat(finish(id).getStatus()).isEqualTo(RunStatus.STOPPED);
            assertThat(agent.changes).as(activate).isEmpty();
            assertThat(marks.all()).isEmpty();
            agent.onCheck = it -> { };
        }
    }

    @Test
    public void stop_pressed_while_the_mark_is_written_prevents_the_change() throws Exception {
        for (String activate : List.of("HANGUP", "STOP_START")) {
            for (boolean pendingBefore : List.of(false, true)) {
                agent.runningForHours("host-1");
                agent.checks.put("host-1", configChange("api"));
                if (pendingBefore) {
                    marks.markPending(address(1), "api-1", PendingType.RESTART, null, clock.now());
                }
                List<ServiceMark> before = marks.all();
                RolloutPreviewResponse preview = preview(HEAD + "steps:\n  - update: api-1\n    activate: " + activate + "\n");
                AtomicReference<String> runId = new AtomicReference<>();
                CountDownLatch started = new CountDownLatch(1);
                onMark = () -> {
                    try {
                        started.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    service.stopRun(new RolloutRunIdRequest(runId.get()));
                };
                runId.set(startRun(preview));
                started.countDown();

                assertThat(finish(runId.get()).getStatus()).isEqualTo(RunStatus.STOPPED);
                assertThat(agent.changes).as(activate).isEmpty();
                assertThat(marks.all()).as("the mark tells only of what was done").isEqualTo(before);
                assertThat(new ServiceMarkStore(runsDir).all()).isEqualTo(before);
                onMark = () -> { };
                marks.clear(address(1).key());
            }
        }
    }

    @Test
    public void files_are_not_written_after_a_late_answer_about_the_stop() throws Exception {
        agent.runningForHours("host-1");
        agent.checks.put("host-1", configChange("api"));
        RolloutPreviewResponse preview = preview(HEAD + "steps:\n  - update: api-1\n    activate: STOP_START\n");
        AtomicInteger views = new AtomicInteger(-1000);
        agent.before = it -> views.set(0);
        agent.onView = it -> {
            if (views.incrementAndGet() == 3) {
                clock.sleep(25_000);
            }
        };

        RunRecord run = finish(startRun(preview));

        assertThat(run.getStatus()).isEqualTo(RunStatus.FAILED);
        assertThat(agent.changes).containsExactly("svc -d host-1");
        assertThat(mark(1).orElseThrow().stopped()).isTrue();
    }

    @Test
    public void an_answer_after_the_timeout_proves_nothing() throws Exception {
        for (String activate : List.of("HANGUP", "RELOAD", "STOP_START")) {
            agent.runningForHours("host-1");
            agent.reloading.clear();
            if (activate.equals("RELOAD")) {
                agent.reloading.add("host-1");
            }
            agent.checks.put("host-1", configChange("api"));
            RolloutPreviewResponse preview = preview(HEAD + "steps:\n  - update: api-1\n    activate: " + activate + "\n");
            AtomicInteger views = new AtomicInteger(-1000);
            agent.before = it -> {
                if (it.startsWith("svc")) {
                    views.set(0);
                }
            };
            // the third answer after the signal takes longer than the timeout of 20s
            agent.onView = it -> {
                if (views.incrementAndGet() == 3) {
                    clock.sleep(25_000);
                }
            };

            RunRecord run = finish(startRun(preview));

            assertThat(run.getStatus()).as(activate).isEqualTo(RunStatus.FAILED);
            assertThat(mark(1)).as(activate).isPresent();
            agent.onView = it -> { };
            marks.clear(address(1).key());
        }
    }

    @Test
    public void a_start_is_not_lost_when_the_agent_does_not_answer_during_continue() throws Exception {
        agent.checks.put("host-2", configChange("api"));
        String commit = repo.commit("empty");
        String id = startRun(preview(HEAD + "requires: { commit: " + commit + " }\nsteps:\n  - stop: api-1\n  - pause: wait\n  - start: api-1\n  - update: api-2\n"));
        await(id, it -> it.getStatus() == RunStatus.PAUSED);
        service.stopRun(new RolloutRunIdRequest(id));
        finish(id);

        agent.unreachable.add("host-1");
        String yaml = resume(id);

        assertThat(yaml).contains("- start: api-1").contains("- update: api-2").doesNotContain("- update: api-1").contains(commit);
    }

    @Test
    public void a_start_of_a_service_that_was_down_before_the_run_is_not_lost_either() throws Exception {
        agent.stopped("host-1");
        agent.checks.put("host-1", configChange("api"));
        agent.checks.put("host-2", configChange("api"));
        String id = startRun(preview(HEAD + "steps:\n  - update: api-1\n  - pause: wait\n  - start: api-1\n  - update: api-2\n"));
        await(id, it -> it.getStatus() == RunStatus.PAUSED);
        service.stopRun(new RolloutRunIdRequest(id));
        finish(id);
        assertThat(mark(1).orElseThrow().stopped()).isFalse();

        agent.unreachable.add("host-1");
        String yaml = resume(id);
        agent.unreachable.clear();

        assertThat(yaml).contains("- start: api-1").contains("- update: api-2");
        assertThat(run(yaml).getStatus()).isEqualTo(RunStatus.DONE);
        assertThat(agent.isRunning("host-1")).isTrue();
        assertThat(marks.all()).isEmpty();
    }

    @Test
    public void signals_sent_again_do_not_add_watchers() {
        List<Runnable> watchers = new ArrayList<>();
        ManualChanges  changes  = new ManualChanges(gate, marks, agent, clock, watchers::add);
        agent.reloading.add("host-1");
        marks.markPending(address(1), "api-1", PendingType.RESTART, null, clock.now());
        Runnable hangup = () -> agent.signal(address(1), ServiceActionType.HANGUP);

        changes.signal(address(1), ServiceActionType.HANGUP, hangup);
        changes.signal(address(1), ServiceActionType.HANGUP, hangup);
        assertThat(watchers).hasSize(1);

        // a push since: the old watch is of no use
        marks.markPending(address(1), "api-1", PendingType.RESTART, null, clock.now());
        changes.signal(address(1), ServiceActionType.HANGUP, hangup);
        assertThat(watchers).hasSize(2);
        long before = clock.now();
        watchers.get(0).run();
        assertThat(clock.now()).as("ends at once").isEqualTo(before);

        agent.reloading.clear();
        changes.signal(address(1), ServiceActionType.HANGUP, hangup);
        assertThat(watchers).hasSize(2);
        watchers.get(1).run();
        assertThat(marks.all()).isEmpty();

        // nothing is left behind: the next mark is watched again
        marks.markPending(address(1), "api-1", PendingType.RESTART, null, clock.now());
        changes.signal(address(1), ServiceActionType.HANGUP, hangup);
        assertThat(watchers).hasSize(3);
    }

    @Test
    public void marks_that_cannot_be_read_are_not_an_empty_list() throws Exception {
        Files.createDirectories(runsDir.toPath());
        Files.writeString(new File(runsDir, "marks.json").toPath(), "{broken");
        start();

        assertThat(error(this::status).getErrorMessage()).contains("which services still need a restart").doesNotContain(folder.getRoot().getPath());
        assertThat(error(() -> preview(TWO)).getHttpReasonCode()).isEqualTo(500);
    }

    @Test
    public void files_pushed_by_hand_need_a_restart() throws Exception {
        SendTaskResult ok = SendTaskResult.builder().statusCode(200).text("").build();
        manual.push(target(1), () -> ok);
        assertThat(marks.all()).as("nothing was written").isEmpty();

        agent.checks.put("host-1", configChange("api"));
        manual.push(target(1), () -> {
            agent.checks.remove("host-1");
            return ok;
        });
        assertThat(status().status()).isEqualTo(RolloutStatusType.RESTART_PENDING);
        assertThat(effects(preview(TWO))).containsExactly(StepEffect.ACTIVATE, StepEffect.SKIP);

        // rereads its files, so nothing proves that it has them
        agent.reloading.add("host-1");
        manual.signal(address(1), ServiceActionType.HANGUP, () -> agent.signal(address(1), ServiceActionType.HANGUP));
        assertThat(mark(1)).isPresent();

        manual.signal(address(1), ServiceActionType.TERMINATE, () -> agent.signal(address(1), ServiceActionType.TERMINATE));
        assertThat(mark(1)).isEmpty();
    }

    @Test
    public void a_manual_push_that_fails_its_check_is_not_sent() throws Exception {
        agent.unreachable.add("host-1");

        SendTaskResult result = manual.push(target(1), () -> {
            throw new AssertionError("sent");
        });

        assertThat(result.getStatusCode()).isNotEqualTo(200);
        assertThat(result.getText()).contains("Not pushed").contains("connection refused");
    }

    @Test
    public void a_stopped_mark_goes_when_the_service_was_started_on_the_host() {
        marks.markStopped(address(1), "api-1", true, "x", clock.now(), null);
        agent.stopped("host-1");
        assertThat(status().status()).isEqualTo(RolloutStatusType.STOPPED_BY_ROLLOUT);

        agent.running("host-1");
        assertThat(status().status()).isEqualTo(RolloutStatusType.OK);
        assertThat(marks.all()).isEmpty();
    }

    @Test
    public void problems_come_with_lines_and_all_at_once() throws Exception {
        agent.unreachable.add("host-1");
        agent.checks.put("host-2", "Will reformat the disk\n");
        assertThat(problems(preview(TWO))).hasSize(2);
        assertThat(status().status()).isEqualTo(RolloutStatusType.ERROR);

        RolloutPreviewResponse commit = preview("title: t\nrequires: { commit: deadbeef }\nsteps:\n  - stop: api-1\n");
        assertThat(commit.needsPull()).isTrue();
        assertThat(commit.ready()).isFalse();

        repo.rollout("deploy", "title: x\n").file("rollouts/bad name.yaml", "");
        assertThat(status().status()).isEqualTo(RolloutStatusType.INVALID);
        RolloutListResponse list = service.list(VoidRequest.VOID_REQUEST);
        assertThat(list.rollouts()).extracting(RolloutListResponse.Item::name).containsExactly("deploy");
        assertThat(list.ignoredFiles()).containsExactly("bad name.yaml");
        assertThat(service.preview(new RolloutPreviewRequest("deploy", null)).uncommitted()).containsExactly("rollouts/bad name.yaml", "rollouts/deploy.yaml");
        assertThat(error(() -> service.preview(new RolloutPreviewRequest("../x", null))).getHttpReasonCode()).isEqualTo(404);
        assertThat(error(() -> service.preview(new RolloutPreviewRequest(null, null))).getHttpReasonCode()).isEqualTo(400);
        assertThat(error(() -> service.viewRun(new RolloutRunIdRequest("../marks"))).getHttpReasonCode()).isEqualTo(404);
    }

    @Test
    public void old_runs_are_removed_unless_a_mark_points_to_them() throws Exception {
        agent.checks.put("host-1", configChange("api"));
        agent.lostAnswer.add("host-1");
        String marked = run(TWO).getRunId();
        agent.lostAnswer.clear();
        agent.checks.put("host-2", configChange("api"));
        String second = run(HEAD + "steps:\n  - update: api-2\n").getRunId();
        agent.checks.put("host-3", configChange("api"));
        String third = run(HEAD + "steps:\n  - update: api-3\n").getRunId();
        RunStore store = new RunStore(runsDir, 1);

        store.prune(Set.of(marked));

        assertThat(store.find(marked)).isPresent();
        assertThat(store.find(second)).isEmpty();
        assertThat(store.find(third)).isPresent();
    }
}
