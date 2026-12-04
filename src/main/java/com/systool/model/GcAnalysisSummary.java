package com.systool.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * GC 采样统计汇总与告警模型。
 */
public class GcAnalysisSummary {

    private final int sampleCount;
    private final String sourceDescription;
    private final double throughputPercent;
    private final double avgYgcMs;
    private final double avgFgcMs;
    private final double maxPauseMs;
    private final long ygcDelta;
    private final long fgcDelta;
    private final double oldPctDelta;
    private final boolean oldMonotonicRising;
    private final List<String> alerts;

    public GcAnalysisSummary(
            int sampleCount,
            String sourceDescription,
            double throughputPercent,
            double avgYgcMs,
            double avgFgcMs,
            double maxPauseMs,
            long ygcDelta,
            long fgcDelta,
            double oldPctDelta,
            boolean oldMonotonicRising,
            List<String> alerts) {
        this.sampleCount = sampleCount;
        this.sourceDescription = sourceDescription == null ? "" : sourceDescription;
        this.throughputPercent = throughputPercent;
        this.avgYgcMs = avgYgcMs;
        this.avgFgcMs = avgFgcMs;
        this.maxPauseMs = maxPauseMs;
        this.ygcDelta = ygcDelta;
        this.fgcDelta = fgcDelta;
        this.oldPctDelta = oldPctDelta;
        this.oldMonotonicRising = oldMonotonicRising;
        this.alerts = alerts == null
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(alerts));
    }

    public int getSampleCount() {
        return sampleCount;
    }

    public String getSourceDescription() {
        return sourceDescription;
    }

    public double getThroughputPercent() {
        return throughputPercent;
    }

    public double getAvgYgcMs() {
        return avgYgcMs;
    }

    public double getAvgFgcMs() {
        return avgFgcMs;
    }

    public double getMaxPauseMs() {
        return maxPauseMs;
    }

    public long getYgcDelta() {
        return ygcDelta;
    }

    public long getFgcDelta() {
        return fgcDelta;
    }

    public double getOldPctDelta() {
        return oldPctDelta;
    }

    public boolean isOldMonotonicRising() {
        return oldMonotonicRising;
    }

    public List<String> getAlerts() {
        return alerts;
    }
}
