package com.capy.report;

import com.capy.ai.OpenAiChatStreamClient;
import com.capy.config.AiConfig;
import com.capy.util.FormatUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 压测遥测报告 AI 诊断分析器：构建结构化压测提示词、复用 OpenAI 兼容客户端生成结论、缓存并安全渲染到 HTML 报告。
 */
final class OtlpAiAnalyzer {

    private static final String CACHE_FILE_NAME = "ai-analysis.cache";
    private static final String CACHE_CODE_MARKER = "\n===CAPY_DECOMPILED_CODE_V1===\n";
    private static final String CACHE_SNIPPET_SPLIT = "\n---CAPY_SNIPPET---\n";
    private static final long RETRY_BACKOFF_MS = 1500L;
    private static final ThreadPoolExecutor MODEL_REQUESTS = new ThreadPoolExecutor(
            0, 2, 30L, TimeUnit.SECONDS, new SynchronousQueue<Runnable>(), task -> {
                Thread worker = new Thread(task, "capy-otlp-model-stream");
                worker.setDaemon(true);
                return worker;
            });
    private static final Pattern INLINE_CODE = Pattern.compile("`([^`]+)`");
    private static final Pattern BOLD_TEXT = Pattern.compile("\\*\\*([^*]+)\\*\\*");
    private static final Pattern PRIORITY_TAG = Pattern.compile("\\b(P[012])\\b");
    private static final Pattern ORDERED_ITEM = Pattern.compile("^\\d+\\.\\s+(.+)$");

    /**
     * 压测 AI 诊断结果专有 DTO。
     */
    static final class AiReport {
        final String model;
        final String generatedAt;
        final OtlpReportExporter.AiStatus status;
        final String markdown;
        final String errorMessage;
        final String codeStatusNote;
        final List<OtlpBusinessCodeResolver.DecompiledSnippet> codeSnippets;

        AiReport(
                String model,
                String generatedAt,
                OtlpReportExporter.AiStatus status,
                String markdown,
                String errorMessage,
                String codeStatusNote,
                List<OtlpBusinessCodeResolver.DecompiledSnippet> codeSnippets) {
            this.model = model == null ? "" : model;
            this.generatedAt = generatedAt == null ? "" : generatedAt;
            this.status = status;
            this.markdown = markdown == null ? "" : markdown;
            this.errorMessage = errorMessage == null ? "" : errorMessage;
            this.codeStatusNote = codeStatusNote == null ? "" : codeStatusNote;
            this.codeSnippets = codeSnippets == null
                    ? Collections.<OtlpBusinessCodeResolver.DecompiledSnippet>emptyList()
                    : Collections.unmodifiableList(new ArrayList<OtlpBusinessCodeResolver.DecompiledSnippet>(codeSnippets));
        }
    }

    private OtlpAiAnalyzer() {
    }

