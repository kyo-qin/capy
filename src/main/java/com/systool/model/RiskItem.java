package com.systool.model;

/**
 * 单条风险诊断项模型。
 */
public class RiskItem {

    /**
     * 风险严重级别（按优先级排序）。
     */
    public enum Severity {
        CRITICAL("严重", 0),
        WARNING("警告", 1),
        INFO("提示", 2),
        SKIPPED("受限跳过", 3);

        private final String label;
        private final int order;

        Severity(String label, int order) {
            this.label = label;
            this.order = order;
        }

        public String getLabel() {
            return label;
        }

        public int getOrder() {
            return order;
        }
    }

    private final Severity severity;
    private final String category;
    private final String title;
    private final String evidence;
    private final String suggestion;
    private final int targetTabIndex;

    public RiskItem(
            Severity severity,
            String category,
            String title,
            String evidence,
            String suggestion,
            int targetTabIndex) {
        this.severity = severity == null ? Severity.INFO : severity;
        this.category = category == null ? "" : category;
        this.title = title == null ? "" : title;
        this.evidence = evidence == null ? "" : evidence;
        this.suggestion = suggestion == null ? "" : suggestion;
        this.targetTabIndex = targetTabIndex;
    }

    public Severity getSeverity() {
        return severity;
    }

    public String getCategory() {
        return category;
    }

    public String getTitle() {
        return title;
    }

    public String getEvidence() {
        return evidence;
    }

    public String getSuggestion() {
        return suggestion;
    }

    public int getTargetTabIndex() {
        return targetTabIndex;
    }
}
