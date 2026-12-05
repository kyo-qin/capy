package com.capy.ai;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * AI 诊断与自由多轮对话会话状态（线程安全，支持历史多轮归档、工具调用追踪与上下文裁剪）。
 */
public class AiDiagnosisSession {

    public enum Mode {
        DIAGNOSIS("AI 辅助诊断"),
        FREE_CHAT("AI 多轮对话");

        private final String label;

        Mode(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }
    }

    public enum Status {
        IDLE("就绪"),
        COLLECTING("采集中"),
        STREAMING("流式输出中"),
        AWAITING_APPROVAL("待用户确认"),
        COMPLETED("已完成"),
        FAILED("失败"),
        CANCELLED("已停止");

        private final String label;

        Status(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }
    }

    /**
     * 不可变只读快照，供 TUI 渲染单帧时一次性获取一致状态。
     */
    public static final class Snapshot {
        private final int sequenceNo;
        private final Mode mode;
        private final int targetPid;
        private final String targetAppName;
        private final String model;
        private final String endpointUrl;
        private final long createdAtMs;
        private final long startedAtMs;
        private final long finishedAtMs;
        private final long lastActiveAtMs;
        private final Status status;
        private final String statusMessage;
        private final List<String> collectedDimensions;
        private final int promptChars;
        private final int turnCount;
        private final String title;
        private final String lastPreview;
        private final List<AiChatMessage> history;
        private final String fullText;
        private final String errorMessage;
        private final PendingToolApproval pendingApproval;

        public Snapshot(
                Mode mode,
                int targetPid,
                String targetAppName,
                String model,
                String endpointUrl,
                long startedAtMs,
                long finishedAtMs,
                Status status,
                String statusMessage,
                List<String> collectedDimensions,
                int promptChars,
                int turnCount,
                List<AiChatMessage> history,
                String fullText,
                String errorMessage) {
            this(0, mode, targetPid, targetAppName, model, endpointUrl,
                    startedAtMs, startedAtMs, finishedAtMs,
                    finishedAtMs > 0L ? finishedAtMs : startedAtMs,
                    status, statusMessage, collectedDimensions, promptChars, turnCount,
                    "", "", history, fullText, errorMessage, null);
        }

        public Snapshot(
                int sequenceNo,
                Mode mode,
                int targetPid,
                String targetAppName,
                String model,
                String endpointUrl,
                long createdAtMs,
                long startedAtMs,
                long finishedAtMs,
                long lastActiveAtMs,
                Status status,
                String statusMessage,
                List<String> collectedDimensions,
                int promptChars,
                int turnCount,
                String title,
                String lastPreview,
                List<AiChatMessage> history,
                String fullText,
                String errorMessage) {
            this(sequenceNo, mode, targetPid, targetAppName, model, endpointUrl,
                    createdAtMs, startedAtMs, finishedAtMs, lastActiveAtMs,
                    status, statusMessage, collectedDimensions, promptChars, turnCount,
                    title, lastPreview, history, fullText, errorMessage, null);
        }

        public Snapshot(
                int sequenceNo,
                Mode mode,
                int targetPid,
                String targetAppName,
                String model,
                String endpointUrl,
                long createdAtMs,
                long startedAtMs,
                long finishedAtMs,
                long lastActiveAtMs,
                Status status,
                String statusMessage,
                List<String> collectedDimensions,
                int promptChars,
                int turnCount,
                String title,
                String lastPreview,
                List<AiChatMessage> history,
                String fullText,
                String errorMessage,
                PendingToolApproval pendingApproval) {
            this.sequenceNo = sequenceNo;
            this.mode = mode == null ? Mode.DIAGNOSIS : mode;
            this.targetPid = targetPid;
            this.targetAppName = targetAppName;
            this.model = model;
            this.endpointUrl = endpointUrl;
            this.createdAtMs = createdAtMs;
            this.startedAtMs = startedAtMs;
            this.finishedAtMs = finishedAtMs;
            this.lastActiveAtMs = lastActiveAtMs;
            this.status = status;
            this.statusMessage = statusMessage;
            this.collectedDimensions = collectedDimensions;
            this.promptChars = promptChars;
            this.turnCount = turnCount;
            this.title = title == null ? "" : title;
            this.lastPreview = lastPreview == null ? "" : lastPreview;
            this.history = history == null
                    ? Collections.<AiChatMessage>emptyList()
                    : Collections.unmodifiableList(new ArrayList<AiChatMessage>(history));
            this.fullText = fullText;
            this.errorMessage = errorMessage;
            this.pendingApproval = pendingApproval;
        }