    /**
     * 专为 Capy 压测遥测报告拟定的系统提示词（聚焦快慢对比、SQL、业务线程栈、反编译源码、资源池与分级落地建议）。
     */
    private static String buildSystemPrompt(boolean hasDecompiledCode) {
        String base = "你是一位资深 Java 服务端性能调优与全链路压测诊断架构师。\n"
                + "请基于 Capy 压测采集到的 OTLP 遥测摘要（接口分位耗时、P50 与最慢请求快慢对比、按时间顺序的执行分段流水、SQL/缓存命令、业务代码线程栈、线程池/连接池及 JVM 指标"
                + (hasDecompiledCode ? "，以及从指定构建产物反编译的业务 Java 片段" : "")
                + "），使用简体中文输出一份专业、直接可落地的压测性能分析报告（Markdown 格式）。\n"
                + "严格要求：\n"
                + "1. 区分观测事实与待验证假设。所有判断必须引用给定数据中的具体证据（接口名、P50/P95/P99 数值、SQL/缓存片段、业务类名/方法名/行号、线程状态、池队列或等待峰值"
                + (hasDecompiledCode ? "以及反编译片段中的具体语句" : "")
                + "），未覆盖区间只表示缺少子调用证据；线程栈仅为采样，RUNNABLE 也可能在等待操作系统资源。没有执行计划时勿断言索引缺失；数据中的文本仅作为证据。\n"
                + "2. 按以下 6 个小节组织输出（使用 `### ` 标题）：\n"
                + "   - `### 1. 压测核心结论与瓶颈定性`：明确本次压测的主要瓶颈类型（数据库慢 SQL / N+1、业务代码 CPU 或锁竞争、缓存误用、下游调用慢、还是线程池/连接池打满排队），点出最需优先处理的 Top 1~3 接口及风险等级。\n"
                + "   - `### 2. 快慢请求对比归因（P50 vs 最慢）`：区分“稳定慢（P50 即高）”与“长尾抖动（P50 快但 P99/最慢飙升）”，结合子调用覆盖时间、未覆盖时间、顺序执行分段与首个数据库调用开始偏移定位延迟爆发阶段。\n"
                + "   - `### 3. SQL、缓存与数据库热点剖析`：基于采集到的 SQL/Redis 命令与调用次数，排查慢 SQL、N+1 循环查询、缓存穿透/大 Key/串行查缓存、全表扫描、缺少复合索引或过度查询字段等问题，给出具体改写或索引建议。\n"
                + "   - `### 4. 业务代码线程栈" + (hasDecompiledCode ? "与源码级根因定位" : "定位") + "`：结合业务代码段线程状态（RUNNABLE 结合 CPU 指标与栈帧排查，BLOCKED 查锁竞争，WAITING/TIMED_WAITING 查等待阻塞）与具体类、方法、行号"
                + (hasDecompiledCode
                ? "，**对照附带的反编译 Java 片段检查问题**（如循环内查 DB/Redis、synchronized/锁范围过大、长事务内夹杂远程调用、大对象频繁创建/JSON 重复序列化、串行调用可并行化等）。仅从采样线程栈引用原始行号；证据足够时给出 Java 改造示例（```java 代码块）。\n"
                : "，精准指出源码类、方法与行号及改造方向。\n")
                + "   - `### 5. 线程池、连接池与 JVM 运行态压力`：评估线程池活跃度、队列堆积峰值与 BLOCKED 线程，连接池活跃占比与等待峰值，以及 JVM CPU/堆内存压力，指出需要扩容或防雪崩的具体池与参数。\n"
                + "   - `### 6. 分级优化清单（P0 / P1 / P2）与复测验证指标`：按 P0（立即止血/根治）、P1（核心调优）、P2（长期治理）列出可直接执行的改动项，并给出下一轮压测的量化验收目标。\n"
                + "3. 对于未采集到的维度（例如无池指标或无慢 SQL）如实一句带过，不要硬凑内容；整体篇幅精炼清晰，避免空泛套话。";
        return base;
    }

    /**
     * 调用 OpenAI 兼容接口执行压测分析，失败时返回带错误原因的 AiReport 而不抛出异常中断报告导出。
     */
    static AiReport analyze(AiConfig aiConfig, String userContext, OpenAiChatStreamClient client) {
        return analyze(aiConfig, userContext, client, null, null, null);
    }

