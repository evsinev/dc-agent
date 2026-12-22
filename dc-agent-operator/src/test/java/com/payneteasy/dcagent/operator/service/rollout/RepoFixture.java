package com.payneteasy.dcagent.operator.service.rollout;

import org.eclipse.jgit.api.Git;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** A config repository with apps, tasks and rollouts. */
public class RepoFixture {

    private final File dir;

    public RepoFixture(File aDir) throws IOException {
        dir = aDir;
        Files.createDirectories(path("apps"));
        Files.createDirectories(path("tasks"));
    }

    public File dir() {
        return dir;
    }

    public Path path(String aName) {
        return new File(dir, aName).toPath();
    }

    public RepoFixture file(String aName, String aText) throws IOException {
        Files.createDirectories(path(aName).getParent());
        Files.writeString(path(aName), aText);
        return this;
    }

    public RepoFixture app(String aName, String aTask, String aHost) throws IOException {
        return file("apps/" + aName + ".yaml", "appName: " + aName + "\ntaskName: " + aTask + "\ntaskHost: " + aHost + "\ntaskType: DOCKER\n");
    }

    /** A task with one {@code dirConfig}; the service is {@code <task>-svc}. */
    public RepoFixture task(String aName) throws IOException {
        file("tasks/" + aName + "/dc-docker.yml", """
                name: %s-svc
                image: { name: "example/%s:1" }
                directories: { sourceBaseDir: /opt/%s, destinationBaseDir: /app }
                volumes:
                  - dirConfig: { source: ./conf, destination: ./conf, configPath: conf }
                """.formatted(aName, aName, aName));
        return file("tasks/" + aName + "/conf/app.yaml", "a: 1\n");
    }

    public RepoFixture rollout(String aName, String aYaml) throws IOException {
        return file("rollouts/" + aName + ".yaml", aYaml);
    }

    /** @return the commit */
    public String commit(String aMessage) throws Exception {
        try (Git git = new File(dir, ".git").exists() ? Git.open(dir) : Git.init().setDirectory(dir).call()) {
            git.add().addFilepattern(".").call();
            return git.commit().setMessage(aMessage).setSign(false)
                    .setAuthor("Author", "author@example.com").setCommitter("Author", "author@example.com").call().getName();
        }
    }
}