        public int getSequenceNo() {
            return sequenceNo;
        }

        public Mode getMode() {
            return mode;
        }

        public int getTargetPid() {
            return targetPid;
        }

        public String getTargetAppName() {
            return targetAppName;
        }

        public String getModel() {
            return model;
        }

        public String getEndpointUrl() {
            return endpointUrl;
        }

        public long getCreatedAtMs() {
            return createdAtMs;
        }

        public long getStartedAtMs() {
            return startedAtMs;
        }

        public long getFinishedAtMs() {
            return finishedAtMs;
        }

        public long getLastActiveAtMs() {
            return lastActiveAtMs;
        }

        public Status getStatus() {
            return status;
        }

        public String getStatusMessage() {
            return statusMessage;
        }

        public List<String> getCollectedDimensions() {
            return collectedDimensions;
        }

        public int getPromptChars() {
            return promptChars;
        }

        public int getTurnCount() {
            return turnCount;
        }

        public String getTitle() {
            return title;
        }

        public String getDisplayTitle() {
            return title.isEmpty() ? "新会话" : title;
        }

        public String getLastPreview() {
            return lastPreview;
        }

        public List<AiChatMessage> getHistory() {
            return history;
        }

        public String getFullText() {
            return fullText;
        }

        public int getCharCount() {
            return fullText.length();
        }

        public String getErrorMessage() {
            return errorMessage;
        }

        public PendingToolApproval getPendingApproval() {
            return pendingApproval;
        }

        public long getElapsedMs() {
            long end = finishedAtMs > 0L ? finishedAtMs : System.currentTimeMillis();
            return Math.max(0L, end - startedAtMs);
        }

        public boolean isActive() {
            return status == Status.COLLECTING
                    || status == Status.STREAMING
                    || status == Status.AWAITING_APPROVAL;
        }

        public boolean isEmptyConversation() {
            return turnCount == 0 && fullText.isEmpty() && !isActive();
        }
    }

    private static final AtomicInteger NEXT_SEQUENCE = new AtomicInteger(1);

    private final int sequenceNo;
    private final Mode mode;
    private final int targetPid;
    private final String targetAppName;
    private final String model;
    private final String endpointUrl;
    private final long createdAtMs;
    private String systemPrompt;

    private long startedAtMs;
    private long finishedAtMs = 0L;
    private long lastActiveAtMs;
    private Status status;
    private String statusMessage;
    private List<String> collectedDimensions = Collections.emptyList();
    private int promptChars = 0;
    private String title = "";
    private String draftInput = "";
    private String errorMessage = "";
    private PendingToolApproval pendingApproval = null;

    private final List<AiChatMessage> history = new ArrayList<AiChatMessage>();
    private final StringBuilder currentReasoningBuffer = new StringBuilder();
    private final StringBuilder currentContentBuffer = new StringBuilder();

    public AiDiagnosisSession(
            int targetPid,
            String targetAppName,
            String model,
            String endpointUrl,
            Status initialStatus,
            String initialMessage) {
        this.sequenceNo = NEXT_SEQUENCE.getAndIncrement();
        this.mode = Mode.DIAGNOSIS;
        this.targetPid = targetPid;
        this.targetAppName = targetAppName == null ? "" : targetAppName;
        this.model = model == null ? "" : model;
        this.endpointUrl = endpointUrl == null ? "" : endpointUrl;
        this.systemPrompt = AiDiagnosticContextBuilder.buildSystemPrompt();
        long now = System.currentTimeMillis();
        this.createdAtMs = now;
        this.startedAtMs = now;
        this.lastActiveAtMs = now;
        this.status = initialStatus == null ? Status.COLLECTING : initialStatus;
        this.statusMessage = initialMessage == null ? "" : initialMessage;
    }

    public AiDiagnosisSession(
            Mode mode,
            String model,
            String endpointUrl,
            String systemPrompt) {
        this.sequenceNo = NEXT_SEQUENCE.getAndIncrement();
        this.mode = mode == null ? Mode.FREE_CHAT : mode;
        this.targetPid = -1;
        this.targetAppName = this.mode == Mode.FREE_CHAT ? "通用多轮咨询" : "";
        this.model = model == null ? "" : model;
        this.endpointUrl = endpointUrl == null ? "" : endpointUrl;
        this.systemPrompt = (systemPrompt == null || systemPrompt.trim().isEmpty())
                ? AiDiagnosticContextBuilder.buildFreeChatSystemPrompt()
                : systemPrompt;
        long now = System.currentTimeMillis();
        this.createdAtMs = now;
        this.startedAtMs = now;
        this.lastActiveAtMs = now;
        this.status = Status.IDLE;
        this.statusMessage = "输入问题后按 Enter 发送";
    }

