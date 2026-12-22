package com.payneteasy.dcagent.operator.service.checktext;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the text an agent answers to {@code DOCKER_CHECK} (see {@code FileSystemCheckImpl},
 * {@code Diffs}, {@code PushDockerAction} in dc-agent-core). A non-empty answer is not a drift by
 * itself: some lines are printed on every check. Every line is an operation, a diff line of the
 * operation above it, a known informational line, or unknown.
 */
public class CheckTextParser {

    private static final String DIFF_INDENT = "  ";

    /** {@code docker --version} may answer in several lines (podman-docker adds a notice). */
    private static final int MAX_VERSION_LINES = 6;

    /** The directory the agent extracts the task into: a new name for every request. */
    private static final Pattern WORK_DIR = Pattern.compile("/\\S*/docker-[A-Za-z0-9._-]+-\\d{10,}-[0-9a-f]{8}/");

    /** The first header line of a diff against a temporary file. */
    private static final Pattern DIFF_TEMP_HEADER = Pattern.compile("--- temp-\\S*\\.tmp");

    /** Emoji, variation selectors and spaces in front of a message. */
    private static final Pattern MESSAGE_PREFIX = Pattern.compile("^[^\\p{L}/\\d]+");

    private static final Pattern CREATE_DIRECTORY = Pattern.compile("Will create directory (/.+) \\.\\.\\.");
    private static final Pattern MAKE_EXECUTABLE  = Pattern.compile("Will add executable to (/.+)");
    private static final Pattern COPY_FILE        = Pattern.compile("Will copy file /.+? to (/.+) \\.\\.\\.");
    private static final Pattern WRITE_TEMPLATE   = Pattern.compile("Will write template file from [^/]+ to (/.+) \\.\\.\\.");
    private static final Pattern WRITE_WITH_MODE  = Pattern.compile("Will write file (/.+) \\((mode \\d+)\\) \\.\\.\\.");
    private static final Pattern WRITE_FILE       = Pattern.compile("Will write file (/.+) \\.\\.\\.");
    private static final Pattern SET_ATTRIBUTES   = Pattern.compile("Will set (.+?) on (/.+)");
    private static final Pattern CHANGE_ATTRIBUTES = Pattern.compile("Will change (.+?) of (/.+)");
    private static final Pattern DELETE           = Pattern.compile("Will delete (.+)");

    private static final String PASSWD_ENTRY = "passwdEntry via ";

    private static final List<Pattern> INFO = List.of(
              Pattern.compile("securityContext: runAsUser together with privileged: true .*")
            // agents before 1.14.7
            , Pattern.compile(".*: owner/mode on a readonly volume .*")
            // always followed by the operation that writes the file, or by an error
            , Pattern.compile("Fetching .+\\.\\.\\.")
    );

    public CheckReport parse(String aText) {
        List<CheckOperation> operations = new ArrayList<>();
        List<String>         info       = new ArrayList<>();
        List<String>         unknown    = new ArrayList<>();
        StringBuilder        normalized = new StringBuilder();
        Pending              current    = null;

        // '\n' only: a content line may hold any other separator
        String[] lines = aText == null ? new String[0] : aText.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];

            if (current != null && line.startsWith(DIFF_INDENT)) {
                String diff = line.substring(DIFF_INDENT.length());
                if (current.diff.isEmpty()) {
                    diff = DIFF_TEMP_HEADER.matcher(diff).replaceFirst("--- temp.tmp");
                }
                current.diff.add(diff);
                normalized.append(DIFF_INDENT).append(diff).append('\n');
                continue;
            }
            if (line.isBlank()) {
                continue;
            }

            String  message = MESSAGE_PREFIX.matcher(WORK_DIR.matcher(line).replaceFirst("/task/")).replaceFirst("");
            Pending parsed  = parseOperation(message);
            if (parsed != null) {
                addTo(operations, current);
                current = parsed;
                normalized.append(message).append('\n');
                continue;
            }

            addTo(operations, current);
            current = null;

