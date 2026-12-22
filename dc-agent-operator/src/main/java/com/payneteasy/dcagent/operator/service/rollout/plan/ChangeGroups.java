package com.payneteasy.dcagent.operator.service.rollout.plan;

import com.payneteasy.dcagent.operator.service.checktext.CheckOperation;
import com.payneteasy.dcagent.operator.service.checktext.CheckOperationType;
import com.payneteasy.dcagent.operator.service.rollout.plan.ChangeGroup.ChangedApp;
import com.payneteasy.dcagent.operator.service.rollout.resolve.AppTarget;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Collects equal changes of different hosts, so that a host that differs stands out. */
public class ChangeGroups {

    private static final int MAX_DIFF_LINES = 2_000;
    /** A minified file is one line of megabytes. */
    private static final int MAX_LINE       = 2_000;
    /** Of one rollout: the diffs stay in memory with the preview and go to the file of the run. */
    private static final int MAX_CHARS      = 4_000_000;

    private final Map<Key, List<ChangedApp>> groups = new LinkedHashMap<>();
    private final Map<String, Integer>       apps   = new HashMap<>();
    private int                              left   = MAX_CHARS;

    /** The run file is the service's own: {@code /service/<name>/run}. */
    public static boolean isRunFile(CheckOperation aOperation, AppTarget aTarget) {
        return aOperation.path().endsWith("/" + aTarget.serviceName() + "/run");
    }

    public void add(AppTarget aTarget, List<CheckOperation> aOperations) {
        apps.merge(aTarget.taskName(), 1, Integer::sum);
        for (CheckOperation operation : aOperations) {
            Key key = new Key(aTarget.taskName(), operation, isRunFile(operation, aTarget));
            groups.computeIfAbsent(key, it -> new ArrayList<>()).add(new ChangedApp(aTarget.appName(), aTarget.host()));
        }
    }

    /** Tasks in the order of the rollout; the run file first: it is what most updates are about. */
    public List<ChangeGroup> build() {
        List<ChangeGroup> result = new ArrayList<>();
        for (String task : tasksInOrder()) {
            for (boolean runFile : new boolean[]{true, false}) {
                groups.forEach((key, changed) -> {
                    if (key.task.equals(task) && key.runFile == runFile) {
                        result.add(group(key, changed));
                    }
                });
            }
        }
        return result;
    }

    private Set<String> tasksInOrder() {
        Set<String> tasks = new LinkedHashSet<>();
        groups.keySet().forEach(it -> tasks.add(it.task));
        return tasks;
    }

    private ChangeGroup group(Key aKey, List<ChangedApp> aApps) {
        List<String>       diff  = aKey.operation.diff();
        List<String>       shown = cut(diff);
        CheckOperationType type  = aKey.operation.type();
        return new ChangeGroup(aKey.task, type, aKey.operation.path(), aKey.operation.attributes(), shown, diff.size() - shown.size()
                , aKey.runFile, aApps, apps.get(aKey.task));
    }

    private List<String> cut(List<String> aDiff) {
        List<String> shown = new ArrayList<>();
        for (String line : aDiff) {
            String text = line.length() <= MAX_LINE ? line : line.substring(0, MAX_LINE) + " ... and " + (line.length() - MAX_LINE) + " more characters";
            if (shown.size() == MAX_DIFF_LINES || text.length() > left) {
                break;
            }
            left -= text.length();
            shown.add(text);
        }
        return shown;
    }

    private record Key(String task, CheckOperation operation, boolean runFile) {
    }
}