    public int getSequenceNo() {
        return sequenceNo;
    }

    public synchronized String getDraftInput() {
        return draftInput;
    }

    public synchronized void setDraftInput(String draftInput) {
        this.draftInput = draftInput == null ? "" : draftInput;
    }

    public synchronized boolean isEmptyConversation() {
        return history.isEmpty()
                && currentReasoningBuffer.length() == 0
                && currentContentBuffer.length() == 0
                && status != Status.COLLECTING
                && status != Status.STREAMING
                && status != Status.AWAITING_APPROVAL;
    }

    public synchronized void beginToolApproval(PendingToolApproval approval) {
        if (approval == null || status == Status.CANCELLED) {
            return;
        }
        this.pendingApproval = approval;
        this.status = Status.AWAITING_APPROVAL;
        this.statusMessage = "等待用户确认" + approval.getRiskLevel().getLabel() + "运维指令";
    }

    public synchronized void finishToolApproval(PendingToolApproval approval, String nextStatusMessage) {
        if (this.pendingApproval == approval) {
            this.pendingApproval = null;
        }
        if (status == Status.AWAITING_APPROVAL) {
            this.status = Status.STREAMING;
            if (nextStatusMessage != null && !nextStatusMessage.isEmpty()) {
                this.statusMessage = nextStatusMessage;
            }
        }
    }

    public synchronized PendingToolApproval getPendingApproval() {
        return pendingApproval;
    }

    public synchronized void setSystemPrompt(String systemPrompt) {
        if (systemPrompt != null && !systemPrompt.trim().isEmpty()) {
            this.systemPrompt = systemPrompt;
        }
    }

    public synchronized void updateStatusMessage(String statusMsg) {
        if (statusMsg != null && status != Status.CANCELLED && status != Status.COMPLETED && status != Status.FAILED) {
            this.statusMessage = statusMsg;
        }
    }

    public synchronized void markStreaming(String statusMsg, List<String> dims, int promptChars) {
        if (status == Status.CANCELLED) {
            return;
        }
        this.status = Status.STREAMING;
        this.statusMessage = statusMsg == null ? "" : statusMsg;
        if (dims != null) {
            this.collectedDimensions = Collections.unmodifiableList(new ArrayList<String>(dims));
        }
        this.promptChars = promptChars;
    }

    /**
     * 记录诊断模式首轮完整非堆上下文（界面显示摘要，后续多轮追问发送完整运行态上下文）。
     */
    public synchronized void recordDiagnosisInitialUserTurn(String fullPrompt, String displaySummary) {
        if (fullPrompt == null || fullPrompt.trim().isEmpty()) {
            return;
        }
        if (history.isEmpty()) {
            history.add(new AiChatMessage(
                    AiChatMessage.Role.USER,
                    fullPrompt,
                    displaySummary,
                    "",
                    System.currentTimeMillis()));
        }
    }

    /**
     * 开始一轮新的用户提问。
     */
    public synchronized void beginUserTurn(String userText, String statusMsg) {
        if (userText == null || userText.trim().isEmpty()) {
            return;
        }
        archiveCurrentAssistantIfPresent();
        long now = System.currentTimeMillis();
        this.startedAtMs = now;
        this.lastActiveAtMs = now;
        this.finishedAtMs = 0L;
        this.errorMessage = "";
        this.status = Status.STREAMING;
        this.statusMessage = statusMsg == null ? "正在接收 AI 流式回复" : statusMsg;
        String trimmed = userText.trim();
        if (this.title.isEmpty()) {
            this.title = deriveSessionTitle(trimmed);
        }
        this.history.add(new AiChatMessage(AiChatMessage.Role.USER, trimmed));
        this.promptChars = computeTotalRequestCharsLocked();
    }

