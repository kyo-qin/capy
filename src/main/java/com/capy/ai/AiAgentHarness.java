package com.capy.ai;

import com.capy.config.AiConfig;

import java.io.IOException;
import java.util.List;

/**
 * 轻量级 OpenAI Function Calling ReAct 编排器（限制最大工具轮次，防止死循环）。
 */
public class AiAgentHarness {

    public static final int MAX_TOOL_ROUNDS = 6;
    private static final int MAX_CONTEXT_CHARS = 32000;

    private final OpenAiChatStreamClient aiClient;
    private final LocalReadOnlyToolHarness toolHarness;

    public AiAgentHarness(OpenAiChatStreamClient aiClient, LocalReadOnlyToolHarness toolHarness) {
        this.aiClient = aiClient == null ? new OpenAiChatStreamClient() : aiClient;
        this.toolHarness = toolHarness;
    }

    /**
     * 执行一轮用户输入对应的模型交互（兼容旧版 boolean 开关重载）。
     */
    public void runTurn(
            AiConfig aiConfig,
            AiDiagnosisSession session,
            boolean toolsEnabled,
            OpenAiChatStreamClient.StreamHandle handle) throws IOException {
        runTurn(aiConfig, session,
                toolsEnabled ? AiToolMode.READ_ONLY : AiToolMode.DISABLED,
                handle);
    }

    /**
     * 执行一轮用户输入对应的模型交互（含最多 MAX_TOOL_ROUNDS 次工具调用与中高危指令人工审批挂起）。
     */
    public void runTurn(
            AiConfig aiConfig,
            final AiDiagnosisSession session,
            AiToolMode toolMode,
            OpenAiChatStreamClient.StreamHandle handle) throws IOException {
        if (session == null) {
            return;
        }
        final AiToolMode effectiveMode = toolMode == null ? AiToolMode.READ_ONLY : toolMode;
        final OpenAiChatStreamClient.StreamHandle effectiveHandle = handle == null
                ? new OpenAiChatStreamClient.StreamHandle() : handle;

        for (int round = 0; round <= MAX_TOOL_ROUNDS; round++) {
            if (effectiveHandle.isCancelled()) {
                session.markCancelled();
                return;
            }

            final boolean allowToolsThisRound = effectiveMode.isToolsEnabled()
                    && toolHarness != null
                    && round < MAX_TOOL_ROUNDS;
            final String toolsJson = allowToolsThisRound ? toolHarness.buildToolsSchemaJson(effectiveMode) : null;
            final OpenAiChatStreamClient.ToolCallAccumulator accumulator =
                    new OpenAiChatStreamClient.ToolCallAccumulator();
            final boolean[] streamCompletedNormally = new boolean[]{false};

            List<AiChatMessage> reqMessages = session.buildRequestMessages(MAX_CONTEXT_CHARS);
            aiClient.streamChat(
                    aiConfig,
                    reqMessages,
                    toolsJson,
                    effectiveHandle,
                    new OpenAiChatStreamClient.StreamListener() {
                        @Override
                        public void onDelta(OpenAiChatStreamClient.StreamDelta delta) {
                            if (!delta.getReasoningContent().isEmpty()) {
                                session.appendReasoningDelta(delta.getReasoningContent());
                            }
                            if (!delta.getContent().isEmpty()) {
                                session.appendContentDelta(delta.getContent());
                            }
                            if (!delta.getToolCallDeltas().isEmpty()) {
                                accumulator.acceptAll(delta.getToolCallDeltas());
                            }
                        }

                        @Override
                        public void onComplete() {
                            streamCompletedNormally[0] = true;
                        }
                    });

            if (effectiveHandle.isCancelled()) {
                session.markCancelled();
                return;
            }

            List<AiToolCall> toolCalls = accumulator.build();
            if (toolCalls.isEmpty() || !allowToolsThisRound) {
                if (streamCompletedNormally[0]
                        || session.snapshot().getStatus() == AiDiagnosisSession.Status.STREAMING) {
                    session.markCompleted();
                }
                return;
            }

            session.commitAssistantToolCalls(toolCalls);
            LocalReadOnlyToolHarness.ToolApprovalCallback approvalCallback =
                    new LocalReadOnlyToolHarness.ToolApprovalCallback() {
                        @Override
                        public ToolApprovalDecision requestApproval(final PendingToolApproval approval) {
                            if (effectiveHandle.isCancelled()) {
                                approval.cancel();
                                return ToolApprovalDecision.CANCELLED;
                            }
                            session.beginToolApproval(approval);
                            effectiveHandle.bindCancelHook(new Runnable() {
                                @Override
                                public void run() {
                                    approval.cancel();
                                }
                            });
                            try {
                                return approval.awaitDecision();
                            } finally {
                                effectiveHandle.clearCancelHook();
                                session.finishToolApproval(approval, "正在执行已确认的运维指令");
                            }
                        }
                    };

            for (int i = 0; i < toolCalls.size(); i++) {
                if (effectiveHandle.isCancelled()) {
                    session.markCancelled();
                    return;
                }
                AiToolCall tc = toolCalls.get(i);
                String actionHint = "run_ops_cmd".equals(tc.getName())
                        ? "正在校验运维指令安全策略"
                        : "正在执行只读工具: " + tc.getName();
                session.updateStatusMessage(actionHint);
                AiToolExecutionResult result = toolHarness.execute(
                        tc, effectiveMode, session.getSequenceNo(), approvalCallback, effectiveHandle);
                if (effectiveHandle.isCancelled()
                        || result.getExecutionStatus() == AiToolExecutionResult.ExecutionStatus.CANCELLED) {
                    session.markCancelled();
                    return;
                }
                session.appendToolResult(result);
            }
            session.updateStatusMessage("已获取工具输出，AI 继续分析中");
        }
    }
}
