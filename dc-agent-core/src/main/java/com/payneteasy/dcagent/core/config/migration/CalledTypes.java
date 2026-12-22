package com.payneteasy.dcagent.core.config.migration;

import com.payneteasy.dcagent.core.config.model.TaskType;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.ISO_8859_1;

/**
 * The types commands were called as, from the agent's own log (a multilog directory). Agents 1.6–1.8
 * log every call of a command without a {@code type} with the type its URL stands for — before they
 * check the key, so a call rejected right after it, on the same thread, does not count.
 */
public final class CalledTypes {

    private static final Pattern LINE    = Pattern.compile("^(?:@\\w+ )?[\\d.]+ [\\d:.]+ \\[([^]]+)] WARN +\\S+ +- (.*)$");
    private static final Pattern NO_TYPE = Pattern.compile("^Command (\\S+) has no type in its config, expected ([A-Z_]+);.*");
    private static final Pattern REJECT  = Pattern.compile("^Rejected request for command (\\S+) \\(([A-Z_]+)\\): (.*)$");
    /** Rejected before the "no type" line would be written: says nothing about the call before it. */
    private static final Pattern EARLIER = Pattern.compile("^(?:no api-key|invalid command name|cannot load config|empty config|type ).*");

    private record Call(String name, TaskType type) {
    }

    private final Map<String, Call>          lastByThread = new HashMap<>();
    private final Map<String, Set<TaskType>> types        = new HashMap<>();

    private CalledTypes() {
    }

    /** By command name; empty for a directory without such a log. */
    public static Map<String, Set<TaskType>> read(Path aLogDir) throws IOException {
        for (int attempt = 1; ; attempt++) {
            List<Path> files = logFiles(aLogDir);
            try {
                Map<String, Set<TaskType>> types = read(files);
                if (files.equals(logFiles(aLogDir))) {
                    return types;
                }
            } catch (NoSuchFileException e) {
                if (!Files.isDirectory(aLogDir)) {
                    throw e;
                } // else the oldest file, deleted by a rotation
            }
            if (attempt == 3) { // rotated while it was read: a file may have been missed
                throw new IOException("The log keeps rotating");
            }
        }
    }

    private static Map<String, Set<TaskType>> read(List<Path> aFiles) throws IOException {
        CalledTypes calls = new CalledTypes();
        for (Path file : aFiles) {
            try (BufferedReader reader = Files.newBufferedReader(file, ISO_8859_1)) {
                for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                    calls.add(line);
                }
            }
        }
        calls.lastByThread.values().forEach(calls::accepted);
        return calls.types;
    }

    /** Oldest first: multilog names a finished file {@code @<time>.s} (or {@code .u}), the open one {@code current}. */
    private static List<Path> logFiles(Path aLogDir) throws IOException {
        Map<String, Path> finished = new TreeMap<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(aLogDir, "@*.[su]")) {
            stream.forEach(file -> finished.put(file.getFileName().toString(), file));
        }
        List<Path> files = new ArrayList<>(finished.values());
        files.add(aLogDir.resolve("current"));
        files.removeIf(file -> !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS));
        return files;
    }

    private void add(String aLine) {
        Matcher line = LINE.matcher(aLine);
        if (!line.matches()) {
            return;
        }
        String  thread = line.group(1);
        Matcher noType = NO_TYPE.matcher(line.group(2));
        if (noType.matches()) {
            Call previous = lastByThread.remove(thread);
            if (previous != null) {
                accepted(previous);
            }
            TaskType type = type(noType.group(2));
            if (type != null) {
                lastByThread.put(thread, new Call(noType.group(1), type));
            }
            return;
        }
        Matcher reject = REJECT.matcher(line.group(2));
        if (reject.matches() && !EARLIER.matcher(reject.group(3)).matches()) {
            lastByThread.remove(thread, new Call(reject.group(1), type(reject.group(2))));
        }
    }

    private void accepted(Call aCall) {
        types.computeIfAbsent(aCall.name(), name -> EnumSet.noneOf(TaskType.class)).add(aCall.type());
    }

    private static TaskType type(String aName) {
        try {
            return TaskType.valueOf(aName);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
