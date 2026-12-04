package com.systool.model;

/**
 * 宿主机系统资源与容器有效资源上限只读快照模型。
 */
public class HostResourceSnapshot {

    private final long totalPhysicalMemKb;
    private final long effectiveMemLimitKb;
    private final long availableMemKb;
    private final long totalSwapKb;
    private final long usedSwapKb;
    private final int physicalCpuCores;
    private final int effectiveCpuCores;
    private final double loadAverage1m;
    private final String dataSourceNote;

    public HostResourceSnapshot(
            long totalPhysicalMemKb,
            long effectiveMemLimitKb,
            long availableMemKb,
            long totalSwapKb,
            long usedSwapKb,
            int physicalCpuCores,
            int effectiveCpuCores,
            double loadAverage1m,
            String dataSourceNote) {
        this.totalPhysicalMemKb = totalPhysicalMemKb;
        this.effectiveMemLimitKb = effectiveMemLimitKb > 0 ? effectiveMemLimitKb : totalPhysicalMemKb;
        this.availableMemKb = availableMemKb;
        this.totalSwapKb = totalSwapKb;
        this.usedSwapKb = usedSwapKb;
        this.physicalCpuCores = physicalCpuCores;
        this.effectiveCpuCores = effectiveCpuCores > 0 ? effectiveCpuCores : physicalCpuCores;
        this.loadAverage1m = loadAverage1m;
        this.dataSourceNote = dataSourceNote == null ? "" : dataSourceNote;
    }

    public long getTotalPhysicalMemKb() {
        return totalPhysicalMemKb;
    }

    public long getEffectiveMemLimitKb() {
        return effectiveMemLimitKb;
    }

    public long getAvailableMemKb() {
        return availableMemKb;
    }

    public long getTotalSwapKb() {
        return totalSwapKb;
    }

    public long getUsedSwapKb() {
        return usedSwapKb;
    }

    public int getPhysicalCpuCores() {
        return physicalCpuCores;
    }

    public int getEffectiveCpuCores() {
        return effectiveCpuCores;
    }

    public double getLoadAverage1m() {
        return loadAverage1m;
    }

    public String getDataSourceNote() {
        return dataSourceNote;
    }
}
