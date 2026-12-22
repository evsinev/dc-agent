package com.payneteasy.dcagent.operator.service.git.impl;

import com.payneteasy.dcagent.operator.service.rollout.RepoFixture;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.ObjectId;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

public class RepoInspectorTest {

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void a_commit_counts_only_by_its_id() throws Exception {
        RepoFixture   repo      = new RepoFixture(folder.getRoot()).file("apps/a.yaml", "1");
        String        first     = repo.commit("first");
        String        second    = repo.file("apps/a.yaml", "2").commit("second");
        RepoInspector inspector = new RepoInspector(repo.dir());

        assertThat(inspector.isInHead(second)).isTrue();
        assertThat(inspector.isInHead(first.substring(0, 7))).isTrue();
        assertThat(inspector.isInHead("deadbeef")).isFalse();

        try (Git git = Git.open(repo.dir())) {
            git.tag().setName("deadbeef").setAnnotated(false).call();
            assertThat(git.getRepository().resolve("deadbeef")).isEqualTo(ObjectId.fromString(second));
            assertThat(inspector.isInHead("deadbeef")).isFalse();

            // a commit that is in the repository, but not in the history of HEAD
            git.checkout().setCreateBranch(true).setName("other").setStartPoint(first).call();
        }
        assertThat(inspector.isInHead(second)).isFalse();
        assertThat(inspector.isInHead(first)).isTrue();
    }

    @Test
    public void uncommitted_files_of_the_given_directories() throws Exception {
        RepoFixture repo = new RepoFixture(folder.getRoot()).file("apps/a.yaml", "1").file("other/b", "1");
        repo.commit("first");
        RepoInspector inspector = new RepoInspector(repo.dir());
        assertThat(inspector.uncommitted(List.of("apps", "tasks"))).isEmpty();

        repo.file("apps/a.yaml", "2").file("tasks/new", "1").file("other/b", "2");

        assertThat(inspector.uncommitted(List.of("apps", "tasks"))).containsExactly("apps/a.yaml", "tasks/new");
    }
}
