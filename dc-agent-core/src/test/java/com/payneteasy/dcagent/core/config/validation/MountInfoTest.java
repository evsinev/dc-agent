package com.payneteasy.dcagent.core.config.validation;

import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class MountInfoTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void every_read_starts_over_and_sees_the_file_as_it_is_now() throws Exception {
        Path      file      = tmp.newFile("mountinfo").toPath();
        MountInfo mountInfo = new MountInfo(file);
        Files.writeString(file, "22 1 253:0 / / rw - xfs /dev/root rw\n23 22 0:21 / /proc rw - proc proc rw\n");
        mountInfo.open();

        assertThat(mountInfo.lines()).containsExactly("22 1 253:0 / / rw - xfs /dev/root rw", "23 22 0:21 / /proc rw - proc proc rw");
        assertThat(mountInfo.lines()).hasSize(2);

        Files.writeString(file, "22 1 253:0 / / rw - xfs /dev/root rw\n"); // same file, truncated and rewritten
        assertThat(mountInfo.lines()).containsExactly("22 1 253:0 / / rw - xfs /dev/root rw");
    }

    @Test
    public void the_file_opened_first_is_read_and_its_name_is_never_opened_again() throws Exception {
        // what a sandbox rule sees on procfs: the name leads to another inode, which the rule does not cover
        Path      file      = tmp.newFile("mountinfo").toPath();
        MountInfo mountInfo = new MountInfo(file);
        Files.writeString(file, "22 1 253:0 / / rw - xfs /dev/root rw\n");
        mountInfo.open();

        Files.delete(file);
        Files.writeString(file, "99 1 0:99 / / rw - tmpfs other rw\n");

        assertThat(mountInfo.lines()).containsExactly("22 1 253:0 / / rw - xfs /dev/root rw");
    }

    @Test
    public void no_file_means_no_mounts() throws Exception {
        MountInfo mountInfo = new MountInfo(tmp.getRoot().toPath().resolve("absent"));
        mountInfo.open();

        assertThat(mountInfo.lines()).isEmpty();
    }

    @Test
    public void a_file_it_cannot_decode_is_an_error_not_an_empty_table() throws Exception {
        Path file = tmp.newFile("mountinfo").toPath();
        Files.write(file, new byte[]{'2', '2', ' ', (byte) 0xff, '\n'});

        assertThatThrownBy(() -> new MountInfo(file).lines()).isInstanceOf(IOException.class);
    }

    @Test
    public void a_line_without_a_final_newline_counts() throws Exception {
        Path file = tmp.newFile("mountinfo").toPath();
        Files.write(file, "22 1 253:0 / / rw - xfs /dev/root rw".getBytes(StandardCharsets.UTF_8));

        assertThat(new MountInfo(file).lines()).containsExactly("22 1 253:0 / / rw - xfs /dev/root rw");
    }

    @Test
    public void on_linux_the_mounts_of_this_process_have_a_root() throws Exception {
        Assume.assumeTrue(Files.exists(Path.of("/proc/self/mountinfo")));

        assertThat(MountInfo.self().lines()).anyMatch(line -> line.split(" ")[4].equals("/"));
        assertThat(Mounts.read().names(Path.of("/"))).contains(Path.of("/"));
    }
}
