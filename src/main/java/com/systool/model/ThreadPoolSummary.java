package com.systool.model;

/**
 * 线程池健康画像聚合模型（从 JStack 线程名规律归一化得出）。
 */
public class ThreadPoolSummary {

    private final String poolPattern;
    private final int totalCount;
    private final int runnableCount;
    private final int blockedCount;
    private final int waitingCount;
    private final int timedWaitingCount;
    private final double busyPercent;
    private final String sampleTopFrame;

    public ThreadPoolSummary(
            String poolPattern,
            int totalCount,
            int runnableCount,
            int blockedCount,
            int waitingCount,
            int timedWaitingCount,
            double busyPercent,
            String sampleTopFrame) {
        this.poolPattern = poolPattern == null ? "" : poolPattern;
        this.totalCount = totalCount;
        this.runnableCount = runnableCount;
        this.blockedCount = blockedCount;
        this.waitingCount = waitingCount;
        this.timedWaitingCount = timedWaitingCount;
        this.busyPercent = busyPercent;
        this.sampleTopFrame = sampleTopFrame == null ? "" : sampleTopFrame;
    }

    public String getPoolPattern() {
        return poolPattern;
    }

    public int getTotalCount() {
        return totalCount;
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

    public double getBusyPercent() {
        return busyPercent;
    }

    public String getSampleTopFrame() {
        return sampleTopFrame;
    }
}