    /**
     * 准备重试最近一轮用户提问（清除该轮之后产生的工具消息与失败/部分回复，避免重复提问）。
     */
    public synchronized String prepareRetryLastUserTurn(String statusMsg) {
        if (history.isEmpty()) {
            return "";
        }
        currentReasoningBuffer.setLength(0);
        currentContentBuffer.setLength(0);
        int lastUserIdx = -1;
        for (int i = history.size() - 1; i >= 0; i--) {
            if (history.get(i).getRole() == AiChatMessage.Role.USER) {
                lastUserIdx = i;
                break;
            }
        }
        if (lastUserIdx < 0) {
            return "";
        }
        while (history.size() > lastUserIdx + 1) {
            history.remove(history.size() - 1);
        }
        long now = System.currentTimeMillis();
        this.startedAtMs = now;
        this.lastActiveAtMs = now;
        this.finishedAtMs = 0L;
        this.errorMessage = "";
        this.status = Status.STREAMING;
        this.statusMessage = statusMsg == null ? "正在重试最后一次提问" : statusMsg;
        this.promptChars = computeTotalRequestCharsLocked();
        return history.get(lastUserIdx).getContent();
    }

    public synchronized String getLastUserMessage() {
        for (int i = history.size() - 1; i >= 0; i--) {
            if (history.get(i).getRole() == AiChatMessage.Role.USER) {
                return history.get(i).getContent();
            }
        }
        return "";
    }

    public synchronized void appendReasoningDelta(String delta) {
        if (delta == null || delta.isEmpty() || status == Status.CANCELLED) {
            return;
        }
        currentReasoningBuffer.append(delta);
    }

    public synchronized void appendContentDelta(String delta) {
        if (delta == null || delta.isEmpty() || status == Status.CANCELLED) {
            return;
        }
        currentContentBuffer.append(delta);
    }

    /**
     * 归档当前轮模型发出的 tool_calls 请求，准备承接工具执行结果。
     */
    public synchronized void commitAssistantToolCalls(List<AiToolCall> toolCalls) {
        if (toolCalls == null || toolCalls.isEmpty() || status == Status.CANCELLED) {
            return;
        }
        history.add(AiChatMessage.assistantToolCalls(
                currentContentBuffer.toString(),
                currentReasoningBuffer.toString(),
                toolCalls));
        currentReasoningBuffer.setLength(0);
        currentContentBuffer.setLength(0);
    }

    /**
     * 记录单个工具的执行输出（同时追加给模型与终端可视化预览）。
     */
    public synchronized void appendToolResult(AiToolExecutionResult result) {
        if (result == null || status == Status.CANCELLED) {
            return;
        }
        String display;
        AiToolExecutionResult.ExecutionStatus execStatus = result.getExecutionStatus();
        if (execStatus == AiToolExecutionResult.ExecutionStatus.USER_DENIED) {
            display = "[已拒绝][" + result.getRiskLevel().getLabel() + "] "
                    + result.getCommandSummary() + " -> 用户拒绝执行";
        } else if (execStatus == AiToolExecutionResult.ExecutionStatus.CANCELLED) {
            display = "[已取消] " + result.getCommandSummary();
        } else if (!result.isAllowed()) {
            display = "[已拦截] " + result.getCommandSummary() + " -> " + result.getOutput();
        } else if ("run_ops_cmd".equals(result.getToolName())) {
            display = "[运维工具][" + result.getRiskLevel().getLabel() + "] "
                    + result.getCommandSummary()
                    + " (" + result.getDurationMs() + "ms)\n"
                    + result.getDisplayPreview();
        } else {
            display = "[工具] " + result.getCommandSummary()
                    + " (" + result.getDurationMs() + "ms)\n"
                    + result.getDisplayPreview();
        }
        history.add(AiChatMessage.toolResult(
                result.getToolCallId(),
                result.getToolName(),
                result.getOutput(),
                display));
    }

    public synchronized void markCompleted() {
        if (status == Status.CANCELLED) {
            return;
        }
        archiveCurrentAssistantIfPresent();
        this.status = Status.COMPLETED;
        this.finishedAtMs = System.currentTimeMillis();
        this.lastActiveAtMs = this.finishedAtMs;
        this.statusMessage = mode == Mode.FREE_CHAT ? "回复完成" : "AI 诊断已完成";
    }

    public synchronized void markFailed(String err) {
        if (status == Status.CANCELLED) {
            return;
        }
        archiveCurrentAssistantIfPresent();
        this.status = Status.FAILED;
        this.finishedAtMs = System.currentTimeMillis();
        this.lastActiveAtMs = this.finishedAtMs;
        this.errorMessage = err == null ? "未知错误" : err;
        this.statusMessage = mode == Mode.FREE_CHAT ? "请求失败" : "AI 诊断失败";
    }

