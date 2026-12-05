package com.capy.ai;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 线程安全的待审批工具调用挂起对象（逐条确认，永不自动记忆免审）。
 */
public final class PendingToolApproval {

    private final String toolCallId;
    private final String toolName;
    private final ToolRiskLevel riskLevel;
    private final String commandSummary;
    private final String reason;
    private final String policyHint;
    private final long createdAtMs;

    private final CountDownLatch latch = new CountDownLatch(1);
    private final AtomicReference<ToolApprovalDecision> decisionRef = new AtomicReference<ToolApprovalDecision>();

    public PendingToolApproval(
            String toolCallId,
            String toolName,
            ToolRiskLevel riskLevel,
            String commandSummary,
            String reason,
            String policyHint) {
        this.toolCallId = toolCallId == null ? "" : toolCallId;
        this.toolName = toolName == null ? "" : toolName;
        this.riskLevel = riskLevel == null ? ToolRiskLevel.HIGH : riskLevel;
        this.commandSummary = commandSummary == null ? "" : commandSummary;
        this.reason = reason == null ? "" : reason;
        this.policyHint = policyHint == null ? "" : policyHint;
        this.createdAtMs = System.currentTimeMillis();
    }

    public String getToolCallId() {
        return toolCallId;
    }

    public String getToolName() {
        return toolName;
    }

    public ToolRiskLevel getRiskLevel() {
        return riskLevel;
    }

    public String getCommandSummary() {
        return commandSummary;
    }

    public String getReason() {
        return reason;
    }

    public String getPolicyHint() {
        return policyHint;
    }

    public long getCreatedAtMs() {
        return createdAtMs;
    }

    public boolean approve() {
        return resolve(ToolApprovalDecision.APPROVED);
    }

    public boolean deny() {
        return resolve(ToolApprovalDecision.DENIED);
    }

    public boolean cancel() {
        return resolve(ToolApprovalDecision.CANCELLED);
    }

    private boolean resolve(ToolApprovalDecision decision) {
        if (decision == null) {
            return false;
        }
        if (decisionRef.compareAndSet(null, decision)) {
            latch.countDown();
            return true;
        }
        return false;
    }

    public ToolApprovalDecision getDecision() {
        return decisionRef.get();
    }

    public boolean isResolved() {
        return decisionRef.get() != null;
    }

    /**
     * 阻塞等待人工审批决策；若线程被中断，则自动视为取消并结束挂起。
     */
    public ToolApprovalDecision awaitDecision() {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            cancel();
        }
        ToolApprovalDecision decided = decisionRef.get();
        return decided == null ? ToolApprovalDecision.CANCELLED : decided;
    }
}
