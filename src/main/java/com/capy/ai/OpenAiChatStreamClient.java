package com.capy.ai;

import com.capy.config.AiConfig;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 纯 Java 8 零依赖 OpenAI Chat Completions 流式 SSE 客户端（支持多轮消息与 Function Calling 工具调用）。
 */
public class OpenAiChatStreamClient {

    /**
     * 流式 delta.tool_calls 中的单个分片 DTO。
     */
    public static final class ToolCallDelta {
        private final int index;
        private final String id;
        private final String name;
        private final String argumentsChunk;

        public ToolCallDelta(int index, String id, String name, String argumentsChunk) {
            this.index = Math.max(0, index);
            this.id = id == null ? "" : id;
            this.name = name == null ? "" : name;
            this.argumentsChunk = argumentsChunk == null ? "" : argumentsChunk;
        }

        public int getIndex() {
            return index;
        }

        public String getId() {
            return id;
        }

        public String getName() {
            return name;
        }

        public String getArgumentsChunk() {
            return argumentsChunk;
        }
    }

    /**
     * 按 index 顺序聚合多帧流式 ToolCallDelta，产出完整工具调用列表。
     */
    public static final class ToolCallAccumulator {

        private static final class PartialCall {
            private String id = "";
            private final StringBuilder name = new StringBuilder();
            private final StringBuilder args = new StringBuilder();
        }

        private final Map<Integer, PartialCall> slots = new TreeMap<Integer, PartialCall>();

        public void acceptAll(List<ToolCallDelta> deltas) {
            if (deltas == null || deltas.isEmpty()) {
                return;
            }
            for (int i = 0; i < deltas.size(); i++) {
                ToolCallDelta d = deltas.get(i);
                if (d == null) {
                    continue;
                }
                PartialCall slot = slots.get(d.getIndex());
                if (slot == null) {
                    slot = new PartialCall();
                    slots.put(d.getIndex(), slot);
                }
                if (!d.getId().isEmpty()) {
                    slot.id = d.getId();
                }
                if (!d.getName().isEmpty()) {
                    slot.name.append(d.getName());
                }
                if (!d.getArgumentsChunk().isEmpty()) {
                    slot.args.append(d.getArgumentsChunk());
                }
            }
        }

        public boolean isEmpty() {
            return slots.isEmpty();
        }

        public List<AiToolCall> build() {
            if (slots.isEmpty()) {
                return Collections.emptyList();
            }
            List<AiToolCall> out = new ArrayList<AiToolCall>(slots.size());
            int fallbackSeq = 1;
            for (Map.Entry<Integer, PartialCall> entry : slots.entrySet()) {
                PartialCall p = entry.getValue();
                String name = p.name.toString().trim();
                if (name.isEmpty()) {
                    continue;
                }
                String id = p.id.isEmpty() ? ("call_auto_" + fallbackSeq) : p.id;
                String args = p.args.toString().trim();
                out.add(new AiToolCall(id, name, args.isEmpty() ? "{}" : args));
                fallbackSeq++;
            }
            return Collections.unmodifiableList(out);
        }
    }

    /**
     * 单次 SSE 增量解析结果 DTO。
     */
    public static final class StreamDelta {
        private final String reasoningContent;
        private final String content;
        private final String finishReason;
        private final boolean done;
        private final List<ToolCallDelta> toolCallDeltas;

        public StreamDelta(String reasoningContent, String content, String finishReason, boolean done) {
            this(reasoningContent, content, finishReason, done, Collections.<ToolCallDelta>emptyList());
        }

        public StreamDelta(
                String reasoningContent,
                String content,
                String finishReason,
                boolean done,
                List<ToolCallDelta> toolCallDeltas) {
            this.reasoningContent = reasoningContent == null ? "" : reasoningContent;
            this.content = content == null ? "" : content;
            this.finishReason = finishReason == null ? "" : finishReason;
            this.done = done;
            this.toolCallDeltas = (toolCallDeltas == null || toolCallDeltas.isEmpty())
                    ? Collections.<ToolCallDelta>emptyList()
                    : Collections.unmodifiableList(new ArrayList<ToolCallDelta>(toolCallDeltas));
        }

        public String getReasoningContent() {
            return reasoningContent;
        }

        public String getContent() {
            return content;
        }

