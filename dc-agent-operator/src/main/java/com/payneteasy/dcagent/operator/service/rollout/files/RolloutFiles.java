package com.payneteasy.dcagent.operator.service.rollout.files;

import com.payneteasy.dcagent.core.util.SafeFiles;
import com.payneteasy.dcagent.operator.service.rollout.yaml.RolloutParser;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Optional;

import static java.nio.charset.StandardCharsets.UTF_8;

/** {@code rollouts/*.yaml} of the config repository. The directory may be absent: no rollouts yet. */
public class RolloutFiles {

    private static final String EXTENSION = ".yaml";

    private final File dir;

    public RolloutFiles(File aDir) {
        dir = aDir;
    }

    /** Names without {@code .yaml}, sorted. */
    public List<String> names() {
        return SafeFiles.listFiles(dir, it -> it.isFile() && isRollout(it.getName())).stream()
                .map(it -> name(it.getName()))
                .sorted()
                .toList();
    }

    /** Files that look like rollouts but are never read. */
    public List<String> ignoredFiles() {
        return SafeFiles.listFiles(dir, it -> it.isFile() && !isRollout(it.getName()) && (it.getName().endsWith(EXTENSION) || it.getName().endsWith(".yml"))).stream()
                .map(File::getName)
                .sorted()
                .toList();
    }

    private static boolean isRollout(String aFile) {
        return aFile.endsWith(EXTENSION) && RolloutParser.NAME.matcher(name(aFile)).matches();
    }

    private static String name(String aFile) {
        return aFile.substring(0, aFile.length() - EXTENSION.length());
    }

    public Optional<String> read(String aName) {
        if (!names().contains(aName)) {
            return Optional.empty();
        }
        return Optional.of(read(new File(dir, aName + EXTENSION)));
    }

    /** At most one byte over the limit is read: the parser refuses the rest. */
    public static String read(File aFile) {
        try (InputStream in = new FileInputStream(aFile)) {
            return new String(in.readNBytes(RolloutParser.MAX_BYTES + 1), UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + aFile.getPath(), e);
        }
    }
}
