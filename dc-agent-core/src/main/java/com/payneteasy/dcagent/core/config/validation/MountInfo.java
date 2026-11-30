package com.payneteasy.dcagent.core.config.validation;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

/**
 * {@code /proc/self/mountinfo}, opened once and read again from its start on every call — never
 * reopened by name.
 *
 * <p>The sandbox launcher grants this file by a Landlock rule, and a Landlock rule holds the inode it
 * was given. A procfs file has no stable inode: once the kernel evicts its dentry (memory pressure,
 * {@code drop_caches}), the next open by name gets a new inode that no rule covers and is denied, until
 * the agent restarts. Landlock checks only at open, and an open file keeps its dentry, so the file
 * opened at start stays readable. Reading from offset 0 gives the mounts as they are now.
 */
public final class MountInfo {

    /** Far above any real table; a larger one is refused rather than read into memory. */
    static final int MAX_BYTES = 16 * 1024 * 1024;

    private static final MountInfo SELF = new MountInfo(Path.of("/proc/self/mountinfo"));

    private final Path  path;
    private FileChannel channel; // guarded by this, open for the life of the process
    private boolean     absent;  // guarded by this

    MountInfo(Path aPath) {
        path = aPath;
    }

    /** The mounts of this process. The agent opens it at start, while the sandbox rule holds. */
    public static MountInfo self() {
        return SELF;
    }

    /**
     * Opens the file, once; nothing when it does not exist (not Linux).
     *
     * @throws IOException it exists but cannot be opened
     */
    public synchronized void open() throws IOException {
        if (channel == null && !absent) {
            if (!Files.exists(path)) {
                absent = true;
                return;
            }
            channel = FileChannel.open(path, StandardOpenOption.READ);
        }
    }

    /**
     * The lines as they are now; none when the file does not exist (not Linux).
     *
     * @throws IOException it cannot be read, is too large or is not UTF-8
     */
    public synchronized List<String> lines() throws IOException {
        open();
        if (channel == null) {
            return List.of();
        }
        channel.position(0);
        ByteArrayOutputStream out    = new ByteArrayOutputStream(16 * 1024);
        ByteBuffer            buffer = ByteBuffer.allocate(64 * 1024);
        int                   read;
        while ((read = channel.read(buffer)) != -1) {
            if (out.size() + read > MAX_BYTES) {
                throw new IOException("more than " + MAX_BYTES + " bytes");
            }
            out.write(buffer.array(), 0, read);
            buffer.clear();
        }
        String text = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(out.toByteArray()))
                .toString();
        List<String> lines = new ArrayList<>();
        int          start = 0;
        while (start < text.length()) {
            int end = text.indexOf('\n', start);
            if (end < 0) {
                end = text.length();
            }
            lines.add(text.substring(start, end));
            start = end + 1;
        }
        return lines;
    }
}
