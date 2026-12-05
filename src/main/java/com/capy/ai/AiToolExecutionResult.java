package com.capy.ai;

/**
 * 本地工具调用执行结果不可变 DTO。
 */
public final class AiToolExecutionResult {

    public enum ExecutionStatus {
        EXECUTED,
        POLICY_BLOCKED,
        USER_DENIED,
        CANCELLED
    }

    private final String toolCallId;
    private final String toolName;
    private final String commandSummary;
    private final boolean allowed;
    private final boolean success;
    private final long durationMs;
    private final String output;
    private final String displayPreview;
    private final ToolRiskLevel riskLevel;
    private final ExecutionStatus executionStatus;

    public AiToolExecutionResult(
            String toolCallId,
            String toolName,
            String commandSummary,
            boolean allowed,
            boolean success,
            long durationMs,
            String output,
            String displayPreview) {
        this(toolCallId, toolName, commandSummary, allowed, success, durationMs, output, displayPreview,
                ToolRiskLevel.LOW, allowed ? ExecutionStatus.EXECUTED : ExecutionStatus.POLICY_BLOCKED);
    }

    public AiToolExecutionResult(
            String toolCallId,
            String toolName,
            String commandSummary,
            boolean allowed,
            boolean success,
            long durationMs,
            String output,
            String displayPreview,
            ToolRiskLevel riskLevel,
            ExecutionStatus executionStatus) {
        this.toolCallId = toolCallId == null ? "" : toolCallId;
        this.toolName = toolName == null ? "" : toolName;
        this.commandSummary = commandSummary == null ? "" : commandSummary;
        this.allowed = allowed;
        this.success = success;
        this.durationMs = Math.max(0L, durationMs);
        this.output = output == null ? "" : output;
        this.displayPreview = displayPreview == null ? "" : displayPreview;
        this.riskLevel = riskLevel == null ? ToolRiskLevel.LOW : riskLevel;
        this.executionStatus = executionStatus == null
                ? (allowed ? ExecutionStatus.EXECUTED : ExecutionStatus.POLICY_BLOCKED)
                : executionStatus;
    }

    public String getToolCallId() {
        return toolCallId;
    }

    public String getToolName() {
        return toolName;
    }

    public String getCommandSummary() {
        return commandSummary;
    }

    public boolean isAllowed() {
        return allowed;
    }

    public boolean isSuccess() {
        return success;
    }

    public long getDurationMs() {
        return durationMs;
    }

    public String getOutput() {
        return output;
    }

    public String getDisplayPreview() {
        return displayPreview;
    }

    public ToolRiskLevel getRiskLevel() {
        return riskLevel;
    }

    public ExecutionStatus getExecutionStatus() {
        return executionStatus;
    }
}
