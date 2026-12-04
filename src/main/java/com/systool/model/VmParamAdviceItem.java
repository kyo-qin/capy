package com.systool.model;

/**
 * 单条 JVM 启动参数或整机容量调优建议模型。
 */
public class VmParamAdviceItem {

    private final RiskItem.Severity severity;
    private final String category;
    private final String currentSetting;
    private final String recommendedSetting;
    private final String reason;

    public VmParamAdviceItem(
            RiskItem.Severity severity,
            String category,
            String currentSetting,
            String recommendedSetting,
            String reason) {
        this.severity = severity == null ? RiskItem.Severity.INFO : severity;
        this.category = category == null ? "" : category;
        this.currentSetting = currentSetting == null ? "" : currentSetting;
        this.recommendedSetting = recommendedSetting == null ? "" : recommendedSetting;
        this.reason = reason == null ? "" : reason;
    }

    public RiskItem.Severity getSeverity() {
        return severity;
    }

    public String getCategory() {
        return category;
    }

    public String getCurrentSetting() {
        return currentSetting;
    }

    public String getRecommendedSetting() {
        return recommendedSetting;
    }

    public String getReason() {
        return reason;
    }
}