        public String getFinishReason() {
            return finishReason;
        }

        public boolean isDone() {
            return done;
        }

        public List<ToolCallDelta> getToolCallDeltas() {
            return toolCallDeltas;
        }
    }

    /**
     * 流式回调监听器。
     */
    public interface StreamListener {
        void onDelta(StreamDelta delta);

        void onComplete();
    }

    /**
     * 可中断的流式请求句柄（支持从 TUI 线程随时停止生成或唤醒挂起审批）。
     */
    public static final class StreamHandle {
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private final AtomicReference<HttpURLConnection> connectionRef = new AtomicReference<HttpURLConnection>();
        private final AtomicReference<Runnable> cancelHookRef = new AtomicReference<Runnable>();

        public boolean isCancelled() {
            return cancelled.get();
        }

        public void bindConnection(HttpURLConnection conn) {
            connectionRef.set(conn);
            if (cancelled.get() && conn != null) {
                conn.disconnect();
            }
        }

        public void bindCancelHook(Runnable hook) {
            cancelHookRef.set(hook);
            if (cancelled.get() && hook != null) {
                if (cancelHookRef.compareAndSet(hook, null)) {
                    try {
                        hook.run();
                    } catch (Exception ignored) {
                    }
                }
            }
        }

        public void clearCancelHook() {
            cancelHookRef.set(null);
        }

        public void cancel() {
            if (markCancelled()) {
                runCancelHook();
                disconnect();
            }
        }

        public void cancelAsync() {
            if (markCancelled()) {
                runCancelHook();
                Thread worker = new Thread(this::disconnect, "capy-ai-disconnect");
                worker.setDaemon(true);
                worker.start();
            }
        }

        private synchronized boolean markCancelled() {
            return cancelled.compareAndSet(false, true);
        }

