package com.systool.model;

/**
 * 单次 GC 采样点模型（兼容 jstat 与 view 只读 GC 日志解析降级）。
 */
public class GcSamplePoint {

    private final long sampleTimeMs;
    private final String sourceType;
    private final double s0Pct;
    private final double s1Pct;
    private final double edenPct;
    private final double oldPct;
    private final double metaspacePct;
    private final double ccsPct;
    private final double edenCapKb;
    private final double edenUsedKb;
    private final double oldCapKb;
    private final double oldUsedKb;
    private final double metaCapKb;
    private final double metaUsedKb;
    private final long ygcCount;
    private final double ygcTimeSec;
    private final long fgcCount;
    private final double fgcTimeSec;
    private final long cgcCount;
    private final double cgcTimeSec;
    private final double totalGcTimeSec;
    private final double lastEventPauseSec;

    public GcSamplePoint(
            long sampleTimeMs,
            String sourceType,
            double s0Pct,
            double s1Pct,
            double edenPct,
            double oldPct,
            double metaspacePct,
            double ccsPct,
            double edenCapKb,
            double edenUsedKb,
            double oldCapKb,
            double oldUsedKb,
            double metaCapKb,
            double metaUsedKb,
            long ygcCount,
            double ygcTimeSec,
            long fgcCount,
            double fgcTimeSec,
            long cgcCount,
            double cgcTimeSec,
            double totalGcTimeSec,
            double lastEventPauseSec) {
        this.sampleTimeMs = sampleTimeMs;
        this.sourceType = sourceType == null ? "jstat" : sourceType;
        this.s0Pct = s0Pct;
        this.s1Pct = s1Pct;
        this.edenPct = edenPct;
        this.oldPct = oldPct;
        this.metaspacePct = metaspacePct;
        this.ccsPct = ccsPct;
        this.edenCapKb = edenCapKb;
        this.edenUsedKb = edenUsedKb;
        this.oldCapKb = oldCapKb;
        this.oldUsedKb = oldUsedKb;
        this.metaCapKb = metaCapKb;
        this.metaUsedKb = metaUsedKb;
        this.ygcCount = ygcCount;
        this.ygcTimeSec = ygcTimeSec;
        this.fgcCount = fgcCount;
        this.fgcTimeSec = fgcTimeSec;
        this.cgcCount = cgcCount;
        this.cgcTimeSec = cgcTimeSec;
        this.totalGcTimeSec = totalGcTimeSec;
        this.lastEventPauseSec = lastEventPauseSec;
    }

    public long getSampleTimeMs() {
        return sampleTimeMs;
    }

    public String getSourceType() {
        return sourceType;
    }

    public double getS0Pct() {
        return s0Pct;
    }

    public double getS1Pct() {
        return s1Pct;
    }

    public double getEdenPct() {
        return edenPct;
    }

    public double getOldPct() {
        return oldPct;
    }

    public double getMetaspacePct() {
        return metaspacePct;
    }

    public double getCcsPct() {
        return ccsPct;
    }

    public double getEdenCapKb() {
        return edenCapKb;
    }

    public double getEdenUsedKb() {
        return edenUsedKb;
    }

    public double getOldCapKb() {
        return oldCapKb;
    }

    public double getOldUsedKb() {
        return oldUsedKb;
    }

    public double getMetaCapKb() {
        return metaCapKb;
    }

    public double getMetaUsedKb() {
        return metaUsedKb;
    }

    public long getYgcCount() {
        return ygcCount;
    }

    public double getYgcTimeSec() {
        return ygcTimeSec;
    }

    public long getFgcCount() {
        return fgcCount;
    }

    public double getFgcTimeSec() {
        return fgcTimeSec;
    }

    public long getCgcCount() {
        return cgcCount;
    }

    public double getCgcTimeSec() {
        return cgcTimeSec;
    }

    public double getTotalGcTimeSec() {
        return totalGcTimeSec;
    }

    public double getLastEventPauseSec() {
        return lastEventPauseSec;
    }
}
