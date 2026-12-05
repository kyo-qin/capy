package com.capy.ai;

/**
 * 用户对中高危工具指令的审批结果。
 */
public enum ToolApprovalDecision {
    APPROVED("已允许"),
    DENIED("已拒绝"),
    CANCELLED("已取消");

    private final String label;

    ToolApprovalDecision(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
