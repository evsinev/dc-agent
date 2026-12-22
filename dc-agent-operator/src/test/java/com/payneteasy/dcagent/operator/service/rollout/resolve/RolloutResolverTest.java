package com.payneteasy.dcagent.operator.service.rollout.resolve;

import com.payneteasy.dcagent.operator.service.app.impl.AppServiceImpl;
import com.payneteasy.dcagent.operator.service.rollout.RepoFixture;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutParser;
import com.payneteasy.dcagent.operator.service.taskcreate.impl.TaskCreateServiceImpl;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;

import static org.assertj.core.api.Assertions.assertThat;

public class RolloutResolverTest {

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void tasks_that_are_too_large_together_are_refused_once() throws Exception {
        RepoFixture repo = new RepoFixture(folder.newFolder("repo"));
        StringBuilder yaml = new StringBuilder("title: x\ndefaults: { activate: HANGUP, verify: { stable: 5s } }\nsteps:\n");
        for (int i = 1; i <= 4; i++) {
            repo.task("task" + i).app("app" + i, "task" + i, "host");
            yaml.append("  - update: app").append(i).append('\n');
        }
        AppServiceImpl        apps  = new AppServiceImpl(new File(repo.dir(), "apps"));
        TaskCreateServiceImpl tasks = new TaskCreateServiceImpl(new File(repo.dir(), "tasks"));
        long                  size;
        try (var zip = tasks.createTaskZipFile("task1")) {
            size = zip.getFile().length();
        }

        assertThat(new RolloutResolver(apps, tasks, null, size * 5).resolve(new RolloutParser().parse(yaml.toString()).definition()).problems()).isEmpty();
        assertThat(new RolloutResolver(apps, tasks, null, size * 5 / 2).resolve(new RolloutParser().parse(yaml.toString()).definition()).problems())
                .singleElement().satisfies(it -> assertThat(it.message()).contains("'task3'").contains("split the rollout"));
    }
}
