package com.payneteasy.dcagent.operator.service.rollout.preview;

import com.payneteasy.dcagent.operator.service.rollout.resolve.AppTarget;
import com.payneteasy.dcagent.operator.service.rollout.resolve.TaskArchive;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** Previews that can still be run. They hold packed tasks, so there are few of them and not for long. */
public class PreviewCache {

    public static final long TTL_MS = 30 * 60_000L;

    private static final int  MAX       = 20;
    private static final long MAX_BYTES = 256L * 1024 * 1024;

    private final Map<String, RolloutPreview> previews = new LinkedHashMap<>();
    private final long                        maxBytes;

    public PreviewCache() {
        this(MAX_BYTES);
    }

    PreviewCache(long aMaxBytes) {
        maxBytes = aMaxBytes;
    }

    public synchronized void put(RolloutPreview aPreview, long aNow) {
        removeOld(aNow);
        previews.put(aPreview.previewId(), aPreview);
        long                     bytes  = previews.values().stream().mapToLong(PreviewCache::size).sum();
        Iterator<RolloutPreview> oldest = previews.values().iterator();
        while (previews.size() > MAX || bytes > maxBytes && previews.size() > 1) {
            bytes -= size(oldest.next());
            oldest.remove();
        }
    }

    /** Apps of one task share its archive. */
    private static long size(RolloutPreview aPreview) {
        long archives = aPreview.targets().stream().map(AppTarget::archive).distinct().mapToLong(TaskArchive::size).sum();
        long diffs    = aPreview.plan().changes().stream().flatMap(it -> it.diff().stream()).mapToLong(it -> 2L * it.length()).sum();
        return archives + diffs;
    }

    public synchronized Optional<RolloutPreview> find(String aPreviewId, long aNow) {
        removeOld(aNow);
        return Optional.ofNullable(previews.get(aPreviewId));
    }

    /** Taken by a run: the same preview is not run twice. */
    public synchronized void remove(String aPreviewId) {
        previews.remove(aPreviewId);
    }

    private void removeOld(long aNow) {
        previews.values().removeIf(it -> aNow - it.createdAt() > TTL_MS);
    }
}
