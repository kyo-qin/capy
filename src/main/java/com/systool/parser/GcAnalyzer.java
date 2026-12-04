package com.systool.parser;

import com.systool.model.GcAnalysisSummary;
import com.systool.model.GcSamplePoint;
import com.systool.util.FormatUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * GC 统计与异常预警分析器（同时支持 jstat 与只读 GC 日志数据）。
 */
public final class GcAnalyzer {

    private GcAnalyzer() {
    }

    public static GcAnalysisSummary summarize(List<GcSamplePoint> samples, String sourceDescription) {
        if (samples == null || samples.isEmpty()) {
            return new GcAnalysisSummary(
                    0,
                    sourceDescription == null ? "" : sourceDescription,
                    -1.0, -1.0, -1.0, -1.0,
                    0L, 0L, 0.0, false,
                    Collections.<String>emptyList());
        }

        GcSamplePoint first = samples.get(0);
        GcSamplePoint latest = samples.get(samples.size() - 1);

        long ygcDelta = Math.max(0L, latest.getYgcCount() - first.getYgcCount());
        long fgcDelta = Math.max(0L, latest.getFgcCount() - first.getFgcCount());
        double avgYgcMs = latest.getYgcCount() > 0
                ? (latest.getYgcTimeSec() * 1000.0) / latest.getYgcCount()
                : -1.0;
        double avgFgcMs = latest.getFgcCount() > 0
                ? (latest.getFgcTimeSec() * 1000.0) / latest.getFgcCount()
                : -1.0;

        double maxPauseMs = 0.0;
        for (int i = 0; i < samples.size(); i++) {
            double p = samples.get(i).getLastEventPauseSec();
            if (p > 0 && p * 1000.0 > maxPauseMs) {
                maxPauseMs = p * 1000.0;
            }
        }

        double throughputPct = -1.0;
        if (samples.size() >= 2) {
            long wallMs = latest.getSampleTimeMs() - first.getSampleTimeMs();
            double gcMsDelta = (latest.getTotalGcTimeSec() - first.getTotalGcTimeSec()) * 1000.0;
            if (wallMs > 200L && gcMsDelta >= 0.0) {
                double ratio = 100.0 - (gcMsDelta * 100.0 / wallMs);
                throughputPct = Math.max(0.0, Math.min(100.0, ratio));
            }
        }

        double oldDelta = (first.getOldPct() >= 0 && latest.getOldPct() >= 0)
                ? (latest.getOldPct() - first.getOldPct())
                : 0.0;

        boolean monotonicRising = isOldMonotonicRising(samples);
        List<String> alerts = new ArrayList<String>();

        if (latest.getOldPct() >= 92.0) {
            alerts.add("老年代/堆占用极高: " + FormatUtils.formatPercent(latest.getOldPct()) + " (>= 92%)");
        } else if (latest.getOldPct() >= 85.0) {
            alerts.add("老年代/堆占用偏高: " + FormatUtils.formatPercent(latest.getOldPct()) + " (>= 85%)");
        }
        if (latest.getMetaspacePct() >= 90.0) {
            alerts.add("Metaspace 使用率过高: " + FormatUtils.formatPercent(latest.getMetaspacePct()));
        }
        if (fgcDelta > 0) {
            alerts.add("观测窗口内新增 " + fgcDelta + " 次 Full GC（累计 " + latest.getFgcCount() + " 次）");
        }
        if (avgFgcMs > 1000.0 || maxPauseMs > 1000.0) {
            alerts.add("存在长耗时 GC 停顿（平均 FGC " + FormatUtils.formatDouble(avgFgcMs, 0)
                    + " ms，最大停顿 " + FormatUtils.formatDouble(maxPauseMs, 0) + " ms）");
        }
        if (throughputPct >= 0 && throughputPct < 95.0) {
            alerts.add("GC 吞吐量偏低: " + FormatUtils.formatPercent(throughputPct) + " (< 95%)");
        }
        if (monotonicRising) {
            alerts.add("老年代占用呈连续上升趋势 (+" + FormatUtils.formatDouble(oldDelta, 1) + "%)，关注内存泄漏风险");
        }

        return new GcAnalysisSummary(
                samples.size(),
                sourceDescription == null ? "" : sourceDescription,
                throughputPct,
                avgYgcMs,
                avgFgcMs,
                maxPauseMs > 0 ? maxPauseMs : -1.0,
                ygcDelta,
                fgcDelta,
                oldDelta,
                monotonicRising,
                alerts);
    }

    private static boolean isOldMonotonicRising(List<GcSamplePoint> samples) {
        if (samples.size() < 4) {
            return false;
        }
        int start = Math.max(0, samples.size() - 6);
        int rises = 0;
        double firstOld = -1;
        double lastOld = -1;
        double prev = -1;
        for (int i = start; i < samples.size(); i++) {
            double cur = samples.get(i).getOldPct();
            if (cur < 0) {
                continue;
            }
            if (firstOld < 0) {
                firstOld = cur;
            }
            if (prev >= 0 && cur > prev) {
                rises++;
            }
            prev = cur;
            lastOld = cur;
        }
        return rises >= 3 && firstOld >= 0 && (lastOld - firstOld) >= 2.0;
    }
}
