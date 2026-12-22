package com.payneteasy.dcagent;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

public class StartTypesTest {

    private static final String ONLY_DIR = "{\"apiKeys\":{\"k\":\"ci\"},\"dir\":\"/opt/site\"}";

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private Path configs;
    private Path logs;
    private Path site;

    @Before
    public void prepare() throws IOException {
        configs = tmp.newFolder("config").toPath();
        logs    = tmp.newFolder("log").toPath();
        site    = Files.writeString(configs.resolve("site.json"), ONLY_DIR);
    }

    @Test
    public void the_type_is_planned_then_written() throws Exception {
        StartTypes types = StartTypes.plan(configs, logs);

        assertThat(types.reports()).singleElement().asString().startsWith("site.json: type ZIP_ARCHIVE added (assumed");
        assertThat(types.configs().get(site).get("type").getAsString()).isEqualTo("ZIP_ARCHIVE");
        assertThat(types.problems()).isEmpty();
        assertThat(Files.readString(site)).isEqualTo(ONLY_DIR);

        assertThat(types.write()).isEmpty();
        assertThat(Files.readString(site)).contains("ZIP_ARCHIVE");
        assertThat(StartTypes.plan(configs, logs).reports()).isEmpty();
    }

    @Test
    public void a_call_in_the_log_that_disagrees_leaves_the_type_to_a_person() throws Exception {
        Files.writeString(logs.resolve("current"), "2026.12.22 03:21:40.527 [qtp1-37] WARN  nt.jetty.CommandAuth - "
                + "Command site has no type in its config, expected SAVE_ARTIFACT; add \"type\": \"SAVE_ARTIFACT\"\n");

        assertThat(StartTypes.plan(configs, logs).reports()).isEmpty();
    }

    @Test
    public void without_a_log_the_fields_decide() {
        assertThat(StartTypes.plan(configs, logs.resolve("absent")).reports()).hasSize(1);
    }

    @Test
    public void a_directory_that_cannot_be_read_gives_no_types() {
        assertThat(StartTypes.plan(configs.resolve("absent"), logs).configs()).isEmpty();
    }

    @Test
    public void a_config_changed_after_the_plan_is_a_problem() throws Exception {
        StartTypes types = StartTypes.plan(configs, logs);
        Files.writeString(site, ONLY_DIR.replace("/opt/site", "/opt/other"));

        assertThat(types.problems()).singleElement().asString().startsWith("site.json: changed meanwhile");
    }

    @Test
    public void the_sandboxed_agent_cannot_write_them() {
        assertThat(StartTypes.plan(configs, logs).sandboxProblems())
                .containsExactly("site.json: no \"type\", and the sandboxed agent cannot write it; run add-types --write");
    }
}