        private void disconnect() {
            HttpURLConnection conn = connectionRef.get();
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Exception ignored) {
                }
            }
        }

        private void runCancelHook() {
            Runnable hook = cancelHookRef.getAndSet(null);
            if (hook != null) {
                try {
                    hook.run();
                } catch (Exception ignored) {
                }
            }
        }
    }

    /**
     * 发起流式 Chat Completions 请求并持续回调增量内容（单轮便捷重载）。
     */
    public void streamChat(
            AiConfig aiConfig,
            String systemPrompt,
            String userPrompt,
            StreamHandle handle,
            StreamListener listener) throws IOException {
        List<AiChatMessage> messages = Arrays.asList(
                new AiChatMessage(AiChatMessage.Role.SYSTEM, systemPrompt),
                new AiChatMessage(AiChatMessage.Role.USER, userPrompt));
        streamChat(aiConfig, messages, null, handle, listener);
    }

    /**
     * 发起支持多轮上下文的流式 Chat Completions 请求（不附带 tools）。
     */
    public void streamChat(
            AiConfig aiConfig,
            List<AiChatMessage> messages,
            StreamHandle handle,
            StreamListener listener) throws IOException {
        streamChat(aiConfig, messages, null, handle, listener);
    }

    /**
     * 发起支持多轮上下文与 OpenAI Function Calling (tools) 的流式 Chat Completions 请求。
     */
    public void streamChat(
            AiConfig aiConfig,
            List<AiChatMessage> messages,
            String toolsJsonArray,
            StreamHandle handle,
            StreamListener listener) throws IOException {
        if (aiConfig == null || !aiConfig.isConfigured()) {
            throw new IOException("AI API Key 未配置，请先在 .env.local / start.sh 中填写 CAPY_AI_KEY 或传入 --ai-key");
        }
        if (messages == null || messages.isEmpty()) {
            throw new IOException("对话消息列表不能为空");
        }
        StreamHandle effectiveHandle = handle == null ? new StreamHandle() : handle;
        if (effectiveHandle.isCancelled()) {
            return;
        }

        URL url = new URL(aiConfig.getEndpointUrl());
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        effectiveHandle.bindConnection(conn);
        try {
            if (effectiveHandle.isCancelled()) {
                return;
            }
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setDoInput(true);
            conn.setUseCaches(false);
            conn.setConnectTimeout(aiConfig.getConnectTimeoutMs());
            conn.setReadTimeout(aiConfig.getReadTimeoutMs());
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            conn.setRequestProperty("Accept", "text/event-stream");
            conn.setRequestProperty("Authorization", "Bearer " + aiConfig.getApiKey());

            String body = buildRequestBody(aiConfig.getModel(), messages, toolsJsonArray);
            byte[] payload = body.getBytes(StandardCharsets.UTF_8);
            OutputStream out = conn.getOutputStream();
            try {
                out.write(payload);
                out.flush();
            } finally {
                out.close();
            }

            int status = conn.getResponseCode();
            if (status < 200 || status >= 300) {
                InputStream errIn = conn.getErrorStream();
                if (errIn == null) {
                    try {
                        errIn = conn.getInputStream();
                    } catch (IOException ignored) {
                    }
                }
                String rawErr = readAllUtf8(errIn);
                String parsedErr = extractErrorMessage(rawErr);
                throw new IOException("AI 接口返回 HTTP " + status + (parsedErr.isEmpty() ? "" : ": " + parsedErr));
            }

            InputStream in = conn.getInputStream();
            try {
                consumeResponseStream(in, effectiveHandle.cancelled, listener);
            } finally {
                in.close();
            }
        } finally {
            conn.disconnect();
        }
    }

    /**
     * 消费标准 SSE 流或回退的非流式 JSON 响应（纯流处理函数，便于离线单测）。
     */
    public static void consumeResponseStream(
            InputStream in,
            AtomicBoolean cancelled,
            StreamListener listener) throws IOException {
        if (in == null) {
            return;
        }
        BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        StringBuilder nonSseBuffer = new StringBuilder();
        boolean sawSseLine = false;
        String line;
        while ((line = reader.readLine()) != null) {
            if (cancelled != null && cancelled.get()) {
                return;
            }
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith(":")) {
                continue;
            }
            if (trimmed.startsWith("data:")) {
                sawSseLine = true;
                String payload = trimmed.substring(5).trim();
                if ("[DONE]".equals(payload)) {
                    if (listener != null) {
                        listener.onDelta(new StreamDelta("", "", "stop", true));
                        listener.onComplete();
                    }
                    return;
                }
                if (!extractObjectSliceByKey(payload, "error").isEmpty()) {
                    throw new IOException("AI 流式响应错误：" + extractErrorMessage(payload));
                }
                StreamDelta delta = extractDeltaFromJson(payload);
                if (listener != null && hasDeltaPayload(delta)) {
                    listener.onDelta(delta);
                }
            } else if (!sawSseLine) {
                nonSseBuffer.append(line).append('\n');
            }
        }

        if (!sawSseLine && nonSseBuffer.length() > 0) {
            String raw = nonSseBuffer.toString().trim();
            String errMsg = extractErrorMessage(raw);
            if (!errMsg.isEmpty() && raw.contains("\"error\"")) {
                throw new IOException(errMsg);
            }
            StreamDelta fallbackDelta = extractDeltaFromJson(raw);
            if (listener != null && hasDeltaPayload(fallbackDelta)) {
                listener.onDelta(fallbackDelta);
            }
        }
        if (listener != null && (cancelled == null || !cancelled.get())) {
            listener.onComplete();
        }
    }

    private static boolean hasDeltaPayload(StreamDelta delta) {
        return !delta.getReasoningContent().isEmpty()
                || !delta.getContent().isEmpty()
                || !delta.getFinishReason().isEmpty()
                || !delta.getToolCallDeltas().isEmpty();
    }

    public static String buildRequestBody(String model, String systemPrompt, String userPrompt) {
        return buildRequestBody(model, Arrays.asList(
                new AiChatMessage(AiChatMessage.Role.SYSTEM, systemPrompt),
                new AiChatMessage(AiChatMessage.Role.USER, userPrompt)), null);
    }

    public static String buildRequestBody(String model, List<AiChatMessage> messages) {
        return buildRequestBody(model, messages, null);
    }

    /**
     * 序列化多轮对话消息数组与可选 OpenAI tools 定义。
     */
    public static String buildRequestBody(String model, List<AiChatMessage> messages, String toolsJsonArray) {
        StringBuilder sb = new StringBuilder(1024);
        sb.append("{\"model\":\"").append(escapeJson(model)).append("\",");
        sb.append("\"stream\":true,");
        sb.append("\"temperature\":0.2,");
        if (toolsJsonArray != null && !toolsJsonArray.trim().isEmpty()) {
            sb.append("\"tools\":").append(toolsJsonArray.trim()).append(',');
            sb.append("\"tool_choice\":\"auto\",");
        }
        sb.append("\"messages\":[");
        if (messages != null) {
            boolean first = true;
            for (int i = 0; i < messages.size(); i++) {
                AiChatMessage msg = messages.get(i);
                if (msg == null) {
                    continue;
                }
                if (!first) {
                    sb.append(',');
                }
                first = false;
                appendSerializedMessage(sb, msg);
            }
        }
        sb.append("]}");
        return sb.toString();
    }

    private static void appendSerializedMessage(StringBuilder sb, AiChatMessage msg) {
        sb.append("{\"role\":\"").append(msg.getRole().getWireValue()).append("\"");
        if (msg.getRole() == AiChatMessage.Role.ASSISTANT && !msg.getToolCalls().isEmpty()) {
            if (msg.getContent().isEmpty()) {
                sb.append(",\"content\":null");
            } else {
                sb.append(",\"content\":\"").append(escapeJson(msg.getContent())).append("\"");
            }
            sb.append(",\"tool_calls\":[");
            List<AiToolCall> calls = msg.getToolCalls();
            for (int i = 0; i < calls.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                AiToolCall tc = calls.get(i);
                sb.append("{\"id\":\"").append(escapeJson(tc.getId())).append("\"")
                        .append(",\"type\":\"function\"")
                        .append(",\"function\":{\"name\":\"").append(escapeJson(tc.getName())).append("\"")
                        .append(",\"arguments\":\"").append(escapeJson(tc.getArgumentsJson())).append("\"}}");
            }
            sb.append(']');
        } else if (msg.getRole() == AiChatMessage.Role.TOOL) {
            sb.append(",\"tool_call_id\":\"").append(escapeJson(msg.getToolCallId())).append("\"")
                    .append(",\"content\":\"").append(escapeJson(msg.getContent())).append("\"");
        } else {
            sb.append(",\"content\":\"").append(escapeJson(msg.getContent())).append("\"");
        }
        sb.append('}');
    }

    public static String escapeJson(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            switch (ch) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\b':
                    sb.append("\\b");
                    break;
                case '\f':
                    sb.append("\\f");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (ch < 0x20) {
                        String hex = Integer.toHexString(ch);
                        sb.append("\\u");
                        for (int k = hex.length(); k < 4; k++) {
                            sb.append('0');
                        }
                        sb.append(hex);
                    } else {
                        sb.append(ch);
                    }
                    break;
            }
        }
        return sb.toString();
    }

    /**
     * 从单帧 OpenAI SSE JSON（或非流式响应 JSON）中提取 delta/message 内容、reasoning_content、tool_calls 与 finish_reason。
     */
    public static StreamDelta extractDeltaFromJson(String json) {
        if (json == null || json.trim().isEmpty()) {
            return new StreamDelta("", "", "", false);
        }
        String deltaScope = extractObjectSliceByKey(json, "delta");
        String scope = !deltaScope.isEmpty() ? deltaScope : extractObjectSliceByKey(json, "message");
        if (scope.isEmpty()) {
            scope = json;
        }
        String reasoning = extractJsonStringField(scope, "reasoning_content");
        String content = extractJsonStringField(scope, "content");
        String finishReason = extractJsonStringField(json, "finish_reason");
        List<ToolCallDelta> toolCallDeltas = extractToolCallDeltas(scope);
        return new StreamDelta(reasoning, content, finishReason, false, toolCallDeltas);
    }

    /**
     * 提取 JSON 对象中的字符串字段（供本地工具参数解析复用）。
     */
    public static String extractStringArg(String json, String key) {
        if (json == null || key == null || key.isEmpty()) {
            return "";
        }
        return extractJsonStringField(json, key);
    }

    /**
     * 提取 JSON 对象中的整数字段（支持整数或数字字符串，失败时返回 defaultValue）。
     */
    public static int extractIntArg(String json, String key, int defaultValue) {
        if (json == null || key == null || key.isEmpty()) {
            return defaultValue;
        }
        int pos = findJsonKeyValueStart(json, key);
        if (pos < 0 || pos >= json.length()) {
            return defaultValue;
        }
        if (json.charAt(pos) == '"') {
            String text = readJsonStringLiteral(json, pos).trim();
            try {
                return Integer.parseInt(text);
            } catch (NumberFormatException ignored) {
                return defaultValue;
            }
        }
        int end = pos;
        if (end < json.length() && json.charAt(end) == '-') {
            end++;
        }
        while (end < json.length() && Character.isDigit(json.charAt(end))) {
            end++;
        }
        if (end == pos) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(json.substring(pos, end));
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    /**
     * 提取 JSON 对象中的字符串数组字段（如 ["uname", "-a"]）。
     */
    public static List<String> extractStringArrayArg(String json, String key) {
        if (json == null || key == null || key.isEmpty()) {
            return Collections.emptyList();
        }
        int pos = findJsonKeyValueStart(json, key);
        if (pos < 0 || pos >= json.length() || json.charAt(pos) != '[') {
            return Collections.emptyList();
        }
        int end = findMatchingDelimiterEnd(json, pos, '[', ']');
        if (end <= pos) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<String>();
        int i = pos + 1;
        while (i < end) {
            char ch = json.charAt(i);
            if (ch == '"') {
                int strEnd = findJsonStringEnd(json, i);
                if (strEnd < 0 || strEnd >= end) {
                    break;
                }
                out.add(decodeJsonStringContent(json, i + 1, strEnd));
                i = strEnd + 1;
            } else {
                i++;
            }
        }
        return out;
    }

    /**
     * 从错误响应体中提取 error.message；未匹配到结构化字段时返回截断原文。
     */
    public static String extractErrorMessage(String errorBody) {
        if (errorBody == null) {
            return "";
        }
        String trimmed = errorBody.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        String errScope = extractObjectSliceByKey(trimmed, "error");
        String msg = extractJsonStringField(!errScope.isEmpty() ? errScope : trimmed, "message");
        if (!msg.isEmpty()) {
            return msg;
        }
        return trimmed.length() > 300 ? trimmed.substring(0, 300) + "..." : trimmed;
    }

    private static List<ToolCallDelta> extractToolCallDeltas(String scope) {
        int pos = findJsonKeyValueStart(scope, "tool_calls");
        if (pos < 0 || pos >= scope.length() || scope.charAt(pos) != '[') {
            return Collections.emptyList();
        }
        int arrEnd = findMatchingDelimiterEnd(scope, pos, '[', ']');
        if (arrEnd <= pos) {
            return Collections.emptyList();
        }
        List<ToolCallDelta> result = new ArrayList<ToolCallDelta>();
        int i = pos + 1;
        int fallbackIdx = 0;
        while (i < arrEnd) {
            char ch = scope.charAt(i);
            if (ch == '"') {
                int sEnd = findJsonStringEnd(scope, i);
                if (sEnd < 0) {
                    break;
                }
                i = sEnd + 1;
            } else if (ch == '{') {
                int objEnd = findMatchingDelimiterEnd(scope, i, '{', '}');
                if (objEnd <= i || objEnd >= arrEnd) {
                    break;
                }
                String itemJson = scope.substring(i, objEnd + 1);
                int idx = extractIntArg(itemJson, "index", fallbackIdx);
                String id = extractJsonStringField(itemJson, "id");
                String fnScope = extractObjectSliceByKey(itemJson, "function");
                String fnSource = !fnScope.isEmpty() ? fnScope : itemJson;
                String name = extractJsonStringField(fnSource, "name");
                String args = extractJsonStringField(fnSource, "arguments");
                if (!id.isEmpty() || !name.isEmpty() || !args.isEmpty()) {
                    result.add(new ToolCallDelta(idx, id, name, args));
                }
                fallbackIdx++;
                i = objEnd + 1;
            } else {
                i++;
            }
        }
        return result;
    }

    private static String extractObjectSliceByKey(String json, String keyName) {
        int pos = findJsonKeyValueStart(json, keyName);
        if (pos < 0 || pos >= json.length() || json.charAt(pos) != '{') {
            return "";
        }
        int end = findMatchingDelimiterEnd(json, pos, '{', '}');
        if (end <= pos) {
            return "";
        }
        return json.substring(pos, end + 1);
    }

    private static String extractJsonStringField(String json, String keyName) {
        int pos = findJsonKeyValueStart(json, keyName);
        if (pos < 0 || pos >= json.length() || json.charAt(pos) != '"') {
            return "";
        }
        return readJsonStringLiteral(json, pos);
    }

    /**
     * 扫描 JSON 文本定位指定 key 冒号后的值起始字符下标（忽略字符串字面量内部的伪匹配）。
     */
    private static int findJsonKeyValueStart(String json, String keyName) {
        int n = json.length();
        int i = 0;
        while (i < n) {
            char ch = json.charAt(i);
            if (ch == '"') {
                int strEnd = findJsonStringEnd(json, i);
                if (strEnd < 0) {
                    return -1;
                }
                String literal = decodeJsonStringContent(json, i + 1, strEnd);
                int j = skipWhitespace(json, strEnd + 1);
                if (j < n && json.charAt(j) == ':') {
                    if (keyName.equals(literal)) {
                        return skipWhitespace(json, j + 1);
                    }
                    i = j + 1;
                    continue;
                }
                i = strEnd + 1;
            } else {
                i++;
            }
        }
        return -1;
    }

    private static int skipWhitespace(String s, int index) {
        int n = s.length();
        int i = index;
        while (i < n && Character.isWhitespace(s.charAt(i))) {
            i++;
        }
        return i;
    }

    private static int findJsonStringEnd(String s, int openQuoteIdx) {
        int n = s.length();
        int i = openQuoteIdx + 1;
        while (i < n) {
            char ch = s.charAt(i);
            if (ch == '\\') {
                i += 2;
                continue;
            }
            if (ch == '"') {
                return i;
            }
            i++;
        }
        return -1;
    }

    private static int findMatchingDelimiterEnd(String s, int openIdx, char openCh, char closeCh) {
        int n = s.length();
        int depth = 0;
        int i = openIdx;
        while (i < n) {
            char ch = s.charAt(i);
            if (ch == '"') {
                int end = findJsonStringEnd(s, i);
                if (end < 0) {
                    return -1;
                }
                i = end + 1;
                continue;
            }
            if (ch == openCh) {
                depth++;
            } else if (ch == closeCh) {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
            i++;
        }
        return -1;
    }

    private static String readJsonStringLiteral(String s, int openQuoteIdx) {
        int end = findJsonStringEnd(s, openQuoteIdx);
        if (end < 0) {
            return "";
        }
        return decodeJsonStringContent(s, openQuoteIdx + 1, end);
    }

    private static String decodeJsonStringContent(String s, int start, int end) {
        StringBuilder sb = new StringBuilder(Math.max(0, end - start));
        int i = start;
        while (i < end) {
            char ch = s.charAt(i);
            if (ch == '\\' && i + 1 < end) {
                char esc = s.charAt(i + 1);
                switch (esc) {
                    case '"':
                        sb.append('"');
                        i += 2;
                        break;
                    case '\\':
                        sb.append('\\');
                        i += 2;
                        break;
                    case '/':
                        sb.append('/');
                        i += 2;
                        break;
                    case 'b':
                        sb.append('\b');
                        i += 2;
                        break;
                    case 'f':
                        sb.append('\f');
                        i += 2;
                        break;
                    case 'n':
                        sb.append('\n');
                        i += 2;
                        break;
                    case 'r':
                        sb.append('\r');
                        i += 2;
                        break;
                    case 't':
                        sb.append('\t');
                        i += 2;
                        break;
                    case 'u':
                        if (i + 5 < end) {
                            String hex = s.substring(i + 2, i + 6);
                            try {
                                sb.append((char) Integer.parseInt(hex, 16));
                                i += 6;
                                break;
                            } catch (NumberFormatException ignored) {
                            }
                        }
                        sb.append('\\').append(esc);
                        i += 2;
                        break;
                    default:
                        sb.append(esc);
                        i += 2;
                        break;
                }
            } else {
                sb.append(ch);
                i++;
            }
        }
        return sb.toString();
    }

    private static String readAllUtf8(InputStream in) {
        if (in == null) {
            return "";
        }
        try {
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(line);
                if (sb.length() >= 2048) {
                    break;
                }
            }
            return sb.toString();
        } catch (IOException ignored) {
            return "";
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
    }
}
