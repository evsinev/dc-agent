package com.payneteasy.dcagent.operator.service.checktext;

import com.payneteasy.dcagent.core.config.model.docker.security.TIdRef;
import com.payneteasy.dcagent.core.config.model.docker.security.TVolumeOwner;
import com.payneteasy.dcagent.core.modules.docker.ActionLoggerImpl;
import com.payneteasy.dcagent.core.modules.docker.filesystem.FileSystemCheckImpl;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

public class CheckTextParserTest {

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    private final CheckTextParser     parser     = new CheckTextParser();
    private final ActionLoggerImpl    logger     = new ActionLoggerImpl();
    private final FileSystemCheckImpl fileSystem = new FileSystemCheckImpl(logger);

    private File file(String aName, String aText) throws IOException {
        File file = new File(folder.getRoot(), aName);
        Files.writeString(file.toPath(), aText);
        return file;
    }

    private CheckReport report() {
        // the servlet answers with println(text)
        return parser.parse(logger.buildText() + "\n");
    }

    /** The texts come from the agent's own code: a changed message fails here, not in production. */
    @Test
    public void every_operation_the_agent_prints_is_known() throws Exception {
        File missing = new File(folder.getRoot(), "missing");
        File run     = file("run", "old\n");
        Files.setPosixFilePermissions(run.toPath(), PosixFilePermissions.fromString("rw-r--r--"));

        fileSystem.createDirectories(null, missing);
        fileSystem.writeExecutable(null, run, "new\n");
        fileSystem.copyFile(null, file("from.yaml", "a: 2\n"), file("to.yaml", "a: 1\n"));
        fileSystem.writeFile(null, missing, "text".getBytes(UTF_8));
        fileSystem.copyTemplateFile(null, file("t.tpl", "x"), missing, List.of());
        fileSystem.applyOwner(missing, TVolumeOwner.builder().user(TIdRef.builder().id(1000).build()).build(), "0770");
        fileSystem.applyOwner(folder.newFolder("dir"), null, "0711");
        fileSystem.writeFileWithMode(missing, "x".getBytes(UTF_8), "0644");
        File sameContent = file("same", "x");
        Files.setPosixFilePermissions(sameContent.toPath(), PosixFilePermissions.fromString("rw-------"));
        fileSystem.writeFileWithMode(sameContent, "x".getBytes(UTF_8), "0644");
        fileSystem.deleteFileIfExists(run);

        CheckReport report = report();

        assertThat(report.unknown()).isEmpty();
        assertThat(report.info()).isEmpty();
        assertThat(report.operations()).extracting(CheckOperation::type).containsExactly(
                  CheckOperationType.CREATE_DIRECTORY
                , CheckOperationType.WRITE_FILE
                , CheckOperationType.MAKE_EXECUTABLE
                , CheckOperationType.COPY_FILE
                , CheckOperationType.WRITE_FILE
                , CheckOperationType.WRITE_TEMPLATE
                , CheckOperationType.CHANGE_ATTRIBUTES
                , CheckOperationType.CHANGE_ATTRIBUTES
                , CheckOperationType.WRITE_FILE
                , CheckOperationType.CHANGE_ATTRIBUTES
                , CheckOperationType.DELETE
        );
        assertThat(report.operations().get(1).path()).isEqualTo(run.getAbsolutePath());
        assertThat(report.operations().get(1).diff()).containsExactly("@@ -1,1 +1,1 @@", "-old", "+new");
        assertThat(report.operations().get(3).path()).isEqualTo(new File(folder.getRoot(), "to.yaml").getAbsolutePath());
        assertThat(report.operations().get(3).diff()).containsExactly("@@ -1,1 +1,1 @@", "-a: 1", "+a: 2");
        assertThat(report.operations().get(6).attributes()).isEqualTo("uid 1000, mode 0770");
        assertThat(report.operations().get(8).attributes()).isEqualTo("mode 0644");
    }

    @Test
    public void nothing_to_do_is_clean() {
        assertThat(report().isClean()).isTrue();
        assertThat(parser.parse(null).isClean()).isTrue();
    }

    @Test
    public void lines_printed_on_every_check_are_not_changes() {
        CheckReport report = parser.parse("""
                👤  passwdEntry via podman (podman version 4.9.4)
                ⚠️  securityContext: runAsUser together with privileged: true — the container still gets all capabilities and devices
                ⚠️  volumes[2].directoryOrCreate: owner/mode on a readonly volume — the container cannot write there anyway

                """);

        assertThat(report.isClean()).isTrue();
        assertThat(report.info()).hasSize(3);
        assertThat(report.normalized()).isEmpty();
    }

