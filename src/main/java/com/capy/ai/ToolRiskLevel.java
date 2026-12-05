package com.capy.ai;

/**
 * AI 工具命令风险等级。
 */
public enum ToolRiskLevel {
    LOW("只读"),
    MEDIUM("中危"),
    HIGH("高危"),
    DENY("禁止");

    private final String label;

    ToolRiskLevel(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }

    public boolean requiresApproval() {
        return this == MEDIUM || this == HIGH;
    }

    public boolean requiresTypedConfirmation() {
        return this == HIGH;
    }
}
