package com.systool.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 一键 VM 巡检与风险诊断总结果模型。
 */
public class RiskDiagnosisResult {

    private final long scanTimeMs;
    private final long durationMs;
    private final boolean readOnlyMode;
    private final int criticalCount;
    private final int warningCount;
    private final int infoCount;
    private final int skippedCount;
    private final int healthScore;
    private final List<RiskItem> items;
    private final List<String> checkedDimensions;

    public RiskDiagnosisResult(
            long scanTimeMs,
            long durationMs,
            boolean readOnlyMode,
            int criticalCount,
            int warningCount,
            int infoCount,
            int skippedCount,
            int healthScore,
            List<RiskItem> items,
            List<String> checkedDimensions) {
        this.scanTimeMs = scanTimeMs;
        this.durationMs = durationMs;
        this.readOnlyMode = readOnlyMode;
        this.criticalCount = criticalCount;
        this.warningCount = warningCount;
        this.infoCount = infoCount;
        this.skippedCount = skippedCount;
        this.healthScore = healthScore;
        this.items = items == null
                ? Collections.<RiskItem>emptyList()
                : Collections.unmodifiableList(new ArrayList<RiskItem>(items));
        this.checkedDimensions = checkedDimensions == null
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(checkedDimensions));
    }

    public long getScanTimeMs() {
        return scanTimeMs;
    }

    public long getDurationMs() {
        return durationMs;
    }

    public boolean isReadOnlyMode() {
        return readOnlyMode;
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

    public int getSkippedCount() {
        return skippedCount;
    }

    public int getHealthScore() {
        return healthScore;
    }

    public List<RiskItem> getItems() {
        return items;
    }

    public List<String> getCheckedDimensions() {
        return checkedDimensions;
    }

    public String getHealthLevelLabel() {
        if (criticalCount > 0) {
            return "高危";
        }
        if (warningCount > 0) {
            return "亚健康";
        }
        if (skippedCount > 0) {
            return "部分受限";
        }
        return "健康";
    }
}
