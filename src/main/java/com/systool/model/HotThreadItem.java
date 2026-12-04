package com.systool.model;

/**
 * CPU 热点线程条目模型。
 */
public class HotThreadItem {

    private final String nidHex;
    private final long nidDec;
    private final String threadName;
    private final String state;
    private final double cpuPercent;
    private final double cpuDeltaMs;
    private final int activeSampleHits;
    private final int totalSampleRounds;
    private final ThreadInfo threadInfo;

    public HotThreadItem(
            String nidHex,
            long nidDec,
            String threadName,
            String state,
            double cpuPercent,
            double cpuDeltaMs,
            int activeSampleHits,
            int totalSampleRounds,
            ThreadInfo threadInfo) {
        this.nidHex = nidHex == null ? "" : nidHex;
        this.nidDec = nidDec;
        this.threadName = threadName == null ? "" : threadName;
        this.state = state == null ? "" : state;
        this.cpuPercent = cpuPercent;
        this.cpuDeltaMs = cpuDeltaMs;
        this.activeSampleHits = activeSampleHits;
        this.totalSampleRounds = totalSampleRounds;
        this.threadInfo = threadInfo;
    }

    public String getNidHex() {
        return nidHex;
    }

    public long getNidDec() {
        return nidDec;
    }

    public String getThreadName() {
        return threadName;
    }

    public String getState() {
        return state;
    }

    public double getCpuPercent() {
        return cpuPercent;
    }

    public double getCpuDeltaMs() {
        return cpuDeltaMs;
    }

    public int getActiveSampleHits() {
        return activeSampleHits;
    }

    public int getTotalSampleRounds() {
        return totalSampleRounds;
    }

    public ThreadInfo getThreadInfo() {
        return threadInfo;
    }
}
