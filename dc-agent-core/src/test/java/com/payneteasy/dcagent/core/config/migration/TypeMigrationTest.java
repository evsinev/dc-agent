package com.payneteasy.dcagent.core.config.migration;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.payneteasy.dcagent.core.config.model.TaskType;
import com.payneteasy.dcagent.core.config.validation.CommandConfigFile;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

public class TypeMigrationTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private final TypeMigration migration = new TypeMigration();
    private       Path          dir;

    @Before
    public void setUp() throws Exception {
        dir = tmp.newFolder("config").toPath().toRealPath();
    }

    private static JsonObject json(String aText) {
        return JsonParser.parseString(aText).getAsJsonObject();
    }

    private static List<TaskType> candidates(String aName, String aFields) {
        return TypeMigration.candidates(aName, json("{" + aFields + "\"apiKeys\":{}}"));
    }

    @Test
    public void the_fields_decide() {
        assertThat(candidates("x", "\"dir\":\"/opt/x\",")).containsExactly(TaskType.ZIP_ARCHIVE);
        assertThat(candidates("x", "\"dir\":\"/opt/x\",\"extension\":\"zip\",")).containsExactly(TaskType.SAVE_ARTIFACT);
        assertThat(candidates("x", "\"dir\":\"/opt/x\",\"replaceDirChars\":\"_\",")).containsExactly(TaskType.SAVE_ARTIFACT);
        assertThat(candidates("x", "\"dir\":\"/opt/x\",\"delete\":true,")).containsExactly(TaskType.ZIP_DIRS);
        assertThat(candidates("x", "\"dir\":\"/opt/x\",\"versionFile\":\"/opt/x/current\",")).containsExactly(TaskType.ZIP_ARCHIVE_VERSION);
        assertThat(candidates("x", "\"jarFilename\":\"/opt/x/x.jar\",")).containsExactly(TaskType.JAR);
        assertThat(candidates("x", "\"warFilename\":\"/opt/x/x.war\",")).containsExactly(TaskType.WAR);
    }

    @Test
    public void the_two_fixed_names_have_no_fields_to_go_by() {
        assertThat(candidates("dc-docker", "")).containsExactly(TaskType.DOCKER);
        assertThat(candidates("fetch-url", "")).containsExactly(TaskType.FETCH_URL);
    }

    @Test
    public void a_fixed_name_with_the_fields_of_another_type_is_a_choice() {
        assertThat(candidates("fetch-url", "\"dir\":\"/opt/x\",\"extension\":\"zip\",")).containsExactly(TaskType.FETCH_URL, TaskType.SAVE_ARTIFACT);
        assertThat(candidates("dc-docker", "\"dir\":\"/opt/x\",")).containsExactly(TaskType.DOCKER, TaskType.ZIP_ARCHIVE);
    }

    @Test
    public void a_config_changed_since_the_plan_is_refused() throws Exception {
        Path yaml = Files.writeString(dir.resolve("x.yml"), "dir: /opt/x\n");
        TypeMigration.Untyped config = migration.plan(dir).get(0);
        JsonObject typed = TypeMigration.withType(config.original(), TaskType.ZIP_ARCHIVE);
        assertThat(TypeMigration.refusal(config, typed)).isNull();

        Files.writeString(yaml, "dir: /opt/y\n");
        assertThat(TypeMigration.refusal(config, typed)).contains("changed meanwhile");

        Files.delete(yaml);
        assertThat(TypeMigration.refusal(config, typed)).contains("does not exist");
    }

    @Test
    public void a_config_that_would_grow_over_the_limit_is_refused() throws Exception {
        String head = "{\"dir\":\"/opt/x\",\"apiKeys\":{\"made-up\":\"";
        Files.writeString(dir.resolve("x.json"), head + "o".repeat((int) CommandConfigFile.MAX_BYTES - head.length() - 3) + "\"}}");
        TypeMigration.Untyped config = migration.plan(dir).get(0);
        assertThat(config.problem()).isNull();

        assertThat(TypeMigration.refusal(config, TypeMigration.withType(config.original(), TaskType.ZIP_ARCHIVE))).contains("larger than");
    }

    @Test
    public void unknown_fields_leave_a_choice() {
        assertThat(candidates("x", "\"dir\":\"/opt/x\",\"other\":1,")).hasSizeGreaterThan(1).doesNotContain(TaskType.DOCKER, TaskType.FETCH_URL);
        assertThat(candidates("x", "")).hasSizeGreaterThan(1);
    }

    @Test
    public void the_log_confirms_the_type_or_makes_it_a_choice() {
        List<TaskType> archive = List.of(TaskType.ZIP_ARCHIVE);
        List<TaskType> either  = List.of(TaskType.FETCH_URL, TaskType.SAVE_ARTIFACT);

        assertThat(TypeMigration.withCalls(archive, java.util.Set.of())).isEqualTo(archive);
        assertThat(TypeMigration.withCalls(archive, java.util.Set.of(TaskType.ZIP_ARCHIVE))).isEqualTo(archive);
        assertThat(TypeMigration.withCalls(archive, java.util.Set.of(TaskType.ZIP_DIRS))).containsExactly(TaskType.ZIP_DIRS, TaskType.ZIP_ARCHIVE);
        assertThat(TypeMigration.withCalls(either, java.util.Set.of(TaskType.FETCH_URL))).isEqualTo(either);
        assertThat(TypeMigration.withCalls(either, java.util.Set.of(TaskType.SAVE_ARTIFACT))).containsExactly(TaskType.SAVE_ARTIFACT, TaskType.FETCH_URL);
    }

    @Test
    public void a_type_with_the_fields_of_another_is_assumed() {
        assertThat(TypeMigration.isAssumed(json("{\"dir\":\"/opt/x\"}"), TaskType.ZIP_ARCHIVE)).isTrue();
        assertThat(TypeMigration.isAssumed(json("{\"jarFilename\":\"/opt/x/x.jar\"}"), TaskType.JAR)).isTrue();
        assertThat(TypeMigration.isAssumed(json("{\"dir\":\"/opt/x\",\"extension\":\"zip\"}"), TaskType.SAVE_ARTIFACT)).isFalse();
        assertThat(TypeMigration.isAssumed(json("{\"dir\":\"/opt/x\",\"other\":1}"), TaskType.ZIP_ARCHIVE)).isFalse();
    }

    @Test
    public void fields_of_two_types_are_a_choice() {
        assertThat(candidates("x", "\"warFilename\":\"/opt/x/x.war\",\"jarFilename\":\"/opt/x/x.jar\",")).containsExactly(TaskType.JAR, TaskType.WAR);
        assertThat(candidates("x", "\"dir\":\"/opt/x\",\"extension\":\"zip\",\"replaceDirChars\":\"_\",")).containsExactly(TaskType.SAVE_ARTIFACT);
    }

    @Test
    public void the_description_has_no_secret_and_no_control_character() {
        String yaml = TypeMigration.describe(json("{\"dir\":\"/opt/\\u001b[2Jx\",\"delete\":true,\"token\":\"s3cret\",\"serviceName\":{\"a\":\"nested\"},"
                + "\"apiKeys\":{\"made-up\":\"owner\"}}"));

        assertThat(yaml.lines()).containsExactly("dir: \"/opt/?[2Jx\"", "delete: true", "# an unknown field, its name not shown", "serviceName: # not shown",
                "apiKeys: # not shown");
    }

    @Test
    public void a_null_type_counts_as_none_and_is_replaced() throws Exception {
        Files.writeString(dir.resolve("x.json"), "{\"dir\":\"/opt/x\",\"type\":null}");

        TypeMigration.Untyped config = migration.plan(dir).get(0);

        assertThat(config.only()).isEqualTo(TaskType.ZIP_ARCHIVE);
        assertThat(TypeMigration.withType(config.original(), TaskType.ZIP_ARCHIVE).toString()).isEqualTo("{\"type\":\"ZIP_ARCHIVE\",\"dir\":\"/opt/x\"}");
    }

    @Test
    public void plan_lists_only_configs_without_a_type() throws Exception {
        Files.writeString(dir.resolve("a.json"), "{\"dir\":\"/opt/a\"}");
        Files.writeString(dir.resolve("typed.json"), "{\"type\":\"JAR\"}");
        Files.writeString(dir.resolve("broken.json"), "{");
        Files.writeString(dir.resolve("two.json"), "{\"dir\":\"/opt/two\"}");
        Files.writeString(dir.resolve("two.yml"), "dir: /opt/two\n");
        Files.writeString(dir.resolve("notes.txt"), "not a config");

        List<TypeMigration.Untyped> plan = migration.plan(dir);

        assertThat(plan).extracting(TypeMigration.Untyped::name).containsExactly("a", "broken", "two", "two");
        assertThat(plan.get(0).problem()).isNull();
        assertThat(plan.subList(1, 4)).allSatisfy(config -> {
            assertThat(config.problem()).isNotBlank();
            assertThat(config.only()).isNull();
        });
    }

    @Test
    public void each_file_keeps_its_format() throws Exception {
        Files.writeString(dir.resolve("dc-docker.yml"), "# keys\napiKeys:\n  made-up: owner\n");
        Files.writeString(dir.resolve("x.json"), "{\"dir\":\"/opt/x\"}");

        for (TypeMigration.Untyped config : migration.plan(dir)) {
            migration.write(config, TypeMigration.withType(config.original(), config.only()));
        }

        assertThat(dir.resolve("dc-docker.json")).doesNotExist();
        assertThat(Files.readString(dir.resolve("dc-docker.yml"))).isEqualTo("type: DOCKER\n# keys\napiKeys:\n  made-up: owner\n");
        assertThat(json(Files.readString(dir.resolve("x.json")))).isEqualTo(json("{\"type\":\"ZIP_ARCHIVE\",\"dir\":\"/opt/x\"}"));
        assertThat(migration.plan(dir)).isEmpty();
    }

    @Test
    public void the_start_types_what_leaves_one_type_and_no_log_disagrees_with() throws Exception {
        java.nio.file.Path configs = java.nio.file.Files.createTempDirectory("start-types");
        for (String name : java.util.List.of("site", "zipped", "logged")) {
            java.nio.file.Files.writeString(configs.resolve(name + ".json"), "{\"apiKeys\":{},\"dir\":\"/opt/site\"}");
        }

        java.nio.file.Files.writeString(configs.resolve("modern.json"), "{\"keys\":[],\"dir\":\"/opt/site\"}");

        java.util.Map<java.nio.file.Path, TypeMigration.Typed> typed = new TypeMigration().planStart(configs, java.util.Map.of(
                "zipped", java.util.Set.of(TaskType.ZIP_DIRS), "logged", java.util.Set.of(TaskType.ZIP_ARCHIVE)));

        assertThat(typed.values()).extracting(TypeMigration.Typed::report).containsExactly(
                "logged.json: type ZIP_ARCHIVE added (called so in the log)",
                "site.json: type ZIP_ARCHIVE added (assumed from its fields; if it is called by another URL, correct it)");
    }
}