            if (message.startsWith(PASSWD_ENTRY)) {
                int last = lastVersionLine(lines, i);
                if (last >= 0) {
                    info.add(joinLines(lines, i, last));
                    i = last;
                    continue;
                }
            }
            if (isInfo(message)) {
                info.add(message);
            } else {
                unknown.add(line);
                normalized.append(line).append('\n');
            }
        }
        addTo(operations, current);
        return new CheckReport(operations, info, unknown, normalized.toString());
    }

    private static int lastVersionLine(String[] aLines, int aFirst) {
        for (int i = aFirst; i < aLines.length && i < aFirst + MAX_VERSION_LINES; i++) {
            if (aLines[i].endsWith(")")) {
                return i;
            }
        }
        return -1;
    }

    private static String joinLines(String[] aLines, int aFirst, int aLast) {
        List<String> parts = new ArrayList<>();
        for (int i = aFirst; i <= aLast; i++) {
            parts.add(MESSAGE_PREFIX.matcher(aLines[i]).replaceFirst(""));
        }
        return String.join(" ", parts);
    }

    private static boolean isInfo(String aMessage) {
        return INFO.stream().anyMatch(it -> it.matcher(aMessage).matches());
    }

    private static void addTo(List<CheckOperation> aOperations, Pending aPending) {
        if (aPending != null) {
            aOperations.add(new CheckOperation(aPending.type, aPending.path, aPending.attributes, withoutHeader(aPending.diff)));
        }
    }

    private static List<String> withoutHeader(List<String> aDiff) {
        boolean hasHeader = aDiff.size() >= 2 && aDiff.get(0).startsWith("--- ") && aDiff.get(1).startsWith("+++ ");
        return hasHeader ? aDiff.subList(2, aDiff.size()) : aDiff;
    }

    private static Pending parseOperation(String aMessage) {
        Matcher matcher = CREATE_DIRECTORY.matcher(aMessage);
        if (matcher.matches()) {
            return new Pending(CheckOperationType.CREATE_DIRECTORY, matcher.group(1), "");
        }
        matcher = MAKE_EXECUTABLE.matcher(aMessage);
        if (matcher.matches()) {
            return new Pending(CheckOperationType.MAKE_EXECUTABLE, matcher.group(1), "");
        }
        matcher = COPY_FILE.matcher(aMessage);
        if (matcher.matches()) {
            return new Pending(CheckOperationType.COPY_FILE, matcher.group(1), "");
        }
        matcher = WRITE_TEMPLATE.matcher(aMessage);
        if (matcher.matches()) {
            return new Pending(CheckOperationType.WRITE_TEMPLATE, matcher.group(1), "");
        }
        matcher = WRITE_WITH_MODE.matcher(aMessage);
        if (matcher.matches()) {
            return new Pending(CheckOperationType.WRITE_FILE, matcher.group(1), matcher.group(2));
        }
        matcher = WRITE_FILE.matcher(aMessage);
        if (matcher.matches()) {
            return new Pending(CheckOperationType.WRITE_FILE, matcher.group(1), "");
        }
        matcher = SET_ATTRIBUTES.matcher(aMessage);
        if (matcher.matches()) {
            return new Pending(CheckOperationType.CHANGE_ATTRIBUTES, matcher.group(2), matcher.group(1));
        }
        matcher = CHANGE_ATTRIBUTES.matcher(aMessage);
        if (matcher.matches()) {
            return new Pending(CheckOperationType.CHANGE_ATTRIBUTES, matcher.group(2), matcher.group(1));
        }
        matcher = DELETE.matcher(aMessage);
        if (matcher.matches()) {
            return new Pending(CheckOperationType.DELETE, matcher.group(1), "");
        }
        return null;
    }

    /** An operation whose diff lines are still being read. */
    private static final class Pending {
        private final CheckOperationType type;
        private final String             path;
        private final String             attributes;
        private final List<String>       diff = new ArrayList<>();

        private Pending(CheckOperationType aType, String aPath, String aAttributes) {
            type       = aType;
            path       = aPath;
            attributes = aAttributes;
        }
    }
}
