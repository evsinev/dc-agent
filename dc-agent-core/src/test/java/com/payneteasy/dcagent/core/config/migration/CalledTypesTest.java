package com.payneteasy.dcagent.core.config.migration;

import com.payneteasy.dcagent.core.config.model.TaskType;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

public class CalledTypesTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static String warn(String aThread, String aMessage) {
        return "2026.12.01 10:00:00.000 [" + aThread + "] WARN  c.p.d.j.CommandAuth  - " + aMessage;
    }

    private static String called(String aThread, String aName, String aType) {
        return warn(aThread, "Command " + aName + " has no type in its config, expected " + aType + "; add \"type\": \"" + aType + "\"");
    }

    private static String rejected(String aThread, String aName, String aType, String aReason) {
        return warn(aThread, "Rejected request for command " + aName + " (" + aType + "): " + aReason);
    }

    private Map<String, Set<TaskType>> read(String... aLines) throws Exception {
        Files.write(tmp.getRoot().toPath().resolve("current"), List.of(aLines));
        return CalledTypes.read(tmp.getRoot().toPath());
    }

    /** The lines of a real 1.7.0: one good call, two with a wrong key. */
    @Test
    public void the_log_of_1_7_0() throws Exception {
        assertThat(read(
                "2026.12.22 03:21:40.527 [qtp2128029086-37] WARN  nt.jetty.CommandAuth - Command site has no type in its config, expected ZIP_ARCHIVE; add \"type\": \"ZIP_ARCHIVE\"",
                "2026.12.22 03:21:40.544 [qtp2128029086-34] WARN  nt.jetty.CommandAuth - Command site has no type in its config, expected ZIP_DIRS; add \"type\": \"ZIP_DIRS\"",
                "2026.12.22 03:21:40.544 [qtp2128029086-34] WARN  nt.jetty.CommandAuth - Rejected request for command site (ZIP_DIRS): api key not found",
                "2026.12.22 03:21:40.558 [qtp2128029086-35] WARN  nt.jetty.CommandAuth - Command site has no type in its config, expected SAVE_ARTIFACT; add \"type\": \"SAVE_ARTIFACT\"",
                "2026.12.22 03:21:40.558 [qtp2128029086-35] WARN  nt.jetty.CommandAuth - Rejected request for command site (SAVE_ARTIFACT): api key not found"))
                .isEqualTo(Map.of("site", Set.of(TaskType.ZIP_ARCHIVE)));
    }

    @Test
    public void accepted_calls_count() throws Exception {
        assertThat(read("not a log line", called("a", "x", "ZIP_ARCHIVE"), called("a", "x", "ZIP_ARCHIVE"), called("a", "y", "JAR"), called("b", "y", "NODE"),
                called("b", "z", "NO_SUCH_TYPE")))
                .isEqualTo(Map.of("x", Set.of(TaskType.ZIP_ARCHIVE), "y", Set.of(TaskType.JAR, TaskType.NODE)));
    }

    @Test
    public void a_call_with_a_wrong_key_does_not_count() throws Exception {
        assertThat(read(called("a", "x", "ZIP_DIRS"), called("b", "x", "ZIP_ARCHIVE"), rejected("a", "x", "ZIP_DIRS", "the key is not in apiKeys")))
                .isEqualTo(Map.of("x", Set.of(TaskType.ZIP_ARCHIVE)));
    }

    @Test
    public void a_later_call_rejected_before_its_config_was_read_changes_nothing() throws Exception {
        assertThat(read(called("a", "x", "ZIP_ARCHIVE"), rejected("a", "x", "ZIP_ARCHIVE", "no api-key/Authorization Basic key in the request")))
                .isEqualTo(Map.of("x", Set.of(TaskType.ZIP_ARCHIVE)));
    }

    @Test
    public void finished_files_are_read_before_the_current_one_and_links_are_not() throws Exception {
        Path dir = tmp.getRoot().toPath();
        Files.writeString(dir.resolve("@4000000000000001.s"), called("a", "old", "NODE") + "\n" + called("a", "x", "ZIP_DIRS") + "\n");
        Files.writeString(dir.resolve("state"), called("a", "s", "JAR"));
        Path elsewhere = Files.writeString(dir.resolve("elsewhere"), called("a", "e", "JAR"));
        Files.createSymbolicLink(dir.resolve("@4000000000000002.s"), elsewhere);

        assertThat(read(rejected("a", "x", "ZIP_DIRS", "wrong key"), called("a", "y", "JAR")))
                .isEqualTo(Map.of("old", Set.of(TaskType.NODE), "y", Set.of(TaskType.JAR)));
    }
}
