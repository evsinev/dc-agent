package com.payneteasy.dcagent;

import com.google.gson.JsonParser;
import com.payneteasy.dcagent.core.config.validation.CommandConfigValidator;
import com.payneteasy.dcagent.core.config.validation.CommandPathPolicy;
import com.payneteasy.dcagent.core.util.gson.Gsons;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

public class AddTypesCommandTest {

    private static final String KEY   = "not-a-real-key";
    private static final String KEYS  = "\"apiKeys\":{\"" + KEY + "\":\"the-owner\"}";

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private Path   dir;
    private Path   logs;
    private int    exit;

    @Before
    public void setUp() throws Exception {
        dir  = tmp.newFolder("config").toPath().toRealPath();
        logs = tmp.newFolder("log").toPath();
    }

    private void config(String aFile, String aText) throws Exception {
        Files.writeString(dir.resolve(aFile), aText);
    }

    private String type(String aFile) throws Exception {
        return JsonParser.parseString(Files.readString(dir.resolve(aFile))).getAsJsonObject().get("type").getAsString();
    }

    private CommandConfigValidator validator() {
        return new CommandConfigValidator(Gsons.PRETTY_GSON, Duration.ofMinutes(10),
                new CommandPathPolicy(List.of(Path.of("/opt"), Path.of("/srv")), List.of(dir), List.of(Path.of("/service"))));
    }

    private String run(String aInput, String... aArgs) throws Exception {
        String[] args = new String[aArgs.length + 3];
        args[0] = AddTypesCommand.NAME;
        args[1] = "--logs";
        args[2] = logs.toString();
        System.arraycopy(aArgs, 0, args, 3, aArgs.length);
        ByteArrayOutputStream  out       = new ByteArrayOutputStream();
        exit = new AddTypesCommand(validator(), new BufferedReader(new StringReader(aInput)), new PrintStream(out, true, UTF_8))
                .run(dir, AddTypesCommand.Options.parse(args));
        String text = out.toString(UTF_8);
        assertThat(text).doesNotContain(KEY).doesNotContain("the-owner");
        return text;
    }

    @Test
    public void clear_types_are_written_and_everything_else_is_kept() throws Exception {
        config("site.json", "{\"dir\":\"/opt/site\"," + KEYS + "}");
        config("cards.json", "{\"dir\":\"/opt/cards\",\"extension\":\"zip\"," + KEYS + "}");
        config("dc-docker.yml", "apiKeys:\n  " + KEY + ": the-owner\n");
        config("typed.json", "{\"type\":\"ZIP_DIRS\",\"dir\":\"/opt/t\"," + KEYS + "}");
        String typed = Files.readString(dir.resolve("typed.json"));

        assertThat(run("")).contains("WOULD WRITE site.json: type ZIP_ARCHIVE", "Nothing written");
        assertThat(exit).isZero();
        assertThat(dir.resolve("dc-docker.yml")).exists();

        run("", "--write");
        assertThat(exit).isZero();
        assertThat(type("site.json")).isEqualTo("ZIP_ARCHIVE");
        assertThat(type("cards.json")).isEqualTo("SAVE_ARTIFACT");
        assertThat(Files.readString(dir.resolve("dc-docker.yml"))).startsWith("type: DOCKER\napiKeys:\n");
        assertThat(dir.resolve("dc-docker.json")).doesNotExist();
        assertThat(Files.readString(dir.resolve("site.json"))).contains(KEY, "the-owner", "/opt/site");
        assertThat(dir.resolve("typed.json")).hasContent(typed);

        assertThat(run("", "--write")).contains("Nothing to do");
    }

    @Test
    public void an_unclear_type_is_asked_for_and_the_config_is_shown_without_its_secrets() throws Exception {
        config("app.json", "{\"dir\":\"/opt/app\",\"token\":\"s3cret\"," + KEYS + "}");

        assertThat(run("")).contains("SKIP app.json: can be [ZIP_ARCHIVE, ZIP_DIRS");
        assertThat(exit).isEqualTo(1);

        String asked = run("7\n2\n", "--write");
        assertThat(asked).contains("dir: \"/opt/app\"", "# an unknown field, its name not shown", "1) ZIP_ARCHIVE", "2) ZIP_DIRS").doesNotContain("s3cret").doesNotContain("token");
        assertThat(exit).isZero();
        assertThat(type("app.json")).isEqualTo("ZIP_DIRS");
    }

    @Test
    public void without_an_answer_nothing_is_written() throws Exception {
        String app = "{\"dir\":\"/opt/app\",\"unknown\":1," + KEYS + "}";
        config("app.json", app);

        for (String input : new String[]{"", "\n"}) {
            assertThat(run(input, "--write")).contains("SKIP app.json");
            assertThat(exit).isEqualTo(1);
            assertThat(dir.resolve("app.json")).hasContent(app);
        }
    }

    @Test
    public void the_type_can_be_given_and_wins_over_the_assumed_one() throws Exception {
        config("app.json", "{\"jarFilename\":\"/opt/app/app.jar\",\"serviceName\":\"app\"," + KEYS + "}");
        config("dirs.json", "{\"dir\":\"/opt/dirs\"," + KEYS + "}");

        assertThat(run("")).contains("app.json: type JAR (assumed; if it is not called by /jar/", "dirs.json: type ZIP_ARCHIVE (assumed; if it is not called by /zip-archive/");
        run("", "--write", "--type", "app=NODE", "--type", "dirs=ZIP_DIRS");
        assertThat(exit).isZero();
        assertThat(type("app.json")).isEqualTo("NODE");
        assertThat(type("dirs.json")).isEqualTo("ZIP_DIRS");

        assertThat(run("", "--type", "typo=JAR")).contains("typo: no config");
        assertThat(exit).isEqualTo(1);
    }

