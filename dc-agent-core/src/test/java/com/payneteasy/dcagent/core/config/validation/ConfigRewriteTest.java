package com.payneteasy.dcagent.core.config.validation;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import static org.assertj.core.api.Assertions.assertThat;

public class ConfigRewriteTest {

    private static final String KEY    = "not-a-real-key";
    private static final String KEY_2  = "another-made-up";
    private static final String HASH   = ApiKeyHash.hash(KEY);
    private static final String HASH_2 = ApiKeyHash.hash(KEY_2);

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private interface Change {
        void apply(JsonObject aConfig);
    }

    /** The file after the change; it always reads as the changed object. */
    private String rewrite(String aText, Change aChange) throws Exception {
        Path       file   = Files.writeString(tmp.getRoot().toPath().resolve("x.yml"), aText);
        JsonObject target = CommandConfigFile.read(file);
        aChange.apply(target);

        ConfigRewrite.write(file, target);

        assertThat(CommandConfigFile.read(file)).isEqualTo(ConfigRewrite.asYamlReads(target));
        return Files.readString(file);
    }

    private static JsonObject json(String aText) {
        return JsonParser.parseString(aText).getAsJsonObject();
    }

    private static Change type(String aType) {
        return config -> config.addProperty("type", aType);
    }

    @Test
    public void a_type_is_one_more_line_on_top() throws Exception {
        String text = "# who may deploy — ключи\napiKeys:\n  k: ci   # GitLab\n\n# the end\n";

        assertThat(rewrite(text, type("DOCKER"))).isEqualTo("type: DOCKER\n" + text);
        assertThat(rewrite("---\n" + text, type("DOCKER"))).isEqualTo("---\n# who may deploy — ключи\ntype: DOCKER\napiKeys:\n  k: ci   # GitLab\n\n# the end\n");
    }

    @Test
    public void hashed_keys_are_replaced_in_place() throws Exception {
        String text = "type: ZIP_ARCHIVE\napiKeys:\n  # GitLab 😀\n  " + KEY + ": ci # main\n  '" + KEY_2 + "': \"Иван\"\ndir: /opt/x # where\n";

        assertThat(rewrite(text, config -> config.add("apiKeys", json("{\"" + HASH + "\":\"ci\",\"" + HASH_2 + "\":\"Иван\"}"))))
                .isEqualTo(text.replace(KEY, "\"" + HASH + "\"").replace("'" + KEY_2 + "'", "\"" + HASH_2 + "\""));
    }

    @Test
    public void a_hashed_key_does_not_stay_in_a_comment() throws Exception {
        String text = "# was: " + KEY + "\napiKeys:\n  " + KEY + ": ci\n";

        assertThat(rewrite(text, config -> config.add("apiKeys", json("{\"" + HASH + "\":\"ci\"}")))).doesNotContain(KEY).contains(HASH);
    }

    @Test
    public void an_escaped_key_does_not_stay_in_a_comment() throws Exception {
        String escaped = "\"not\\x2da-real-key\"";
        String text    = "# was " + escaped + "\napiKeys:\n  " + escaped + ": ci\n";

        assertThat(rewrite(text, config -> config.add("apiKeys", json("{\"" + HASH + "\":\"ci\"}")))).doesNotContain("a-real-key").contains(HASH);
    }

    @Test
    public void a_broken_yaml_is_refused_without_quoting_it() throws Exception {
        Path file = Files.writeString(tmp.getRoot().toPath().resolve("x.yml"), "apiKeys:\n  " + KEY + ": [\n");

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ConfigRewrite.write(file, json("{}")))
                .isInstanceOf(ConfigProblemException.class).hasNoCause().hasMessageNotContaining(KEY);
    }

    @Test
    public void api_keys_become_keys_in_their_place() throws Exception {
        String text = "# top\ntype: ZIP_ARCHIVE\napiKeys:\n  \"" + HASH + "\": ci\n\n# where\ndir: /opt/x\n";

        String written = rewrite(text, config -> {
            JsonArray keys = new JsonArray();
            keys.add(json("{\"name\":\"ci\",\"type\":\"SHA256\",\"hash\":\"" + HASH + "\"}"));
            config.remove("apiKeys");
            config.add("keys", keys);
        });

        assertThat(written).startsWith("# top\ntype: ZIP_ARCHIVE\nkeys:\n").endsWith("\n\n# where\ndir: /opt/x\n").contains(HASH);
    }

    @Test
    public void fields_are_changed_added_and_removed_and_the_rest_stays() throws Exception {
        String text = "# top\ndir: /opt/old # where\nmaxBytes: 1\n# keep\napiKeys:\n  \"" + HASH + "\": ci\n  \"" + HASH_2 + "\": qa";

        assertThat(rewrite(text, config -> {
            config.addProperty("dir", "/opt/new");
            config.remove("maxBytes");
            config.add("apiKeys", json("{\"" + HASH_2 + "\":\"qa\"}"));
            config.addProperty("maxEntries", 5);
            config.addProperty("delete", true);
        })).startsWith("# top\ndir: /opt/new # where\n# keep\napiKeys:\n").endsWith(": qa\nmaxEntries: 5\ndelete: true\n").doesNotContain(HASH);
    }

    @Test
    public void as_many_keys_but_others_replace_the_block_only() throws Exception {
        String text = "# top\napiKeys:\n  " + KEY + ": ci\ndir: /opt/x\n";

        assertThat(rewrite(text, config -> config.add("apiKeys", json("{\"" + HASH_2 + "\":\"qa\"}"))))
                .startsWith("# top\napiKeys:\n").contains(HASH_2).doesNotContain(KEY).endsWith("\ndir: /opt/x\n");
    }

    /** Layouts a text edit is not made for are written anew: valid, without the comments. */
    @Test
    public void any_other_yaml_is_still_written_right() throws Exception {
        for (String text : new String[]{
                "{dir: /opt/x, apiKeys: {k: ci}} # c\n",
                "  dir: /opt/x\n  apiKeys: {k: ci}\n",
                "dir: >-\n  /opt/x\napiKeys: {k: ci}\n...\n",
                "dir: /opt/x\r\napiKeys:\r\n  k: ci\r\n",
                "\"dir\": '/opt/x'\n? apiKeys\n: k: ci\n",
                "%YAML 1.2\n---\ndir: /opt/x\napiKeys:\n  k: ci"}) {
            assertThat(rewrite(text, type("ZIP_ARCHIVE"))).as(text).contains("ZIP_ARCHIVE");
            assertThat(rewrite(text, config -> config.add("apiKeys", json("{\"" + ApiKeyHash.hash("k") + "\":\"ci\"}")))).as(text).contains("sha256:");
            assertThat(rewrite(text, config -> {
                config.addProperty("dir", "a: b # c\n\"'");
                config.addProperty("extension", "null");
                config.remove("apiKeys");
            })).as(text).doesNotContain("apiKeys");
        }
    }

    @Test
    public void json_stays_json_and_the_mode_is_kept() throws Exception {
        Path file = Files.writeString(tmp.getRoot().toPath().resolve("x.json"), "{\"dir\":\"/opt/x\"}");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r-----"));

        ConfigRewrite.write(file, json("{\"type\":\"ZIP_ARCHIVE\",\"dir\":\"/opt/x\"}"));

        assertThat(Files.readString(file)).startsWith("{").contains("ZIP_ARCHIVE");
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file))).isEqualTo("rw-r-----");
    }
}
