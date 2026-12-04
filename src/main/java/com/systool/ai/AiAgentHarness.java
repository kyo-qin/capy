package com.systool.ai;

import com.systool.config.AiConfig;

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
     * 执行一轮用户输入对应的模型交互（含最多 MAX_TOOL_ROUNDS 次只读工具自动调用与最终流式回复）。
     */
    public void runTurn(
            AiConfig aiConfig,
            AiDiagnosisSession session,
            boolean toolsEnabled,
            OpenAiChatStreamClient.StreamHandle handle) throws IOException {
        if (session == null) {
            return;
        }
        OpenAiChatStreamClient.StreamHandle effectiveHandle = handle == null
                ? new OpenAiChatStreamClient.StreamHandle() : handle;

        for (int round = 0; round <= MAX_TOOL_ROUNDS; round++) {
            if (effectiveHandle.isCancelled()) {
                session.markCancelled();
                return;
            }

            final boolean allowToolsThisRound = toolsEnabled && toolHarness != null && round < MAX_TOOL_ROUNDS;
            final String toolsJson = allowToolsThisRound ? toolHarness.buildToolsSchemaJson() : null;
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
                if (streamCompletedNormally[0] || session.snapshot().getStatus() == AiDiagnosisSession.Status.STREAMING) {
                    session.markCompleted();
                }
                return;
            }

            session.commitAssistantToolCalls(toolCalls);
            for (int i = 0; i < toolCalls.size(); i++) {
                if (effectiveHandle.isCancelled()) {
                    session.markCancelled();
                    return;
                }
                AiToolCall tc = toolCalls.get(i);
                session.updateStatusMessage("正在执行只读工具: " + tc.getName());
                AiToolExecutionResult result = toolHarness.execute(tc);
                session.appendToolResult(result);
            }
            session.updateStatusMessage("已获取工具输出，AI 继续分析中");
        }
    }
}