    public synchronized void markCancelled() {
        if (pendingApproval != null) {
            pendingApproval.cancel();
            pendingApproval = null;
        }
        if (status == Status.COMPLETED || status == Status.FAILED) {
            return;
        }
        archiveCurrentAssistantIfPresent();
        this.status = Status.CANCELLED;
        this.finishedAtMs = System.currentTimeMillis();
        this.lastActiveAtMs = this.finishedAtMs;
        this.statusMessage = "已停止生成";
    }

    public synchronized void clearConversation() {
        if (pendingApproval != null) {
            pendingApproval.cancel();
            pendingApproval = null;
        }
        history.clear();
        currentReasoningBuffer.setLength(0);
        currentContentBuffer.setLength(0);
        this.errorMessage = "";
        this.title = "";
        this.draftInput = "";
        this.finishedAtMs = 0L;
        this.startedAtMs = System.currentTimeMillis();
        this.lastActiveAtMs = this.startedAtMs;
        this.promptChars = 0;
        this.status = Status.IDLE;
        this.statusMessage = "已清空历史，开启新会话";
    }

    /**
     * 组装发送给 OpenAI Chat Completions 接口的完整多轮消息列表：
     * 按总字符上限裁剪早期历史，同时保证不会残留缺少前导 ASSISTANT(tool_calls) 的孤立 TOOL 消息。
     */
    public synchronized List<AiChatMessage> buildRequestMessages(int maxTotalChars) {
        int budget = maxTotalChars > 1000 ? maxTotalChars : 32000;
        List<AiChatMessage> out = new ArrayList<AiChatMessage>();
        int used = 0;
        if (systemPrompt != null && !systemPrompt.trim().isEmpty()) {
            out.add(new AiChatMessage(AiChatMessage.Role.SYSTEM, systemPrompt));
            used += systemPrompt.length();
        }
        if (history.isEmpty()) {
            return out;
        }

        boolean pinFirst = (mode == Mode.DIAGNOSIS && history.get(0).getRole() == AiChatMessage.Role.USER);
        int startIndex = pinFirst ? 1 : 0;
        AiChatMessage pinned = null;
        if (pinFirst) {
            AiChatMessage firstMsg = history.get(0);
            if (used + firstMsg.getContent().length() <= budget) {
                pinned = firstMsg;
                used += firstMsg.getContent().length();
            } else if (history.size() == 1) {
                pinned = firstMsg;
            }
        }

        List<AiChatMessage> tail = new ArrayList<AiChatMessage>();
        for (int i = history.size() - 1; i >= startIndex; i--) {
            AiChatMessage msg = history.get(i);
            int len = msg.getContent().length();
            if (!tail.isEmpty() && used + len > budget) {
                break;
            }
            tail.add(msg);
            used += len;
        }
        Collections.reverse(tail);

        // 清理裁剪后头部可能出现的孤立 TOOL 消息，严格遵守 OpenAI tool_calls 配对协议
        while (!tail.isEmpty() && tail.get(0).getRole() == AiChatMessage.Role.TOOL) {
            tail.remove(0);
        }

        if (pinned != null) {
            out.add(pinned);
        }
        out.addAll(tail);
        return out;
    }

    public synchronized Snapshot snapshot() {
        return new Snapshot(
                sequenceNo,
                mode,
                targetPid,
                targetAppName,
                model,
                endpointUrl,
                createdAtMs,
                startedAtMs,
                finishedAtMs,
                lastActiveAtMs,
                status,
                statusMessage,
                collectedDimensions,
                promptChars,
                countUserTurnsLocked(),
                title,
                buildLastPreviewLocked(),
                history,
                renderDisplayTextLocked(),
                errorMessage,
                pendingApproval);
    }

    private static String deriveSessionTitle(String userText) {
        return compactSingleLine(userText, 36);
    }

