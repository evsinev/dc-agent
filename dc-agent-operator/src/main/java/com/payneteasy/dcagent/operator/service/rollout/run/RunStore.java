package com.payneteasy.dcagent.operator.service.rollout.run;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.payneteasy.dcagent.core.util.AtomicFiles;
import com.payneteasy.dcagent.core.util.SafeFiles;
import com.payneteasy.dcagent.operator.service.error.ReadableException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** {@code runs/<runId>.json}. Ids sort by time. Summaries are kept in memory. */
public class RunStore {

    private static final Logger  LOG       = LoggerFactory.getLogger(RunStore.class);
    private static final Pattern RUN_ID    = Pattern.compile("\\d{8}-\\d{6}-[0-9a-f]{8}");
    private static final String  EXTENSION = ".json";

    private final Gson gson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private final File dir;
    private final int  keep;

    private TreeMap<String, RunSummary> summaries;

    public RunStore(File aDir, int aKeep) {
        dir  = new File(aDir, "runs").getAbsoluteFile();
        keep = aKeep;
    }

    public synchronized void save(RunRecord aRecord) {
        Map<String, RunSummary> all = summaries();
        try {
            SafeFiles.createDirs(dir);
            AtomicFiles.replace(file(aRecord.getRunId()).toPath(), gson.toJson(aRecord).getBytes(UTF_8));
        } catch (IOException | RuntimeException e) {
            throw new ReadableException("The operator cannot write the history of runs to its ROLLOUT_RUNS_DIR; see its log", e);
        }
        all.put(aRecord.getRunId(), RunSummary.of(aRecord));
    }

    public synchronized Optional<RunRecord> find(String aRunId) {
        if (aRunId == null || !RUN_ID.matcher(aRunId).matches() || !file(aRunId).isFile()) {
            return Optional.empty();
        }
        try {
            return Optional.of(read(file(aRunId)));
        } catch (RuntimeException e) {
            throw new ReadableException("The operator cannot read this run; see its log", e);
        }
    }

    /** Newest first. */
    public synchronized List<RunSummary> list() {
        return new ArrayList<>(summaries().descendingMap().values());
    }

    /**
     * Keeps the newest runs, one-off ones and those from git counted apart.
     *
     * @param aReferenced runs that a mark still points to: never removed
     */
    public synchronized void prune(Set<String> aReferenced) {
        int oneOff  = 0;
        int fromGit = 0;
        for (RunSummary run : list()) {
            int position = run.isOneOff() ? ++oneOff : ++fromGit;
            if (position > keep && !run.status().isActive() && !aReferenced.contains(run.runId())) {
                SafeFiles.deleteFileWithWarning(file(run.runId()), "old rollout run");
                summaries.remove(run.runId());
            }
        }
    }

    private TreeMap<String, RunSummary> summaries() {
        if (summaries == null) {
            TreeMap<String, RunSummary> loaded = new TreeMap<>();
            for (File file : SafeFiles.listFiles(dir, it -> it.getName().endsWith(EXTENSION))) {
                String id = file.getName().substring(0, file.getName().length() - EXTENSION.length());
                if (!RUN_ID.matcher(id).matches()) {
                    continue;
                }
                try {
                    loaded.put(id, RunSummary.of(read(file)));
                } catch (RuntimeException e) {
                    LOG.error("Skipping the unreadable run {}", file, e);
                }
            }
            summaries = loaded;
        }
        return summaries;
    }

    private RunRecord read(File aFile) {
        try {
            RunRecord record = gson.fromJson(Files.readString(aFile.toPath()), RunRecord.class);
            if (record == null || record.getStatus() == null || record.getSteps() == null) {
                throw new IllegalStateException("Not a rollout run: " + aFile);
            }
            return record;
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + aFile, e);
        }
    }

    private File file(String aRunId) {
        return new File(dir, aRunId + EXTENSION);
    }
}
