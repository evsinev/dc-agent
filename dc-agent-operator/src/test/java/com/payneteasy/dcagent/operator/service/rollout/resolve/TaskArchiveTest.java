package com.payneteasy.dcagent.operator.service.rollout.resolve;

import com.payneteasy.dcagent.core.modules.zipachive.TempFile;
import com.payneteasy.dcagent.operator.service.taskcreate.impl.TaskCreateServiceImpl;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class TaskArchiveTest {

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    private TaskArchive archive(String aYaml) throws Exception {
        File task = new File(folder.getRoot(), "api-dproc-1");
        assertThat(task.mkdir()).isTrue();
        Files.writeString(new File(task, "dc-docker.yml").toPath(), aYaml);
        try (TempFile zip = new TaskCreateServiceImpl(folder.getRoot()).createTaskZipFile("api-dproc-1")) {
            return TaskArchive.read(Files.readAllBytes(zip.getFile().toPath()));
        }
    }

    @Test
    public void the_service_is_the_name_after_the_templates() throws Exception {
        TaskArchive archive = archive("""
                name: "api-{{ N }}"
                boundVariablesMap: { N: "7" }
                directories: { sourceBaseDir: /opt/api, destinationBaseDir: /app }
                volumes:
                  - dirConfig: { source: ./conf, destination: ./conf }
                  - fileConfig: { source: /opt/api/one.yaml, destination: /app/one.yaml }
                """);

        assertThat(archive.serviceName()).isEqualTo("api-7");
        assertThat(archive.configDirs()).containsExactly("/opt/api/conf");
        assertThat(archive.isMountedAlone("/opt/api/one.yaml")).isTrue();
        assertThat(archive.isMountedAlone("/opt/api//./one.yaml")).isTrue();
        assertThat(archive.isMountedAlone("/opt/api/conf/one.yaml")).isFalse();
    }

    @Test
    public void a_name_that_leaves_the_services_directory_is_refused() {
        assertThatThrownBy(() -> archive("name: ../../etc\n")).hasMessageContaining("name must match");
    }

    @Test
    public void a_file_the_agent_would_refuse_is_refused_here() {
        assertThatThrownBy(() -> archive("name: api\nvolumez: []\n")).hasMessageContaining("dc-docker.yml").hasMessageContaining("volumez");
    }
}