    private static String compactSingleLine(String text, int maxChars) {
        if (text == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        boolean prevSpace = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\r' || c == '\n' || c == '\t' || Character.isWhitespace(c)) {
                if (sb.length() > 0 && !prevSpace) {
                    sb.append(' ');
                    prevSpace = true;
                }
            } else {
                sb.append(c);
                prevSpace = false;
            }
        }
        String normalized = sb.toString().trim();
        if (maxChars > 3 && normalized.length() > maxChars) {
            return normalized.substring(0, maxChars - 3) + "...";
        }
        return normalized;
    }

    private String buildLastPreviewLocked() {
        if (currentContentBuffer.length() > 0) {
            return compactSingleLine(currentContentBuffer.toString(), 80);
        }
        for (int i = history.size() - 1; i >= 0; i--) {
            AiChatMessage msg = history.get(i);
            if ((msg.getRole() == AiChatMessage.Role.ASSISTANT || msg.getRole() == AiChatMessage.Role.USER)
                    && !msg.getDisplayContent().trim().isEmpty()) {
                return compactSingleLine(msg.getDisplayContent(), 80);
            }
        }
        return "";
    }

    private void archiveCurrentAssistantIfPresent() {
        if (currentReasoningBuffer.length() == 0 && currentContentBuffer.length() == 0) {
            return;
        }
        history.add(new AiChatMessage(
                AiChatMessage.Role.ASSISTANT,
                currentContentBuffer.toString(),
                currentContentBuffer.toString(),
                currentReasoningBuffer.toString(),
                System.currentTimeMillis()));
        currentReasoningBuffer.setLength(0);
        currentContentBuffer.setLength(0);
    }

    private int countUserTurnsLocked() {
        int turns = 0;
        for (int i = 0; i < history.size(); i++) {
            if (history.get(i).getRole() == AiChatMessage.Role.USER) {
                turns++;
            }
        }
        return turns;
    }

    private boolean hasToolMessageLocked() {
        for (int i = 0; i < history.size(); i++) {
            if (history.get(i).getRole() == AiChatMessage.Role.TOOL) {
                return true;
            }
        }
        return false;
    }

    private int computeTotalRequestCharsLocked() {
        int total = systemPrompt == null ? 0 : systemPrompt.length();
        for (int i = 0; i < history.size(); i++) {
            total += history.get(i).getContent().length();
        }
        return total;
    }

    private String renderDisplayTextLocked() {
        StringBuilder sb = new StringBuilder(1024);
        int userTurns = countUserTurnsLocked();

        if (mode == Mode.DIAGNOSIS && userTurns <= 1 && !hasToolMessageLocked()) {
            for (int i = 0; i < history.size(); i++) {
                AiChatMessage msg = history.get(i);
                if (msg.getRole() == AiChatMessage.Role.ASSISTANT) {
                    appendAssistantFormatted(sb, msg.getReasoningContent(), msg.getDisplayContent(), false);
                }
            }
            if (currentReasoningBuffer.length() > 0 || currentContentBuffer.length() > 0) {
                appendAssistantFormatted(
                        sb, currentReasoningBuffer.toString(), currentContentBuffer.toString(), false);
            }
            return sb.toString();
        }

        for (int i = 0; i < history.size(); i++) {
            AiChatMessage msg = history.get(i);
            if (msg.getRole() == AiChatMessage.Role.USER) {
                if (sb.length() > 0) {
                    sb.append("\n\n");
                }
                if (mode == Mode.DIAGNOSIS && i == 0) {
                    sb.append("[系统采样] ").append(msg.getDisplayContent());
                } else {
                    sb.append("[我] ").append(msg.getDisplayContent());
                }
            } else if (msg.getRole() == AiChatMessage.Role.TOOL) {
                if (sb.length() > 0) {
                    sb.append("\n\n");
                }
                sb.append(msg.getDisplayContent());
            } else if (msg.getRole() == AiChatMessage.Role.ASSISTANT) {
                if (msg.getReasoningContent().isEmpty() && msg.getDisplayContent().isEmpty()) {
                    continue;
                }
                if (sb.length() > 0) {
                    sb.append("\n\n");
                }
                appendAssistantFormatted(sb, msg.getReasoningContent(), msg.getDisplayContent(), true);
            }
        }

        if (currentReasoningBuffer.length() > 0 || currentContentBuffer.length() > 0) {
            if (sb.length() > 0) {
                sb.append("\n\n");
            }
            appendAssistantFormatted(
                    sb, currentReasoningBuffer.toString(), currentContentBuffer.toString(), true);
        }
        return sb.toString();
    }

    private static void appendAssistantFormatted(
            StringBuilder sb, String reasoning, String content, boolean showAiTag) {
        boolean hasReasoning = reasoning != null && !reasoning.isEmpty();
        boolean hasContent = content != null && !content.isEmpty();
        if (hasReasoning) {
            sb.append("[思考过程]\n").append(reasoning);
        }
        if (hasContent) {
            if (hasReasoning) {
                sb.append(showAiTag ? "\n\n[AI 回答]\n" : "\n\n[诊断结论]\n");
            } else if (showAiTag) {
                sb.append("[AI] ");
            }
            sb.append(content);
        }
    }
}
