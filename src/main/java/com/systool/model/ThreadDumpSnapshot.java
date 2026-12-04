package com.systool.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 单次 JStack 线程转储完整快照模型。
 */
public class ThreadDumpSnapshot {

    private final String snapshotId;
    private final long sampleTimeMs;
    private final int targetPid;
    private final String jvmHeader;
    private final String sourceDescription;
    private final boolean offlineLoaded;
    private final List<ThreadInfo> threads;
    private final List<ThreadPoolSummary> threadPools;
    private final List<DeadlockInfo> deadlocks;
    private final int runnableCount;
    private final int blockedCount;
    private final int waitingCount;
    private final int timedWaitingCount;
    private final int otherStateCount;
    private final String rawText;

    public ThreadDumpSnapshot(
            String snapshotId,
            long sampleTimeMs,
            int targetPid,
            String jvmHeader,
            String sourceDescription,
            boolean offlineLoaded,
            List<ThreadInfo> threads,
            List<ThreadPoolSummary> threadPools,
            List<DeadlockInfo> deadlocks,
            int runnableCount,
            int blockedCount,
            int waitingCount,
            int timedWaitingCount,
            int otherStateCount,
            String rawText) {
        this.snapshotId = snapshotId == null ? "" : snapshotId;
        this.sampleTimeMs = sampleTimeMs;
        this.targetPid = targetPid;
        this.jvmHeader = jvmHeader == null ? "" : jvmHeader;
        this.sourceDescription = sourceDescription == null ? "" : sourceDescription;
        this.offlineLoaded = offlineLoaded;
        this.threads = threads == null
                ? Collections.<ThreadInfo>emptyList()
                : Collections.unmodifiableList(new ArrayList<ThreadInfo>(threads));
        this.threadPools = threadPools == null
                ? Collections.<ThreadPoolSummary>emptyList()
                : Collections.unmodifiableList(new ArrayList<ThreadPoolSummary>(threadPools));
        this.deadlocks = deadlocks == null
                ? Collections.<DeadlockInfo>emptyList()
                : Collections.unmodifiableList(new ArrayList<DeadlockInfo>(deadlocks));
        this.runnableCount = runnableCount;
        this.blockedCount = blockedCount;
        this.waitingCount = waitingCount;
        this.timedWaitingCount = timedWaitingCount;
        this.otherStateCount = otherStateCount;
        this.rawText = rawText == null ? "" : rawText;
    }

    public String getSnapshotId() {
        return snapshotId;
    }

    public long getSampleTimeMs() {
        return sampleTimeMs;
    }

    public int getTargetPid() {
        return targetPid;
    }

    public String getJvmHeader() {
        return jvmHeader;
    }

    public String getSourceDescription() {
        return sourceDescription;
    }

    public boolean isOfflineLoaded() {
        return offlineLoaded;
    }

    public List<ThreadInfo> getThreads() {
        return threads;
    }

    public List<ThreadPoolSummary> getThreadPools() {
        return threadPools;
    }

    public List<DeadlockInfo> getDeadlocks() {
        return deadlocks;
    }

    public int getRunnableCount() {
        return runnableCount;
    }

    public int getBlockedCount() {
        return blockedCount;
    }

    public int getWaitingCount() {
        return waitingCount;
    }

    public int getTimedWaitingCount() {
        return timedWaitingCount;
    }

    public int getOtherStateCount() {
        return otherStateCount;
    }

    public String getRawText() {
        return rawText;
    }

    public int getTotalThreads() {
        return threads.size();
    }
}
