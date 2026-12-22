package com.payneteasy.dcagent.operator.service.rollout.mark;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.payneteasy.dcagent.core.util.AtomicFiles;
import com.payneteasy.dcagent.core.util.SafeFiles;
import com.payneteasy.dcagent.operator.service.error.ReadableException;
import com.payneteasy.dcagent.operator.service.rollout.agent.ServiceSnapshot;
import com.payneteasy.dcagent.operator.service.rollout.resolve.ServiceAddress;
import com.payneteasy.dcagent.operator.service.rollout.resolve.ServiceKey;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.UnaryOperator;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Marks of all services in one small file. A write is durable when the method returns, otherwise it
 * throws and the change the mark announces must not be made. A file that cannot be read is an error
 * for every method: it must not look like "nothing is pending".
 */
public class ServiceMarkStore {

    private final Gson gson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private final File file;

    private Map<ServiceKey, ServiceMark> marks;

    public ServiceMarkStore(File aDir) {
        file = new File(aDir, "marks.json").getAbsoluteFile();
    }

    public synchronized Optional<ServiceMark> find(ServiceKey aKey) {
        return Optional.ofNullable(load().get(aKey));
    }

    public synchronized List<ServiceMark> all() {
        return new ArrayList<>(load().values());
    }

    /** Another one after every change of any mark. */
    public String version() {
        return Integer.toHexString(all().stream().map(ServiceMark::version).toList().hashCode());
    }

    /** Before a push. */
    public void markPending(ServiceAddress aService, String aAppName, PendingType aType, String aRunId, long aNow) {
        update(aService, aAppName, it -> new ServiceMark(it.agentUrl(), it.serviceName(), it.host(), it.appName(), it.version()
                , PendingType.max(aType, it.pending()), it.pending() != null ? it.pendingSince() : aNow
                , it.stopped(), it.stoppedSince(), it.stoppedProcess(), it.startLater(), aRunId != null ? aRunId : it.runId()));
    }

    /** Before {@code svc -d}. @param aProcess the one that is going to stop */
    public void markStopped(ServiceAddress aService, String aAppName, boolean aStartLater, String aRunId, long aNow, ServiceSnapshot.Process aProcess) {
        update(aService, aAppName, it -> new ServiceMark(it.agentUrl(), it.serviceName(), it.host(), it.appName(), it.version()
                , it.pending(), it.pendingSince(), true, aNow, aProcess, aStartLater, aRunId));
    }

    /**
     * Whether the process that a rollout has told to stop may still be ending. An agent says it itself, except for a service
     * with a {@code down} file: that one is UP_NORMALLY_DOWN until its process is gone.
     *
     * @param aNow {@code null} when the service is not known
     */
    public synchronized boolean isStopping(ServiceKey aKey, ServiceSnapshot aNow) {
        if (aNow == null || !aNow.mayBeStopping()) {
            return false;
        }
        ServiceMark mark = load().get(aKey);
        return mark != null && mark.stopped() && aNow.process().equals(mark.stoppedProcess());
    }

    /** A new process has started after the files were written and is verified. */
    public synchronized void clear(ServiceKey aKey) {
        if (load().containsKey(aKey)) {
            Map<ServiceKey, ServiceMark> changed = new LinkedHashMap<>(load());
            changed.remove(aKey);
            save(changed);
        }
    }

    /**
     * Before a signal of a rollout to a service with a mark. The mark is a new one from now on: who
     * watches a signal sent earlier by hand must not clear it when the process of this run appears.
     */
    public synchronized void renew(ServiceKey aKey, String aRunId) {
        ServiceMark mark = load().get(aKey);
        if (mark != null) {
            put(new ServiceMark(mark.agentUrl(), mark.serviceName(), mark.host(), mark.appName(), mark.version()
                    , mark.pending(), mark.pendingSince(), mark.stopped(), mark.stoppedSince(), mark.stoppedProcess(), mark.startLater(), aRunId));
        }
    }

    /** The announced change was not made. @param aBefore the mark as it was, {@code null} — there was none */
    public synchronized void restore(ServiceKey aKey, ServiceMark aBefore) {
        if (aBefore == null) {
            clear(aKey);
            return;
        }
        Map<ServiceKey, ServiceMark> changed = new LinkedHashMap<>(load());
        changed.put(aKey, aBefore);
        save(changed);
    }

    /** Clears only if nobody has written the mark since it was read. */
    public synchronized void clearIfSame(ServiceMark aMark) {
        if (aMark.equals(load().get(aMark.key()))) {
            clear(aMark.key());
        }
    }

    /** The service is not stopped any more, or was meant to stay so; what is pending stays. */
    public synchronized void clearStopped(ServiceKey aKey) {
        ServiceMark mark = load().get(aKey);
        if (mark == null || !mark.stopped()) {
            return;
        }
        put(new ServiceMark(mark.agentUrl(), mark.serviceName(), mark.host(), mark.appName(), mark.version()
                , mark.pending(), mark.pendingSince(), false, 0, null, false, mark.runId()));
    }

    /** {@link #clearStopped} for a decision made some time ago: not if anybody has written the mark since. */
    public synchronized void clearStoppedIfSame(ServiceMark aMark) {
        if (aMark.equals(load().get(aMark.key()))) {
            clearStopped(aMark.key());
        }
    }

    private synchronized void update(ServiceAddress aService, String aAppName, UnaryOperator<ServiceMark> aChange) {
        ServiceMark current = load().get(aService.key());
        ServiceMark base    = current != null ? current : new ServiceMark(aService.key().agentUrl(), aService.serviceName(), aService.host(), aAppName
                , null, null, 0, false, 0, null, false, null);
        put(aChange.apply(base));
    }

    private void put(ServiceMark aMark) {
        Map<ServiceKey, ServiceMark> changed = new LinkedHashMap<>(load());
        if (aMark.isEmpty()) {
            changed.remove(aMark.key());
        } else {
            changed.put(aMark.key(), new ServiceMark(aMark.agentUrl(), aMark.serviceName(), aMark.host(), aMark.appName(), UUID.randomUUID().toString()
                    , aMark.pending(), aMark.pendingSince(), aMark.stopped(), aMark.stoppedSince(), aMark.stoppedProcess(), aMark.startLater(), aMark.runId()));
        }
        save(changed);
    }

    private void save(Map<ServiceKey, ServiceMark> aMarks) {
        try {
            SafeFiles.createDirs(file.getParentFile());
            AtomicFiles.replace(file.toPath(), gson.toJson(aMarks.values()).getBytes(UTF_8));
        } catch (IOException | RuntimeException e) {
            throw new ReadableException("The operator cannot write marks.json in its ROLLOUT_RUNS_DIR, where it notes which services need a restart; see its log", e);
        }
        marks = aMarks;
    }

    private Map<ServiceKey, ServiceMark> load() {
        if (marks != null) {
            return marks;
        }
        Map<ServiceKey, ServiceMark> loaded = new LinkedHashMap<>();
        if (file.exists()) {
            try {
                ServiceMark[] items = gson.fromJson(Files.readString(file.toPath()), ServiceMark[].class);
                if (items == null) {
                    throw new IllegalStateException("The file is empty");
                }
                for (ServiceMark mark : items) {
                    loaded.put(mark.key(), mark);
                }
            } catch (IOException | RuntimeException e) {
                throw new ReadableException("The operator cannot read marks.json in its ROLLOUT_RUNS_DIR: it says which services still need a restart. Repair or remove the file, see the operator log", e);
            }
        }
        marks = loaded;
        return marks;
    }
}
