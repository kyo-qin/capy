package com.systool.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * OS / 容器与 JVM 配置只读体检快照（view 只读降级模式下同样可用）。
 */
public class SystemHealthSnapshot {

    private final long vmRssKb;
    private final long vmSwapKb;
    private final long vmPeakKb;
    private final int fdUsedCount;
    private final long fdSoftLimit;
    private final long fdHardLimit;
    private final int oomScore;
    private final long cgroupMemoryLimitKb;
    private final long configuredXmxKb;
    private final long configuredXmsKb;
    private final boolean hasHeapDumpOnOom;
    private final boolean hasGcLog;
    private final boolean hasGcLogRotation;
    private final boolean hasMaxMetaspaceSize;
    private final String gcLogPath;
    private final List<String> jvmConfigIssues;
    private final String dataSourceNote;

    public SystemHealthSnapshot(
            long vmRssKb,
            long vmSwapKb,
            long vmPeakKb,
            int fdUsedCount,
            long fdSoftLimit,
            long fdHardLimit,
            int oomScore,
            long cgroupMemoryLimitKb,
            long configuredXmxKb,
            long configuredXmsKb,
            boolean hasHeapDumpOnOom,
            boolean hasGcLog,
            boolean hasGcLogRotation,
            boolean hasMaxMetaspaceSize,
            String gcLogPath,
            List<String> jvmConfigIssues,
            String dataSourceNote) {
        this.vmRssKb = vmRssKb;
        this.vmSwapKb = vmSwapKb;
        this.vmPeakKb = vmPeakKb;
        this.fdUsedCount = fdUsedCount;
        this.fdSoftLimit = fdSoftLimit;
        this.fdHardLimit = fdHardLimit;
        this.oomScore = oomScore;
        this.cgroupMemoryLimitKb = cgroupMemoryLimitKb;
        this.configuredXmxKb = configuredXmxKb;
        this.configuredXmsKb = configuredXmsKb;
        this.hasHeapDumpOnOom = hasHeapDumpOnOom;
        this.hasGcLog = hasGcLog;
        this.hasGcLogRotation = hasGcLogRotation;
        this.hasMaxMetaspaceSize = hasMaxMetaspaceSize;
        this.gcLogPath = gcLogPath == null ? "" : gcLogPath;
        this.jvmConfigIssues = jvmConfigIssues == null
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(jvmConfigIssues));
        this.dataSourceNote = dataSourceNote == null ? "" : dataSourceNote;
    }

    public long getVmRssKb() {
        return vmRssKb;
    }

    public long getVmSwapKb() {
        return vmSwapKb;
    }

    public long getVmPeakKb() {
        return vmPeakKb;
    }

    public int getFdUsedCount() {
        return fdUsedCount;
    }

    public long getFdSoftLimit() {
        return fdSoftLimit;
    }

    public long getFdHardLimit() {
        return fdHardLimit;
    }

    public int getOomScore() {
        return oomScore;
    }

    public long getCgroupMemoryLimitKb() {
        return cgroupMemoryLimitKb;
    }

    public long getConfiguredXmxKb() {
        return configuredXmxKb;
    }

    public long getConfiguredXmsKb() {
        return configuredXmsKb;
    }

    public boolean isHasHeapDumpOnOom() {
        return hasHeapDumpOnOom;
    }

    public boolean isHasGcLog() {
        return hasGcLog;
    }

    public boolean isHasGcLogRotation() {
        return hasGcLogRotation;
    }

    public boolean isHasMaxMetaspaceSize() {
        return hasMaxMetaspaceSize;
    }

    public String getGcLogPath() {
        return gcLogPath;
    }

    public List<String> getJvmConfigIssues() {
        return jvmConfigIssues;
    }

    public String getDataSourceNote() {
        return dataSourceNote;
    }
}