    @Test
    public void a_config_the_agent_would_still_refuse_is_left_alone() throws Exception {
        config("out.json", "{\"dir\":\"/home/x\"," + KEYS + "}");
        config("twice.json", "{\"dir\":\"/opt/x\"," + KEYS + "}");
        config("twice.yml", "dir: /opt/x\n");
        config("broken.json", "{\"dir\":");

        assertThat(run("", "--write")).contains("SKIP out.json", "SKIP twice.json", "SKIP twice.yml", "SKIP broken.json");
        assertThat(exit).isEqualTo(1);
        assertThat(Files.readString(dir.resolve("out.json"))).doesNotContain("type");
        assertThat(dir.resolve("twice.yml")).exists();
    }

    @Test
    public void the_log_confirms_a_type_or_asks_about_it() throws Exception {
        config("site.json", "{\"dir\":\"/opt/site\"," + KEYS + "}");
        config("dirs.json", "{\"dir\":\"/opt/dirs\"," + KEYS + "}");
        Files.writeString(logs.resolve("current"), noType("site", "ZIP_ARCHIVE") + noType("dirs", "ZIP_DIRS"));

        assertThat(run("")).contains("WOULD WRITE site.json: type ZIP_ARCHIVE (called so in the log)",
                "SKIP dirs.json: can be [ZIP_DIRS, ZIP_ARCHIVE] (in the log: [ZIP_DIRS])");
        assertThat(run("", "--write")).contains("SKIP dirs.json");
        assertThat(Files.readString(dir.resolve("dirs.json"))).doesNotContain("type");

        run("1\n", "--write");
        assertThat(type("dirs.json")).isEqualTo("ZIP_DIRS");
    }

    private static String noType(String aName, String aType) {
        return "2026.12.01 10:00:00.000 [qtp1-20] WARN  nt.jetty.CommandAuth - Command " + aName
                + " has no type in its config, expected " + aType + "; add \"type\": \"" + aType + "\"\n";
    }

    @Test
    public void without_a_log_the_fields_decide() throws Exception {
        config("site.json", "{\"dir\":\"/opt/site\"," + KEYS + "}");
        Files.delete(logs);

        assertThat(run("")).contains("not read (NoSuchFileException)", "WOULD WRITE site.json: type ZIP_ARCHIVE (assumed");
        assertThat(exit).isZero();
    }

    @Test
    public void a_config_edited_while_the_question_was_open_is_not_overwritten() throws Exception {
        String edited = "dir: /opt/app\nunknown: 2\napiKeys:\n  " + KEY + ": the-owner\n";
        config("app.yml", "dir: /opt/app\nunknown: 1\napiKeys:\n  " + KEY + ": the-owner\n");
        BufferedReader answerAfterEdit = new BufferedReader(new StringReader("")) {
            @Override
            public String readLine() throws java.io.IOException {
                Files.writeString(dir.resolve("app.yml"), edited);
                return "1";
            }
        };
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        exit = new AddTypesCommand(validator(), answerAfterEdit, new PrintStream(out, true, UTF_8))
                .run(dir, AddTypesCommand.Options.parse(new String[]{"add-types", "--write"}));

        assertThat(out.toString(UTF_8)).contains("SKIP app.yml: changed meanwhile");
        assertThat(exit).isEqualTo(1);
        assertThat(dir.resolve("app.yml")).hasContent(edited);
        assertThat(dir.resolve("app.json")).doesNotExist();
    }

    @Test
    public void a_mistyped_name_writes_nothing() throws Exception {
        config("app.json", "{\"jarFilename\":\"/opt/app/app.jar\",\"serviceName\":\"app\"," + KEYS + "}");

        assertThat(run("", "--write", "--type", "ap=NODE")).contains("ap: no config").doesNotContain("WROTE");
        assertThat(exit).isEqualTo(1);
        assertThat(Files.readString(dir.resolve("app.json"))).doesNotContain("type");
    }

    @Test
    public void the_question_shows_the_real_urls() throws Exception {
        config("dc-docker.json", "{\"dir\":\"/opt/x\"," + KEYS + "}");
        config("fetch-url.json", "{\"dir\":\"/opt/x\"," + KEYS + "}");

        assertThat(run("", "--write")).contains("DOCKER  /dc-agent/docker/push/dc-docker", "FETCH_URL  /dc-agent/fetch-url/https://",
                "ZIP_ARCHIVE  /dc-agent/zip-archive/dc-docker");
    }

    @Test
    public void wrong_arguments_are_a_usage_error() {
        for (String[] args : new String[][]{{"add-types", "--wrte"}, {"add-types", "--type"}, {"add-types", "--logs"}, {"add-types", "--type", "a=NOPE"},
                {"add-types", "--type", "a"}, {"add-types", "--type", "a=DOCKER_PUSH"}}) {
            assertThat(AddTypesCommand.Options.parse(args)).as(String.join(" ", args)).isNull();
        }
    }
}
