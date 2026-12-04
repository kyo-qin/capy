package com.systool.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 单个 Java VM 启动参数合理性评估与具体调优建议模型。
 */
public class VmTuningEvaluation {

    private final JavaProcessInfo process;
    private final long configuredXmsKb;
    private final long configuredXmxKb;
    private final long effectiveXmxKb;
    private final boolean explicitXmx;
    private final long configuredXmnKb;
    private final long metaspaceInitKb;
    private final long maxMetaspaceKb;
    private final long maxDirectMemoryKb;
    private final long xssKb;
    private final String gcCollector;
    private final int parallelGcThreads;
    private final int concGcThreads;
    private final int maxGcPauseMs;
    private final long estimatedOffHeapKb;
    private final long recommendedXmxKb;
    private final long recommendedMaxMetaKb;
    private final String recommendedGc;
    private final int criticalCount;
    private final int warningCount;
    private final int infoCount;
    private final List<VmParamAdviceItem> advices;
    private final String recommendedJvmArgs;

    public VmTuningEvaluation(
            JavaProcessInfo process,
            long configuredXmsKb,
            long configuredXmxKb,
            long effectiveXmxKb,
            boolean explicitXmx,
            long configuredXmnKb,
            long metaspaceInitKb,
            long maxMetaspaceKb,
            long maxDirectMemoryKb,
            long xssKb,
            String gcCollector,
            int parallelGcThreads,
            int concGcThreads,
            int maxGcPauseMs,
            long estimatedOffHeapKb,
            long recommendedXmxKb,
            long recommendedMaxMetaKb,
            String recommendedGc,
            int criticalCount,
            int warningCount,
            int infoCount,
            List<VmParamAdviceItem> advices,
            String recommendedJvmArgs) {
        this.process = process;
        this.configuredXmsKb = configuredXmsKb;
        this.configuredXmxKb = configuredXmxKb;
        this.effectiveXmxKb = effectiveXmxKb;
        this.explicitXmx = explicitXmx;
        this.configuredXmnKb = configuredXmnKb;
        this.metaspaceInitKb = metaspaceInitKb;
        this.maxMetaspaceKb = maxMetaspaceKb;
        this.maxDirectMemoryKb = maxDirectMemoryKb;
        this.xssKb = xssKb;
        this.gcCollector = gcCollector == null ? "" : gcCollector;
        this.parallelGcThreads = parallelGcThreads;
        this.concGcThreads = concGcThreads;
        this.maxGcPauseMs = maxGcPauseMs;
        this.estimatedOffHeapKb = estimatedOffHeapKb;
        this.recommendedXmxKb = recommendedXmxKb;
        this.recommendedMaxMetaKb = recommendedMaxMetaKb;
        this.recommendedGc = recommendedGc == null ? "" : recommendedGc;
        this.criticalCount = criticalCount;
        this.warningCount = warningCount;
        this.infoCount = infoCount;
        this.advices = advices == null
                ? Collections.<VmParamAdviceItem>emptyList()
                : Collections.unmodifiableList(new ArrayList<VmParamAdviceItem>(advices));
        this.recommendedJvmArgs = recommendedJvmArgs == null ? "" : recommendedJvmArgs;
    }

    public JavaProcessInfo getProcess() {
        return process;
    }

    public long getConfiguredXmsKb() {
        return configuredXmsKb;
    }

    public long getConfiguredXmxKb() {
        return configuredXmxKb;
    }

    public long getEffectiveXmxKb() {
        return effectiveXmxKb;
    }

    public boolean isExplicitXmx() {
        return explicitXmx;
    }

    public long getConfiguredXmnKb() {
        return configuredXmnKb;
    }

    public long getMetaspaceInitKb() {
        return metaspaceInitKb;
    }

    public long getMaxMetaspaceKb() {
        return maxMetaspaceKb;
    }

    public long getMaxDirectMemoryKb() {
        return maxDirectMemoryKb;
    }

    public long getXssKb() {
        return xssKb;
    }

    public String getGcCollector() {
        return gcCollector;
    }

    public int getParallelGcThreads() {
        return parallelGcThreads;
    }

    public int getConcGcThreads() {
        return concGcThreads;
    }

    public int getMaxGcPauseMs() {
        return maxGcPauseMs;
    }

    public long getEstimatedOffHeapKb() {
        return estimatedOffHeapKb;
    }

    public long getRecommendedXmxKb() {
        return recommendedXmxKb;
    }

    public long getRecommendedMaxMetaKb() {
        return recommendedMaxMetaKb;
    }

    public String getRecommendedGc() {
        return recommendedGc;
    }

    public int getCriticalCount() {
        return criticalCount;
    }

    public int getWarningCount() {
        return warningCount;
    }

    public int getInfoCount() {
        return infoCount;
    }

    public List<VmParamAdviceItem> getAdvices() {
        return advices;
    }

    public String getRecommendedJvmArgs() {
        return recommendedJvmArgs;
    }

    public String getHealthLabel() {
        if (criticalCount > 0) {
            return "不合理(严重)";
        }
        if (warningCount > 0) {
            return "需调整";
        }
        if (infoCount > 0) {
            return "可优化";
        }
        return "合理";
    }
}