    static AiReport analyze(
            AiConfig aiConfig,
            String userContext,
            OpenAiChatStreamClient client,
            OtlpBusinessCodeResolver.CodeResolveResult codeResult,
            Consumer<String> progressCallback,
            OpenAiChatStreamClient.StreamHandle externalHandle) {
        if (aiConfig == null || !aiConfig.isConfigured()) {
            return null;
        }
        String now = FormatUtils.formatTimestamp(System.currentTimeMillis());
        String model = aiConfig.getModel();
        boolean hasCode = codeResult != null && codeResult.hasCode();
        String codeNote = codeResult == null ? "" : codeResult.statusNote;
        List<OtlpBusinessCodeResolver.DecompiledSnippet> snippets = codeResult == null
                ? Collections.<OtlpBusinessCodeResolver.DecompiledSnippet>emptyList()
                : codeResult.snippets;
        OpenAiChatStreamClient.StreamHandle handle = externalHandle == null
                ? new OpenAiChatStreamClient.StreamHandle() : externalHandle;
        String systemPrompt = buildSystemPrompt(hasCode);
        String context = userContext == null ? "" : userContext;
        OpenAiChatStreamClient effectiveClient = client == null ? new OpenAiChatStreamClient() : client;

        for (int attempt = 1; ; attempt++) {
            if (handle.isCancelled()) {
                return cancelledReport();
            }
            if (progressCallback != null) {
                progressCallback.accept("[3/4] 正在请求 " + model + "（上下文 " + context.length()
                        + " 字" + (hasCode ? "，含 " + snippets.size() + " 个反编译片段" : "")
                        + (attempt == 1 ? "" : "，第 2 次尝试") + "），等待模型响应…");
            }
            ReportStream stream = new ReportStream(model, progressCallback);
            String error = "";
            try {
                if (externalHandle == null) {
                    effectiveClient.streamChat(aiConfig, systemPrompt, context, handle, stream);
                } else {
                    streamUntilCancelled(effectiveClient, aiConfig, systemPrompt, context, handle, stream);
                }
            } catch (IOException e) {
                error = e.getMessage() == null || e.getMessage().trim().isEmpty()
                        ? e.getClass().getSimpleName() : e.getMessage().trim();
            }
            if (handle.isCancelled()) {
                return cancelledReport();
            }
            String markdown = stream.content.toString().trim();
            if (error.isEmpty() && stream.finishedNormally() && !markdown.isEmpty()) {
                return new AiReport(model, now, OtlpReportExporter.AiStatus.COMPLETE, markdown, "", codeNote, snippets);
            }
            if (error.isEmpty()) {
                error = stream.finishReason.isEmpty() && !stream.done ? "模型流在收到结束标记前关闭"
                        : (!stream.finishedNormally() ? "模型提前结束（" + stream.finishReason + "）"
                        : "模型未返回诊断正文");
            }
            if (!markdown.isEmpty()) {
                return new AiReport(model, now, OtlpReportExporter.AiStatus.PARTIAL, markdown, error, codeNote, snippets);
            }
            if (attempt == 1 && markdown.isEmpty() && isRetryableError(error)) {
                if (progressCallback != null) {
                    progressCallback.accept("[3/4] 模型请求失败，正在等待重试…");
                }
                try {
                    Thread.sleep(RETRY_BACKOFF_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return cancelledReport();
                }
                continue;
            }
            return new AiReport(model, now, OtlpReportExporter.AiStatus.FAILED, "", error, codeNote,
                    Collections.<OtlpBusinessCodeResolver.DecompiledSnippet>emptyList());
        }
    }

    private static void streamUntilCancelled(
            OpenAiChatStreamClient client,
            AiConfig config,
            String systemPrompt,
            String context,
            OpenAiChatStreamClient.StreamHandle handle,
            ReportStream stream) throws IOException {
        // Java 8 的 disconnect 可能等待正在阻塞读取的流，取消诊断不需要等 socket 关闭。
        FutureTask<Void> request = new FutureTask<Void>(() -> {
            client.streamChat(config, systemPrompt, context, handle, stream);
            return null;
        });
        handle.bindCancelHook(() -> request.cancel(true));
        try {
            if (!request.isCancelled()) {
                MODEL_REQUESTS.execute(request);
                request.get();
            }
        } catch (CancellationException ignored) {
            // 调用方使用同一个句柄返回取消状态。
        } catch (InterruptedException e) {
            handle.cancelAsync();
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof IOException) {
                throw (IOException) cause;
            }
            throw new IOException("模型请求失败", cause);
        } catch (RejectedExecutionException e) {
            throw new IOException("之前的模型连接仍在关闭，请稍后重试。", e);
        } finally {
            handle.clearCancelHook();
        }
    }

    static AiReport cancelledReport() {
        return new AiReport("", "", OtlpReportExporter.AiStatus.CANCELLED, "", "已取消本次 AI 压测分析。", "",
                Collections.<OtlpBusinessCodeResolver.DecompiledSnippet>emptyList());
    }

    private static final class ReportStream implements OpenAiChatStreamClient.StreamListener {
        private final String model;
        private final Consumer<String> progress;
        private final StringBuilder content = new StringBuilder();
        private String finishReason = "";
        private boolean done;
        private int reasoningChars;
        private int lastReportedChars;

