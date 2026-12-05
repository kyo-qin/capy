package com.capy.ai;

/**
 * AI 工具权限三档模式：默认仅只读，可切换为只读+审批运维或完全关闭。
 */
public enum AiToolMode {
    READ_ONLY("只读", "工具:只读"),
    READ_AND_APPROVE_OPS("只读+审批运维", "工具:只读+审批"),
    DISABLED("关闭", "工具:关");

    private final String label;
    private final String badgeText;

    AiToolMode(String label, String badgeText) {
        this.label = label;
        this.badgeText = badgeText;
    }

    public String getLabel() {
        return label;
    }

    public String getBadgeText() {
        return badgeText;
    }

    public boolean isToolsEnabled() {
        return this != DISABLED;
    }

    public boolean isOpsApprovalEnabled() {
        return this == READ_AND_APPROVE_OPS;
    }

    public AiToolMode next() {
        if (this == READ_ONLY) {
            return READ_AND_APPROVE_OPS;
        }
        if (this == READ_AND_APPROVE_OPS) {
            return DISABLED;
        }
        return READ_ONLY;
    }
}
