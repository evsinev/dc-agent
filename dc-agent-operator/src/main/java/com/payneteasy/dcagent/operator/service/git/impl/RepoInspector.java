package com.payneteasy.dcagent.operator.service.git.impl;

import com.payneteasy.dcagent.operator.service.error.ReadableException;
import com.payneteasy.dcagent.operator.service.git.model.RepoHead;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.Status;
import org.eclipse.jgit.api.StatusCommand;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.AbbreviatedObjectId;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/** Read-only questions about the config repository's working copy. A linked worktree works too. */
public class RepoInspector {

    private final File repoDir;

    public RepoInspector(File aRepoDir) {
        repoDir = aRepoDir;
    }

    public RepoHead head() {
        try (Repository repository = open(); RevWalk walk = new RevWalk(repository)) {
            RevCommit commit = walk.parseCommit(resolveHead(repository));
            return new RepoHead(commit.getName(), commit.getShortMessage(), commit.getAuthorIdent().getName(), commit.getCommitTime() * 1000L);
        } catch (IOException e) {
            throw new ReadableException("The operator cannot read HEAD of its git repository; see its log", e);
        }
    }

    /**
     * Whether the commit is HEAD or one of its ancestors. Only an object id counts:
     * {@code Repository.resolve} would prefer a tag or a branch of the same name.
     *
     * @param aCommit 7-40 hex digits
     */
    public boolean isInHead(String aCommit) {
        try (Repository repository = open(); RevWalk walk = new RevWalk(repository); ObjectReader reader = repository.newObjectReader()) {
            List<RevCommit> commits = new ArrayList<>();
            for (ObjectId id : reader.resolve(AbbreviatedObjectId.fromString(aCommit))) {
                if (reader.has(id) && reader.open(id).getType() == Constants.OBJ_COMMIT) {
                    commits.add(walk.parseCommit(id));
                }
            }
            return commits.size() == 1 && walk.isMergedInto(commits.get(0), walk.parseCommit(resolveHead(repository)));
        } catch (IOException e) {
            throw new ReadableException("The operator cannot look for commits in its git repository; see its log", e);
        }
    }

    /** Changed, added, removed and untracked files under the given directories. */
    public List<String> uncommitted(List<String> aDirs) {
        try (Repository repository = open(); Git git = new Git(repository)) {
            StatusCommand command = git.status();
            aDirs.forEach(command::addPath);
            Status          status = command.call();
            TreeSet<String> files  = new TreeSet<>(status.getUncommittedChanges());
            files.addAll(status.getUntracked());
            return List.copyOf(files);
        } catch (IOException | GitAPIException e) {
            throw new ReadableException("The operator cannot read the status of its git repository; see its log", e);
        }
    }

    private Repository open() throws IOException {
        return new FileRepositoryBuilder().setWorkTree(repoDir).setMustExist(true).build();
    }

    private static ObjectId resolveHead(Repository aRepository) throws IOException {
        ObjectId head = aRepository.resolve(Constants.HEAD);
        if (head == null) {
            throw new IOException("No commits yet");
        }
        return head;
    }
}
