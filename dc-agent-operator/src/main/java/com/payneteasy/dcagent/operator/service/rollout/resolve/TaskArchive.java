package com.payneteasy.dcagent.operator.service.rollout.resolve;

import com.payneteasy.dcagent.core.config.model.docker.DockerVolume;
import com.payneteasy.dcagent.core.config.model.docker.TDocker;
import com.payneteasy.dcagent.core.config.model.docker.TDockerBoundVariables;
import com.payneteasy.dcagent.core.config.model.docker.volumes.DirConfigVolume;
import com.payneteasy.dcagent.core.config.model.docker.volumes.IVolume;
import com.payneteasy.dcagent.core.modules.docker.HandlebarProcessor;
import com.payneteasy.dcagent.core.modules.docker.resolver.BoundVariablesResolver;
import com.payneteasy.dcagent.core.modules.docker.resolver.ContainerMountsCheck;
import com.payneteasy.dcagent.core.modules.docker.resolver.ResolverContext;
import com.payneteasy.dcagent.core.config.model.docker.BoundVariable;
import com.payneteasy.dcagent.core.yaml2json.YamlParser;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * A packed task as it is sent to agents, with what the operator has to know about it: the service
 * the agent will write and the host directories of {@code dirConfig} volumes. Read from the archive
 * itself, with the classes the agent uses ({@code PushDockerAction.pushService}), so the operator
 * never signals another service than the one the files belong to.
 */
public final class TaskArchive {

    private static final String DC_DOCKER = "dc-docker.yml";

    private final byte[]       bytes;
    private final String       serviceName;
    private final List<String> configDirs;
    private final Set<Path>    singleMounts;

    private TaskArchive(byte[] aBytes, String aServiceName, List<String> aConfigDirs, Set<Path> aSingleMounts) {
        bytes        = aBytes;
        serviceName  = aServiceName;
        configDirs   = List.copyOf(aConfigDirs);
        singleMounts = Set.copyOf(aSingleMounts);
    }

    /** @throws RuntimeException when {@code dc-docker.yml} is missing or the agent would refuse it */
    public static TaskArchive read(byte[] aZip) {
        return read(aZip, (parser, text) -> parser.parseTextStrict(text, TDocker.class, DC_DOCKER));
    }

    /** For a push that the agent itself checks: it may be newer than the operator and know more keys. */
    public static TaskArchive readForAnyAgent(byte[] aZip) {
        return read(aZip, (parser, text) -> parser.parseText(text, TDocker.class));
    }

    private static TaskArchive read(byte[] aZip, BiFunction<YamlParser, String, TDocker> aParse) {
        String                yaml      = dcDocker(aZip);
        YamlParser            parser    = new YamlParser();
        TDockerBoundVariables variables = parser.parseText(yaml, TDockerBoundVariables.class);
        List<BoundVariable>   merged    = new BoundVariablesResolver().mergeVariables(variables.getBoundVariables(), variables.getBoundVariablesMap());
        String                text      = new HandlebarProcessor().processTemplate(yaml, merged == null ? List.of() : merged);
        TDocker               docker    = aParse.apply(parser, text);
        ContainerMountsCheck.checkName(docker);
        return new TaskArchive(aZip.clone(), docker.getName(), configDirs(docker), singleMounts(docker));
    }

    public long size() {
        return bytes.length;
    }

    private static List<String> configDirs(TDocker aDocker) {
        List<String> dirs = new ArrayList<>();
        if (aDocker.getVolumes() == null) {
            return dirs;
        }
        for (DockerVolume volume : aDocker.getVolumes()) {
            DirConfigVolume dir = volume.getDirConfig();
            if (dir != null) {
                dirs.add(source(aDocker, dir).getAbsolutePath());
            }
        }
        return dirs;
    }

    private static Set<Path> singleMounts(TDocker aDocker) {
        Set<Path> mounts = new HashSet<>();
        if (aDocker.getVolumes() != null) {
            for (DockerVolume volume : aDocker.getVolumes()) {
                volume.allVolumes().values().stream()
                        .filter(it -> !(it instanceof DirConfigVolume))
                        .forEach(it -> mounts.add(source(aDocker, it).toPath().normalize()));
            }
        }
        return mounts;
    }

    private static File source(TDocker aDocker, IVolume aVolume) {
        return new ResolverContext(aDocker.getDirectories(), new File("/"), aVolume.getSource(), aVolume.getDestination(), null, null, null)
                .fullSource().getAbsoluteFile();
    }

    private static String dcDocker(byte[] aZip) {
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(aZip))) {
            for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                String name = entry.getName().startsWith("/") ? entry.getName().substring(1) : entry.getName();
                if (DC_DOCKER.equals(name)) {
                    return new String(in.readAllBytes(), UTF_8);
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read the packed task", e);
        }
        throw new IllegalStateException("The task has no " + DC_DOCKER);
    }

    public byte[] bytes() {
        return bytes.clone();
    }

    /** The daemontools service, {@code name} in {@code dc-docker.yml}. */
    public String serviceName() {
        return serviceName;
    }

    /** Host directories that are mounted as directories: the container sees files replaced in them. */
    public List<String> configDirs() {
        return configDirs;
    }

    /** Mounted by itself, maybe also inside a mounted directory: that mount keeps the file it was started with. */
    public boolean isMountedAlone(String aHostPath) {
        return singleMounts.contains(Path.of(aHostPath).normalize());
    }
}
