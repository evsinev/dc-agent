package com.payneteasy.dcagent.operator.service.rollout.cli;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.payneteasy.dcagent.operator.IOperatorStartupConfig;
import com.payneteasy.dcagent.operator.service.rollout.RepoFixture;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.util.Base64;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

public class CheckRolloutCommandTest {

    private static final String GOOD = """
            title: deploy
            defaults: { activate: HANGUP, verify: { stable: 5s } }
            steps:
              - update: api-1
              - wait: 10s
              - update: api-2
            """;

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    private RepoFixture repo;
    private File        config;

    @Before
    public void setUp() throws Exception {
        repo   = new RepoFixture(folder.newFolder("repo")).task("api").app("api-1", "api", "host-1").app("api-2", "api", "host-2");
        config = new File(folder.getRoot(), "operator-config.yaml");
    }

    private int run(String aStdin, String... aArguments) {
        IOperatorStartupConfig startup = (IOperatorStartupConfig) Proxy.newProxyInstance(getClass().getClassLoader()
                , new Class[]{IOperatorStartupConfig.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getRepoDir"      -> repo.dir();
                    case "getConfigFile"   -> config;
                    case "appsDir"         -> "apps";
                    case "tasksDir"        -> "tasks";
                    case "rolloutsDir"     -> "rollouts";
                    case "getJettyContext" -> "/dc-operator";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        out.reset();
        err.reset();
        return new CheckRolloutCommand(startup, new ByteArrayInputStream(aStdin.getBytes(UTF_8)), new PrintStream(out, true, UTF_8), new PrintStream(err, true, UTF_8))
                .run(List.of(aArguments));
    }

    private JsonObject json() {
        return JsonParser.parseString(out.toString(UTF_8)).getAsJsonObject();
    }

    private List<String> problems(int aRollout) {
        return json().getAsJsonArray("rollouts").get(aRollout).getAsJsonObject().getAsJsonArray("problems").asList().stream()
                .map(it -> it.getAsJsonObject().get("line").getAsInt() + ": " + it.getAsJsonObject().get("message").getAsString())
                .toList();
    }

    @Test
    public void a_valid_repository_without_the_operator_config() throws Exception {
        repo.rollout("deploy", GOOD);

        assertThat(run("", "--json")).isZero();

        JsonObject result = json();
        assertThat(result.get("valid").getAsBoolean()).isTrue();
        assertThat(result.get("hostsChecked").getAsBoolean()).isFalse();
        JsonObject rollout = result.getAsJsonArray("rollouts").get(0).getAsJsonObject();
        assertThat(rollout.get("file").getAsString()).isEqualTo("deploy");
        JsonObject step = rollout.getAsJsonArray("steps").get(0).getAsJsonObject();
        assertThat(step.get("service").getAsString()).isEqualTo("api-svc");
        assertThat(step.get("host").getAsString()).isEqualTo("host-1");
        assertThat(step.get("timeout").getAsString()).isEqualTo("2m");
        String link = rollout.get("oneOffPath").getAsString();
        assertThat(link).startsWith("/dc-operator/rollouts/one-off#y=");
        assertThat(new String(Base64.getUrlDecoder().decode(link.substring(link.indexOf('=') + 1)), UTF_8)).isEqualTo(GOOD);
    }

    @Test
    public void problems_of_all_files_with_exit_code_1() throws Exception {
        repo.rollout("a-syntax", "title: t\nstep: []\n")
            .rollout("b-names", "title: t\ntasks:\n  apy: { activate: HANGUP }\nsteps:\n  - update: api-l\n  - update: api-2\n")
            .rollout("c-ok", GOOD)
            .file("rollouts/d.yml", GOOD);

        assertThat(run("", "--json")).isEqualTo(1);

        assertThat(problems(0)).hasSize(2);
        assertThat(problems(1)).containsExactly(
                  "5: No app 'api-l' in apps/; similar: api-1, api-2"
                , "6: No 'activate' for 'api-2'; set it in defaults, tasks.api or the step: HANGUP (svc -h, new process), TERMINATE (svc -t),"
                        + " STOP_START (stopped while files change), RELOAD (svc -h, same process)"
                , "6: No 'verify.stable' for 'api-2'; set it in defaults.verify, tasks.api.verify or the step, e.g. 'verify: { stable: 5s }'");
        assertThat(problems(2)).isEmpty();
        assertThat(problems(3)).hasSize(1).allMatch(it -> it.contains("the name must be <name>.yaml"));
    }

    @Test
    public void an_unused_task_the_same_service_and_a_broken_task() throws Exception {
        repo.app("copy", "api", "host-1").app("broken", "broken", "host-1").app("jar", "api", "host-1")
            .file("apps/jar.yaml", "appName: jar\ntaskName: api\ntaskHost: host-1\ntaskType: JAR\n")
            .file("tasks/broken/dc-docker.yml", "name: x\nvolumez: []\n");
        String head = "title: t\ndefaults: { activate: HANGUP, verify: { stable: 5s } }\n";

        assertThat(run(head + "tasks:\n  apy: { activate: HANGUP }\nsteps:\n  - update: api-1\n", "--json", "-")).isEqualTo(1);
        assertThat(problems(0)).containsExactly("4: No step uses the task 'apy' from 'tasks'; tasks of this rollout: api");

        assertThat(run(head + "tasks:\n  apy: { activate: HANGUP }\n  api2: { activate: TERMINATE }\nsteps:\n  - update: api-1\n", "--json", "-")).isEqualTo(1);
        assertThat(problems(0)).hasSize(2);

        assertThat(run(head + "steps:\n  - update: api-1\n  - update: copy\n", "--json", "-")).isEqualTo(1);
        assertThat(problems(0)).containsExactly("5: 'copy' and 'api-1' are the same service api-svc on host-1; keep one of them");

        assertThat(run(head + "steps:\n  - update: broken\n  - update: jar\n", "--json", "-")).isEqualTo(1);
        assertThat(problems(0)).hasSize(2);
        assertThat(problems(0).get(0)).contains("The task 'broken' of 'broken' cannot be sent").contains("volumez");
        assertThat(problems(0).get(1)).isEqualTo("5: 'jar' is JAR; a rollout updates only DOCKER apps");
    }

    @Test
    public void hosts_are_checked_where_the_operator_config_is_and_its_keys_stay_there() throws Exception {
        repo.rollout("deploy", GOOD);
        Files.writeString(config.toPath(), "agents:\n  - { name: host-1, url: http://one, token: SECRET-1, cpToken: SECRET-2 }\n");

        assertThat(run("", "--json", "deploy")).isEqualTo(1);

        assertThat(json().get("hostsChecked").getAsBoolean()).isTrue();
        assertThat(problems(0)).containsExactly("6: The host 'host-2' of 'api-2' is not in the operator config");
        assertThat(out.toString(UTF_8)).doesNotContain("SECRET");
    }

    @Test
    public void a_service_left_stopped_and_a_commit_that_is_not_there_are_warnings() throws Exception {
        String commit = repo.commit("first");
        String yaml   = "title: t\nrequires: { commit: %s }\nsteps:\n  - stop: api-1\n";

        assertThat(run(yaml.formatted(commit.substring(0, 10)), "--json", "-")).isZero();
        assertThat(out.toString(UTF_8)).contains("'api-1' is stopped and never started").doesNotContain("is not in HEAD");

        assertThat(run(yaml.formatted("deadbeef"), "--json", "-")).isZero();
        assertThat(out.toString(UTF_8)).contains("The commit deadbeef from 'requires' is not in HEAD");
    }

    @Test
    public void text_output() throws Exception {
        repo.rollout("bad", "title: t\n").rollout("good", GOOD);

        assertThat(run("")).isEqualTo(1);

        assertThat(out.toString(UTF_8)).contains("note: host names are not checked here").contains("INVALID  bad\n  error line 1: No 'steps'").contains("ok       good\n");
    }

    @Test
    public void wrong_arguments_have_their_own_exit_code() {
        assertThat(run("", "--jsn")).isEqualTo(2);
        assertThat(err.toString(UTF_8)).contains("Unknown option --jsn").contains("Usage:");
        assertThat(run("", "--repo")).isEqualTo(2);
        assertThat(run("", "nothing")).isEqualTo(2);
        assertThat(run("", "--repo", folder.getRoot().getPath())).isEqualTo(2);
        assertThat(err.toString(UTF_8)).contains("point --repo to the config repository");
        assertThat(run("", "--help")).isZero();
    }

    @Test
    public void files_with_wrong_names_are_problems_and_do_not_hide_the_others() throws Exception {
        repo.rollout("good", GOOD).rollout("billing prod", GOOD).rollout("_draft", GOOD);

        assertThat(run("", "--json")).isEqualTo(1);

        assertThat(json().getAsJsonArray("rollouts")).extracting(it -> it.getAsJsonObject().get("file").getAsString())
                .containsExactly("good", "_draft.yaml", "billing prod.yaml");
        assertThat(problems(0)).isEmpty();
        assertThat(problems(1)).hasSize(1);
    }

    @Test
    public void a_broken_operator_config_is_not_quoted() throws Exception {
        repo.rollout("deploy", GOOD);
        Files.writeString(config.toPath(), "agents:\n  - { name: host-1, token: SECRET-1\n  cpToken: SECRET-2 }}\n");

        assertThat(run("", "--json", "deploy")).isEqualTo(2);

        assertThat(out.toString(UTF_8) + err.toString(UTF_8)).contains("Cannot read the operator config").doesNotContain("SECRET");
    }

    @Test
    public void a_required_commit_without_a_git_repository_does_not_tell_local_paths() {
        assertThat(run("title: t\nrequires: { commit: deadbeef }\nsteps:\n  - stop: api-1\n", "--json", "-")).isZero();

        assertThat(out.toString(UTF_8)).contains("there is no git history here").doesNotContain(folder.getRoot().getPath());
    }

    @Test
    public void a_broken_step_does_not_hide_what_is_wrong_with_its_app() {
        int code = run("""
                title: test
                steps:
                  - update: api-11
                    activating: HANGUP
                  - update: api-2
                    activate: hup
                  - stop: api-22
                """, "--json", "-");

        assertThat(code).isEqualTo(1);
        assertThat(problems(0)).hasSize(4)
                .anyMatch(it -> it.startsWith("3: No app 'api-11'") && it.contains("api-1"))
                .anyMatch(it -> it.startsWith("4: Unknown key 'activating'"))
                .anyMatch(it -> it.startsWith("6: ") && it.contains("activate"))
                .anyMatch(it -> it.startsWith("7: No app 'api-22'"));
    }
}