    @Test
    public void docker_version_with_a_notice_in_front_is_one_line() {
        CheckReport report = parser.parse("""
                👤  passwdEntry via podman (Emulate Docker CLI using podman. Create /etc/containers/nodocker to quiet msg.
                podman version 4.9.4)
                """);

        assertThat(report.isClean()).isTrue();
        assertThat(report.info()).hasSize(1);
    }

    @Test
    public void an_unknown_line_is_neither_a_change_nor_clean() {
        CheckReport report = parser.parse("🧨  Will reformat /dev/sda ...\n");

        assertThat(report.hasChanges()).isFalse();
        assertThat(report.isClean()).isFalse();
        assertThat(report.unknown()).containsExactly("🧨  Will reformat /dev/sda ...");
    }

    @Test
    public void a_diff_line_that_looks_like_an_operation_stays_in_the_diff() {
        CheckReport report = parser.parse("""
                🗃️  Will copy file /tmp/docker-api-1797909176000-0a1b2c3d/a.txt to /opt/a.txt ...
                  --- a.txt
                  +++ modified.txt
                  @@ -1,1 +1,1 @@
                  -Will delete /opt/b
                  +  Will delete /opt/c
                """);

        assertThat(report.operations()).hasSize(1);
        assertThat(report.operations().get(0).path()).isEqualTo("/opt/a.txt");
        assertThat(report.operations().get(0).diff()).containsExactly("@@ -1,1 +1,1 @@", "-Will delete /opt/b", "+  Will delete /opt/c");
    }

    @Test
    public void only_temporary_names_are_normalized() {
        String text = """
                🗃️  Will copy file /tmp/docker-api-%s/a.txt to /opt/a.txt ...
                  --- a.txt
                  +++ modified.txt
                  @@ -1,1 +1,1 @@
                  +/tmp/docker-api-1797909176000-0a1b2c3d/ %s
                🗄️  Will write file /service/api/run ...
                  --- temp-%s.tmp
                  +++ modified.txt
                  @@ -0,0 +1,1 @@
                  +docker run api
                """;

        String first  = parser.parse(text.formatted("1797909176000-0a1b2c3d", "same" , "111")).normalized();
        String second = parser.parse(text.formatted("1797909199999-ffffffff", "same" , "222")).normalized();
        String other  = parser.parse(text.formatted("1797909199999-ffffffff", "other", "222")).normalized();

        assertThat(second).isEqualTo(first);
        assertThat(other).isNotEqualTo(first);
        assertThat(first).contains("+/tmp/docker-api-1797909176000-0a1b2c3d/ same");
    }

    @Test
    public void a_line_after_an_unfinished_version_is_not_hidden() {
        CheckReport report = parser.parse("""
                👤  passwdEntry via podman (version unavailable
                Will replace service definition (restart required)
                """);

        assertThat(report.isClean()).isFalse();
        assertThat(report.unknown()).hasSize(2);

        report = parser.parse("""
                👤  passwdEntry via podman (Emulate Docker CLI using podman. Create /etc/containers/nodocker to quiet msg.
                Will replace service definition (restart required)
                podman version 4.9.4)
                """);
        assertThat(report.unknown()).hasSize(3);
    }

    @Test
    public void an_indented_line_is_a_diff_line_only_where_a_diff_can_be() {
        assertThat(parser.parse("""
                📁  Will create directory /opt/a ...
                  Will format the disk
                """).unknown()).containsExactly("  Will format the disk");

        assertThat(parser.parse("""
                🗄️  Will write file /opt/a ...
                  Will format the disk
                """).unknown()).containsExactly("  Will format the disk");

        assertThat(parser.parse("""
                🗄️  Will write file /opt/a ...
                  --- temp-1.tmp
                  +++ modified.txt
                  @@ -1,1 +1,1 @@
                  -a
                  +b
                  Will format the disk
                """).unknown()).containsExactly("  Will format the disk");
    }

    /** A binary file: the agent says why it cannot show a diff. */
    @Test
    public void a_missing_diff_is_shown_with_its_reason() throws Exception {
        File from = new File(folder.getRoot(), "from.bin");
        File to   = new File(folder.getRoot(), "to.bin");
        Files.write(from.toPath(), new byte[]{(byte) 0xff, 1});
        Files.write(to.toPath(), new byte[]{(byte) 0xff, 2});
        fileSystem.copyFile(null, from, to);

        CheckReport report = report();

        assertThat(report.unknown()).isEmpty();
        assertThat(report.operations().get(0).diff()).hasSize(1).allMatch(it -> it.startsWith("⚠ Error while diff"));
    }
}