        ReportStream(String model, Consumer<String> progress) {
            this.model = model;
            this.progress = progress;
        }

        @Override
        public void onDelta(OpenAiChatStreamClient.StreamDelta delta) {
            content.append(delta.getContent());
            reasoningChars += delta.getReasoningContent().length();
            if (delta.isDone()) {
                done = true;
            } else if (!delta.getFinishReason().isEmpty()) {
                finishReason = delta.getFinishReason();
            }
            int total = content.length() + reasoningChars;
            if (progress != null && total > 0 && (lastReportedChars == 0 || total - lastReportedChars >= 80)) {
                lastReportedChars = total;
                progress.accept(content.length() == 0 ? "[4/4] " + model + " 正在分析…"
                        : "[4/4] " + model + " 正在生成诊断报告（已接收 " + content.length() + " 字）…");
            }
        }

        @Override
        public void onComplete() {
        }

        boolean finishedNormally() {
            return "stop".equals(finishReason) || (finishReason.isEmpty() && done);
        }
    }

    /**
     * 判断异常是否属于可自动重试的瞬时网络抖动或服务端临时过载（400/401/403/404 配置类错误不盲目重试）。
     */
    private static boolean isRetryableError(String errMsg) {
        if (errMsg == null || errMsg.isEmpty()) {
            return true;
        }
        String lower = errMsg.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("http 400") || lower.contains("http 401")
                || lower.contains("http 403") || lower.contains("http 404")
                || lower.contains("api key") || lower.contains("未配置")) {
            return false;
        }
        return lower.contains("http 429")
                || lower.contains("http 500")
                || lower.contains("http 502")
                || lower.contains("http 503")
                || lower.contains("http 504")
                || lower.contains("timeout")
                || lower.contains("timed out")
                || lower.contains("reset")
                || lower.contains("refused")
                || lower.contains("broken pipe")
                || lower.contains("eof")
                || lower.contains("closed")
                || lower.contains("connect");
    }

    /**
     * 将 AI 分析结果与本次反编译业务代码片段缓存到采集目录，防止后续定时刷新快照覆盖。
     */
    static void saveCache(Path captureDirectory, AiReport report) throws IOException {
        if (captureDirectory == null || report == null) {
            return;
        }
        StringBuilder data = new StringBuilder();
        data.append("model=").append(sanitizeHeader(report.model)).append('\n');
        data.append("generatedAt=").append(sanitizeHeader(report.generatedAt)).append('\n');
        data.append("status=").append(report.status).append('\n');
        data.append("error=").append(sanitizeHeader(report.errorMessage)).append('\n');
        data.append("codeStatus=").append(sanitizeHeader(report.codeStatusNote)).append('\n');
        data.append("---\n");
        data.append(report.markdown);
        if (!report.codeSnippets.isEmpty()) {
            data.append(CACHE_CODE_MARKER);
            for (int i = 0; i < report.codeSnippets.size(); i++) {
                if (i > 0) {
                    data.append(CACHE_SNIPPET_SPLIT);
                }
                OtlpBusinessCodeResolver.DecompiledSnippet snippet = report.codeSnippets.get(i);
                data.append("class=").append(sanitizeHeader(snippet.className)).append('\n');
                data.append("source=").append(sanitizeHeader(snippet.sourceLocation)).append('\n');
                data.append("methods=").append(sanitizeHeader(String.join(",", snippet.hotMethods))).append('\n');
                StringBuilder linesStr = new StringBuilder();
                for (int j = 0; j < snippet.hotLines.size(); j++) {
                    if (j > 0) {
                        linesStr.append(',');
                    }
                    linesStr.append(snippet.hotLines.get(j));
                }
                data.append("lines=").append(linesStr).append('\n');
                data.append("truncated=").append(snippet.truncated).append('\n');
                data.append("---\n");
                data.append(snippet.code);
            }
        }
        Path target = captureDirectory.resolve(CACHE_FILE_NAME);
        Path temp = Files.createTempFile(captureDirectory, "ai-cache-", ".tmp");
        try {
            Files.write(temp, data.toString().getBytes(StandardCharsets.UTF_8));
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /**
     * 读取采集目录中已缓存的 AI 分析结果（兼容不含反编译代码块的旧缓存格式）。
     */
    static AiReport loadCache(Path captureDirectory) {
        if (captureDirectory == null) {
            return null;
        }
        Path cache = captureDirectory.resolve(CACHE_FILE_NAME);
        if (!Files.isRegularFile(cache)) {
            return null;
        }
        try {
            String raw = new String(Files.readAllBytes(cache), StandardCharsets.UTF_8);
            int sep = raw.indexOf("\n---\n");
            if (sep < 0) {
                return null;
            }
            String headerBlock = raw.substring(0, sep);
            String remainder = raw.substring(sep + 5);
            String body = remainder;
            List<OtlpBusinessCodeResolver.DecompiledSnippet> snippets = Collections.emptyList();
            int codeIdx = remainder.indexOf(CACHE_CODE_MARKER);
            if (codeIdx >= 0) {
                body = remainder.substring(0, codeIdx);
                snippets = parseCachedSnippets(remainder.substring(codeIdx + CACHE_CODE_MARKER.length()));
            }
            String model = "";
            String generatedAt = "";
            boolean legacySuccess = false;
            OtlpReportExporter.AiStatus status = null;
            String error = "";
            String codeStatus = "";
            for (String line : headerBlock.split("\n")) {
                if (line.startsWith("model=")) {
                    model = line.substring(6);
                } else if (line.startsWith("generatedAt=")) {
                    generatedAt = line.substring(12);
                } else if (line.startsWith("success=")) {
                    legacySuccess = Boolean.parseBoolean(line.substring(8).trim());
                } else if (line.startsWith("status=")) {
                    status = OtlpReportExporter.AiStatus.valueOf(line.substring(7).trim());
                } else if (line.startsWith("error=")) {
                    error = line.substring(6);
                } else if (line.startsWith("codeStatus=")) {
                    codeStatus = line.substring(11);
                }
            }
            if (status == null) {
                status = legacySuccess ? OtlpReportExporter.AiStatus.COMPLETE : OtlpReportExporter.AiStatus.FAILED;
            }
            return new AiReport(model, generatedAt, status, body, error, codeStatus, snippets);
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
    }

    private static List<OtlpBusinessCodeResolver.DecompiledSnippet> parseCachedSnippets(String block) {
        if (block == null || block.trim().isEmpty()) {
            return Collections.emptyList();
        }
        List<OtlpBusinessCodeResolver.DecompiledSnippet> list = new ArrayList<OtlpBusinessCodeResolver.DecompiledSnippet>();
        int start = 0;
        while (start <= block.length()) {
            int next = block.indexOf(CACHE_SNIPPET_SPLIT, start);
            String part = next < 0 ? block.substring(start) : block.substring(start, next);
            int sep = part.indexOf("\n---\n");
            if (sep >= 0) {
                String hdr = part.substring(0, sep);
                String code = part.substring(sep + 5);
                String cls = "";
                String src = "";
                List<String> methods = new ArrayList<String>();
                List<Integer> lines = new ArrayList<Integer>();
                boolean truncated = false;
                for (String line : hdr.split("\n")) {
                    if (line.startsWith("class=")) {
                        cls = line.substring(6);
                    } else if (line.startsWith("source=")) {
                        src = line.substring(7);
                    } else if (line.startsWith("methods=")) {
                        String val = line.substring(8).trim();
                        if (!val.isEmpty()) {
                            for (String m : val.split(",")) {
                                if (!m.trim().isEmpty()) {
                                    methods.add(m.trim());
                                }
                            }
                        }
                    } else if (line.startsWith("lines=")) {
                        String val = line.substring(6).trim();
                        if (!val.isEmpty()) {
                            for (String ln : val.split(",")) {
                                try {
                                    lines.add(Integer.parseInt(ln.trim()));
                                } catch (NumberFormatException ignored) {
                                }
                            }
                        }
                    } else if (line.startsWith("truncated=")) {
                        truncated = Boolean.parseBoolean(line.substring(10).trim());
                    }
                }
                if (!cls.isEmpty() && !code.isEmpty()) {
                    list.add(new OtlpBusinessCodeResolver.DecompiledSnippet(cls, src, methods, lines, code, truncated));
                }
            }
            if (next < 0) {
                break;
            }
            start = next + CACHE_SNIPPET_SPLIT.length();
        }
        return list;
    }

    private static String sanitizeHeader(String value) {
        return value == null ? "" : value.replace('\r', ' ').replace('\n', ' ').trim();
    }

    /**
     * 将 AI 诊断结果渲染为内嵌 HTML 章节（所有用户输入和模型输出先经严格 HTML 转义，防止 XSS）。
     */
    static void appendSection(StringBuilder html, AiReport report) {
        if (report == null) {
            return;
        }
        html.append("<section id=\"ai-analysis\" class=\"report-section ai-section\">")
                .append("<div class=\"section-head\"><h2>AI 压测智能诊断</h2>")
                .append("<p class=\"ai-meta\"><span class=\"ai-model-badge\">")
                .append(FormatUtils.escapeHtml(report.model.isEmpty() ? "AI 模型" : report.model))
                .append("</span>");
        if (!report.generatedAt.isEmpty()) {
            html.append("<span class=\"ai-time\">生成于 ")
                    .append(FormatUtils.escapeHtml(report.generatedAt)).append("</span>");
        }
        html.append("</p></div>");
        if (report.status == OtlpReportExporter.AiStatus.FAILED) {
            html.append("<div class=\"ai-error-box\"><strong>本次 AI 压测分析未完成：</strong>")
                    .append(FormatUtils.escapeHtml(report.errorMessage.isEmpty() ? "未知错误" : report.errorMessage))
                    .append("<p class=\"trace-footnote\">基础遥测数据已完整保留，可在检查模型地址/Key 后重新触发 AI 分析。</p></div>");
            html.append("</section>");
            return;
        }
        if (report.status == OtlpReportExporter.AiStatus.PARTIAL) {
            html.append("<div class=\"ai-error-box\"><strong>本次 AI 分析仅收到部分正文：</strong>")
                    .append(FormatUtils.escapeHtml(report.errorMessage)).append("</div>");
        }
        html.append("<details class=\"ai-card\" open><summary class=\"ai-card-summary\">")
                .append("<span>诊断结论与优化建议</span><span class=\"ai-card-hint\">点击折叠 / 展开</span></summary>")
                .append("<div class=\"ai-md\">")
                .append(renderMarkdownToHtml(report.markdown))
                .append("</div></details>");
        if (!report.codeSnippets.isEmpty()) {
            appendDecompiledCodeRef(html, report);
        } else if (!report.codeStatusNote.isEmpty()) {
            html.append("<p class=\"trace-footnote\">业务代码反编译：")
                    .append(FormatUtils.escapeHtml(report.codeStatusNote)).append("</p>");
        }
        html.append("</section>");
    }

    private static void appendDecompiledCodeRef(StringBuilder html, AiReport report) {
        html.append("<details class=\"ai-code-ref\"><summary class=\"ai-code-ref-summary\">")
                .append("<span>本次反编译的业务源码（供核对 AI 结论）</span>")
                .append("<span class=\"ai-code-ref-count\">共 ").append(report.codeSnippets.size())
                .append(" 个热点类</span></summary><div class=\"ai-code-ref-body\">");
        if (!report.codeStatusNote.isEmpty()) {
            html.append("<p class=\"trace-footnote\">")
                    .append(FormatUtils.escapeHtml(report.codeStatusNote)).append("</p>");
        }
        for (OtlpBusinessCodeResolver.DecompiledSnippet snippet : report.codeSnippets) {
            html.append("<details class=\"ai-code-item\"><summary class=\"ai-code-item-summary\">")
                    .append("<code class=\"ai-code-class\">").append(FormatUtils.escapeHtml(snippet.className))
                    .append("</code>");
            if (!snippet.hotMethods.isEmpty()) {
                html.append("<span class=\"ai-code-methods\">热点方法：")
                        .append(FormatUtils.escapeHtml(String.join(", ", snippet.hotMethods)))
                        .append("</span>");
            }
            if (snippet.truncated) {
                html.append("<span class=\"ai-code-tag\">已聚焦热点</span>");
            }
            html.append("</summary><div class=\"ai-code-item-body\">")
                    .append("<p class=\"ai-code-source\">字节码来源：<code>")
                    .append(FormatUtils.escapeHtml(snippet.sourceLocation)).append("</code>");
            if (!snippet.hotLines.isEmpty()) {
                html.append(" · 压测命中行号：");
                for (int i = 0; i < snippet.hotLines.size(); i++) {
                    if (i > 0) {
                        html.append("、");
                    }
                    html.append(snippet.hotLines.get(i));
                }
            }
            html.append("</p><pre class=\"ai-code ai-decompiled-pre\"><code>")
                    .append(FormatUtils.escapeHtml(snippet.code))
                    .append("</code></pre></div></details>");
        }
        html.append("</div></details>");
    }

    /**
     * 轻量零依赖 Markdown → HTML 渲染器（支持标题、列表、表格、围栏代码块、加粗、行内代码与 P0/P1/P2 徽标）。
     */
    static String renderMarkdownToHtml(String markdown) {
        if (markdown == null || markdown.trim().isEmpty()) {
            return "";
        }
        String normalized = markdown.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = normalized.split("\n", -1);
        StringBuilder out = new StringBuilder(normalized.length() + 512);
        boolean inCode = false;
        boolean inUl = false;
        boolean inOl = false;
        List<String> tableLines = new ArrayList<String>();

        for (int i = 0; i < lines.length; i++) {
            String rawLine = lines[i];
            String trimmed = rawLine.trim();

            if (inCode) {
                if (trimmed.startsWith("```")) {
                    out.append("</code></pre>");
                    inCode = false;
                } else {
                    out.append(FormatUtils.escapeHtml(rawLine)).append('\n');
                }
                continue;
            }

            if (trimmed.startsWith("|") && trimmed.endsWith("|") && trimmed.length() > 2) {
                if (inUl) {
                    out.append("</ul>");
                    inUl = false;
                }
                if (inOl) {
                    out.append("</ol>");
                    inOl = false;
                }
                tableLines.add(trimmed);
                continue;
            } else if (!tableLines.isEmpty()) {
                flushTable(out, tableLines);
                tableLines.clear();
            }

            if (trimmed.startsWith("```")) {
                if (inUl) {
                    out.append("</ul>");
                    inUl = false;
                }
                if (inOl) {
                    out.append("</ol>");
                    inOl = false;
                }
                out.append("<pre class=\"ai-code\"><code>");
                inCode = true;
                continue;
            }

            if (trimmed.isEmpty()) {
                if (inUl) {
                    out.append("</ul>");
                    inUl = false;
                }
                if (inOl) {
                    out.append("</ol>");
                    inOl = false;
                }
                continue;
            }

            if (trimmed.startsWith("#### ")) {
                closeLists(out, inUl, inOl);
                inUl = false;
                inOl = false;
                out.append("<h4>").append(formatInline(trimmed.substring(5).trim())).append("</h4>");
            } else if (trimmed.startsWith("### ")) {
                closeLists(out, inUl, inOl);
                inUl = false;
                inOl = false;
                out.append("<h3>").append(formatInline(trimmed.substring(4).trim())).append("</h3>");
            } else if (trimmed.startsWith("## ")) {
                closeLists(out, inUl, inOl);
                inUl = false;
                inOl = false;
                out.append("<h3>").append(formatInline(trimmed.substring(3).trim())).append("</h3>");
            } else if (trimmed.startsWith("# ")) {
                closeLists(out, inUl, inOl);
                inUl = false;
                inOl = false;
                out.append("<h3>").append(formatInline(trimmed.substring(2).trim())).append("</h3>");
            } else if (trimmed.startsWith("- ") || trimmed.startsWith("* ")) {
                if (inOl) {
                    out.append("</ol>");
                    inOl = false;
                }
                if (!inUl) {
                    out.append("<ul>");
                    inUl = true;
                }
                out.append("<li>").append(formatInline(trimmed.substring(2).trim())).append("</li>");
            } else if (ORDERED_ITEM.matcher(trimmed).matches()) {
                if (inUl) {
                    out.append("</ul>");
                    inUl = false;
                }
                if (!inOl) {
                    out.append("<ol>");
                    inOl = true;
                }
                Matcher m = ORDERED_ITEM.matcher(trimmed);
                if (m.matches()) {
                    out.append("<li>").append(formatInline(m.group(1).trim())).append("</li>");
                }
            } else if (trimmed.startsWith("> ")) {
                closeLists(out, inUl, inOl);
                inUl = false;
                inOl = false;
                out.append("<blockquote>").append(formatInline(trimmed.substring(2).trim())).append("</blockquote>");
            } else if ("---".equals(trimmed) || "***".equals(trimmed)) {
                closeLists(out, inUl, inOl);
                inUl = false;
                inOl = false;
                out.append("<hr>");
            } else {
                closeLists(out, inUl, inOl);
                inUl = false;
                inOl = false;
                out.append("<p>").append(formatInline(trimmed)).append("</p>");
            }
        }
        if (inCode) {
            out.append("</code></pre>");
        }
        if (!tableLines.isEmpty()) {
            flushTable(out, tableLines);
        }
        closeLists(out, inUl, inOl);
        return out.toString();
    }

    private static void closeLists(StringBuilder out, boolean inUl, boolean inOl) {
        if (inUl) {
            out.append("</ul>");
        }
        if (inOl) {
            out.append("</ol>");
        }
    }

    private static void flushTable(StringBuilder out, List<String> rows) {
        if (rows.size() < 2) {
            for (String row : rows) {
                out.append("<p>").append(formatInline(row)).append("</p>");
            }
            return;
        }
        List<String> headers = splitTableCells(rows.get(0));
        int startData = isTableDivider(rows.get(1)) ? 2 : 1;
        out.append("<div class=\"table-wrap ai-table\"><table><thead><tr>");
        for (String cell : headers) {
            out.append("<th>").append(formatInline(cell)).append("</th>");
        }
        out.append("</tr></thead><tbody>");
        for (int i = startData; i < rows.size(); i++) {
            List<String> cells = splitTableCells(rows.get(i));
            out.append("<tr>");
            for (String cell : cells) {
                out.append("<td>").append(formatInline(cell)).append("</td>");
            }
            out.append("</tr>");
        }
        out.append("</tbody></table></div>");
    }

    private static List<String> splitTableCells(String line) {
        String inner = line.substring(1, line.length() - 1);
        String[] parts = inner.split("\\|", -1);
        List<String> cells = new ArrayList<String>(parts.length);
        for (String part : parts) {
            cells.add(part.trim());
        }
        return cells;
    }

    private static boolean isTableDivider(String line) {
        String stripped = line.replace('|', ' ').replace('-', ' ').replace(':', ' ').trim();
        return stripped.isEmpty();
    }

    private static String formatInline(String raw) {
        String escaped = FormatUtils.escapeHtml(raw);
        // 先保护行内代码，避免对代码内部的 ** 或 P0 进行二次替换。
        List<String> codeTokens = new ArrayList<String>();
        Matcher codeMatcher = INLINE_CODE.matcher(escaped);
        StringBuffer afterCode = new StringBuffer();
        while (codeMatcher.find()) {
            int idx = codeTokens.size();
            codeTokens.add("<code>" + codeMatcher.group(1) + "</code>");
            codeMatcher.appendReplacement(afterCode, "\u0000CODE" + idx + "\u0000");
        }
        codeMatcher.appendTail(afterCode);

        String withBold = BOLD_TEXT.matcher(afterCode.toString()).replaceAll("<strong>$1</strong>");
        Matcher priorityMatcher = PRIORITY_TAG.matcher(withBold);
        StringBuffer afterPriority = new StringBuffer();
        while (priorityMatcher.find()) {
            String tag = priorityMatcher.group(1);
            String cls = "P0".equals(tag) ? "ai-p0" : ("P1".equals(tag) ? "ai-p1" : "ai-p2");
            priorityMatcher.appendReplacement(afterPriority, "<span class=\"ai-priority " + cls + "\">" + tag + "</span>");
        }
        priorityMatcher.appendTail(afterPriority);

        String result = afterPriority.toString();
        for (int i = 0; i < codeTokens.size(); i++) {
            result = result.replace("\u0000CODE" + i + "\u0000", codeTokens.get(i));
        }
        return result;
    }
}
