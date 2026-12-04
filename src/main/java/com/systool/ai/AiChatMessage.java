package com.systool.ai;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * OpenAI Chat Completions 多轮会话单条消息不可变 DTO（支持普通文本、assistant tool_calls 与 tool 结果）。
 */
public final class AiChatMessage {

    public enum Role {
        SYSTEM("system"),
        USER("user"),
        ASSISTANT("assistant"),
        TOOL("tool");

        private final String wireValue;

        Role(String wireValue) {
            this.wireValue = wireValue;
        }

        public String getWireValue() {
            return wireValue;
        }
    }

    private final Role role;
    private final String content;
    private final String displayContent;
    private final String reasoningContent;
    private final List<AiToolCall> toolCalls;
    private final String toolCallId;
    private final String toolName;
    private final long timestampMs;

    public AiChatMessage(Role role, String content) {
        this(role, content, content, "", Collections.<AiToolCall>emptyList(), "", "", System.currentTimeMillis());
    }

    public AiChatMessage(
            Role role,
            String content,
            String displayContent,
            String reasoningContent,
            long timestampMs) {
        this(role, content, displayContent, reasoningContent,
                Collections.<AiToolCall>emptyList(), "", "", timestampMs);
    }

    public AiChatMessage(
            Role role,
            String content,
            String displayContent,
            String reasoningContent,
            List<AiToolCall> toolCalls,
            String toolCallId,
            String toolName,
            long timestampMs) {
        this.role = role == null ? Role.USER : role;
        this.content = content == null ? "" : content;
        this.displayContent = (displayContent == null || displayContent.isEmpty())
                ? this.content : displayContent;
        this.reasoningContent = reasoningContent == null ? "" : reasoningContent;
        this.toolCalls = (toolCalls == null || toolCalls.isEmpty())
                ? Collections.<AiToolCall>emptyList()
                : Collections.unmodifiableList(new ArrayList<AiToolCall>(toolCalls));
        this.toolCallId = toolCallId == null ? "" : toolCallId;
        this.toolName = toolName == null ? "" : toolName;
        this.timestampMs = timestampMs > 0L ? timestampMs : System.currentTimeMillis();
    }

    public static AiChatMessage assistantToolCalls(
            String content,
            String reasoningContent,
            List<AiToolCall> toolCalls) {
        return new AiChatMessage(
                Role.ASSISTANT,
                content,
                content,
                reasoningContent,
                toolCalls,
                "",
                "",
                System.currentTimeMillis());
    }

    public static AiChatMessage toolResult(
            String toolCallId,
            String toolName,
            String content,
            String displayContent) {
        return new AiChatMessage(
                Role.TOOL,
                content,
                displayContent,
                "",
                Collections.<AiToolCall>emptyList(),
                toolCallId,
                toolName,
                System.currentTimeMillis());
    }

    public Role getRole() {
        return role;
    }

    public String getContent() {
        return content;
    }

    public String getDisplayContent() {
        return displayContent;
    }

    public String getReasoningContent() {
        return reasoningContent;
    }

    public List<AiToolCall> getToolCalls() {
        return toolCalls;
    }

    public String getToolCallId() {
        return toolCallId;
    }

    public String getToolName() {
        return toolName;
    }

    public long getTimestampMs() {
        return timestampMs;
    }
}
