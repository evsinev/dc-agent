package com.payneteasy.dcagent.operator.service.rollout.run;

import com.google.gson.Gson;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** A run in progress: the runner writes here, the UI reads copies. */
class RolloutRun {

    private static final Logger LOG = LoggerFactory.getLogger(RolloutRun.class);

    private final Gson       gson = new Gson();
    private final RunRecord  record;
    private final RunStore   store;
    private final RunControl control;

    /** The files of the current step have been written. */
    private boolean written;

    RolloutRun(RunRecord aRecord, RunStore aStore, RunControl aControl) {
        record  = aRecord;
        store   = aStore;
        control = aControl;
    }

    RunControl control() {
        return control;
    }

    String runId() {
        return record.getRunId();
    }

    synchronized RunRecord copy() {
        return gson.fromJson(gson.toJson(record), RunRecord.class);
    }

    synchronized RunStatus status() {
        return record.getStatus();
    }

    synchronized void stepStarted(int aIndex) {
        StepRecord step = record.getSteps().get(aIndex);
        step.setStatus(StepStatus.RUNNING);
        step.setStartedAt(control.now());
        written = false;
        save();
    }

    /** Only in memory: changes every second. */
    synchronized void progress(int aIndex, String aText) {
        record.getSteps().get(aIndex).setStatusText(aText);
    }

    synchronized void filesWritten(int aIndex) {
        progress(aIndex, "files written");
        written = true;
        save();
    }

    synchronized void paused(int aIndex) {
        record.setStatus(RunStatus.PAUSED);
        record.getSteps().get(aIndex).setStatus(StepStatus.PAUSED);
        save();
    }

    synchronized void stepFinished(int aIndex, RolloutRunner.StepResult aResult) {
        StepRecord step = record.getSteps().get(aIndex);
        step.setStatus(aResult.status());
        step.setStatusText(aResult.text());
        step.setFinishedAt(control.now());
        record.setStatus(RunStatus.RUNNING);
        save();
    }

    synchronized void stepFailed(int aIndex, RunStatus aStatus, String aMessage, String aLogLines) {
        StepRecord step = record.getSteps().get(aIndex);
        step.setStatus(StepStatus.FAILED);
        step.setStatusText(aMessage);
        step.setLogLines(aLogLines);
        step.setFinishedAt(control.now());
        finish(aStatus, RunMessages.stopped(record.getSteps(), aIndex, written));
    }

    synchronized void done(boolean aMarksRemoved) {
        finish(RunStatus.DONE, RunMessages.done(record.getSteps()) + (aMarksRemoved ? "" : "; services left stopped are still marked, see the operator log"));
    }

    /** The runner itself has failed. */
    synchronized void crashed(Throwable aError) {
        if (record.getStatus().isActive()) {
            finish(RunStatus.FAILED, "Internal error: " + aError);
        }
    }

    private void finish(RunStatus aStatus, String aMessage) {
        record.setStatus(aStatus);
        record.setMessage(aMessage);
        record.setFinishedAt(control.now());
        save();
    }

    /** The first save is made before the run starts; a later failure must not stop a service halfway. */
    private void save() {
        try {
            store.save(record);
        } catch (RuntimeException e) {
            LOG.error("Cannot save the rollout run {}", record.getRunId(), e);
        }
    }
}
