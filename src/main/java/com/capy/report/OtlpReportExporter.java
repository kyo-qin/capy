package com.capy.report;

import com.capy.ai.OpenAiChatStreamClient;
import com.capy.config.AiConfig;
import com.capy.otlp.PoolTelemetry;
import com.capy.otlp.OtlpSpanLatencies;
import com.capy.util.FormatUtils;
import io.opentelemetry.proto.collector.metrics.v1.ExportMetricsServiceRequest;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.metrics.v1.Metric;
import io.opentelemetry.proto.metrics.v1.ResourceMetrics;
import io.opentelemetry.proto.metrics.v1.ScopeMetrics;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;

public final class OtlpReportExporter {

    private static final int RESERVOIR_PER_KEY = 4096;

    public enum AiStatus {
        NONE, COMPLETE, PARTIAL, FAILED, CANCELLED
    }

    /** 压测 AI 诊断结果摘要。 */
    public static final class AiCacheSummary {
        public final AiStatus status;
        public final boolean present;
        public final boolean success;
        public final String model;
        public final String generatedAt;
        public final String errorMessage;
        public final int decompiledClassCount;

        private AiCacheSummary(OtlpAiAnalyzer.AiReport report) {
            status = report == null ? AiStatus.NONE : report.status;
            present = report != null;
            success = status == AiStatus.COMPLETE;
            model = present ? report.model : "";
            generatedAt = present ? report.generatedAt : "";
            errorMessage = present ? report.errorMessage : "";
            decompiledClassCount = present ? report.codeSnippets.size() : 0;
        }
    }

    private static final class AiContext {
        final String text;
        final OtlpBusinessCodeResolver.CodeResolveResult code;

        AiContext(String text, OtlpBusinessCodeResolver.CodeResolveResult code) {
            this.text = text;
            this.code = code;
        }
    }

    public static AiCacheSummary readCachedAiSummary(Path captureDirectory) {
        return new AiCacheSummary(OtlpAiAnalyzer.loadCache(captureDirectory));
    }

    private OtlpReportExporter() {
    }

    public static Path export(Path captureDirectory) throws IOException {
        return export(captureDirectory, Collections.<String>emptyList(), Collections.<String>emptyList(), null, false, null, null, null);
    }

    public static Path export(Path captureDirectory, List<String> appPackages) throws IOException {
        return export(captureDirectory, appPackages, Collections.<String>emptyList(), null, false, null, null, null);
    }

    public static Path export(
            Path captureDirectory,
            List<String> appPackages,
            AiConfig aiConfig,
            boolean runAiAnalysis) throws IOException {
        return export(captureDirectory, appPackages, Collections.<String>emptyList(), aiConfig, runAiAnalysis, null, null, null);
    }

    public static Path export(
            Path captureDirectory,
            List<String> appPackages,
            List<String> codePaths,
            AiConfig aiConfig,
            boolean runAiAnalysis) throws IOException {
        return export(captureDirectory, appPackages, codePaths, aiConfig, runAiAnalysis, null, null, null);
    }

    public static Path export(
            Path captureDirectory,
            List<String> appPackages,
            List<String> codePaths,
            AiConfig aiConfig,
            boolean runAiAnalysis,
            Consumer<String> progressCallback) throws IOException {
        return export(captureDirectory, appPackages, codePaths, aiConfig, runAiAnalysis, null, progressCallback, null);
    }

    public static Path export(
            Path captureDirectory,
            List<String> appPackages,
            List<String> codePaths,
            AiConfig aiConfig,
            boolean runAiAnalysis,
            Consumer<String> progressCallback,
            OpenAiChatStreamClient.StreamHandle aiHandle) throws IOException {
        return export(captureDirectory, appPackages, codePaths, aiConfig, runAiAnalysis, null, progressCallback, aiHandle);
    }

    static Path export(
            Path captureDirectory,
            List<String> appPackages,
            AiConfig aiConfig,
            boolean runAiAnalysis,
            OpenAiChatStreamClient aiClient) throws IOException {
        return export(captureDirectory, appPackages, Collections.<String>emptyList(), aiConfig, runAiAnalysis, aiClient, null, null);
    }

    static Path export(
            Path captureDirectory,
            List<String> appPackages,
            List<String> codePaths,
            AiConfig aiConfig,
            boolean runAiAnalysis,
            OpenAiChatStreamClient aiClient,
            Consumer<String> progressCallback,
            OpenAiChatStreamClient.StreamHandle aiHandle) throws IOException {
        if (runAiAnalysis) {
            analyze(captureDirectory, appPackages, codePaths, aiConfig, aiClient, progressCallback, aiHandle);
        }
        return process(captureDirectory, appPackages, null, null, null, null, null, true).path;
    }

    public static AiCacheSummary analyze(
            Path captureDirectory,
            List<String> appPackages,
            List<String> codePaths,
            AiConfig aiConfig,
            Consumer<String> progressCallback,
            OpenAiChatStreamClient.StreamHandle aiHandle) throws IOException {
        return analyze(captureDirectory, appPackages, codePaths, aiConfig, null, progressCallback, aiHandle);
    }

    private static AiCacheSummary analyze(
            Path captureDirectory,
            List<String> appPackages,
            List<String> codePaths,
            AiConfig aiConfig,
            OpenAiChatStreamClient aiClient,
            Consumer<String> progressCallback,
            OpenAiChatStreamClient.StreamHandle aiHandle) throws IOException {
        return new AiCacheSummary(process(captureDirectory, appPackages, codePaths, aiConfig,
                aiClient, progressCallback, aiHandle, false).analysis);
    }

    private static final class ExportResult {
        final Path path;
        final OtlpAiAnalyzer.AiReport analysis;

        ExportResult(Path path, OtlpAiAnalyzer.AiReport analysis) {
            this.path = path;
            this.analysis = analysis;
        }
    }

    private static ExportResult process(
            Path captureDirectory,
            List<String> appPackages,
            List<String> codePaths,
            AiConfig aiConfig,
            OpenAiChatStreamClient aiClient,
            Consumer<String> progressCallback,
            OpenAiChatStreamClient.StreamHandle aiHandle,
            boolean renderReport) throws IOException {
        if (aiHandle != null && aiHandle.isCancelled()) {
            return new ExportResult(null, OtlpAiAnalyzer.cancelledReport());
        }
        List<Path> batches;
        try (Stream<Path> files = Files.list(captureDirectory)) {
            batches = files.filter(file -> isBatchFile(file.getFileName().toString()))
                    .sorted(Comparator.comparingLong((Path path) -> batchOrder(path.getFileName().toString()))
                            .thenComparing(path -> path.getFileName().toString()))
                    .collect(Collectors.toList());
        }
        if (progressCallback != null) {
            progressCallback.accept("[1/4] 正在汇总解析采集批次（共 " + batches.size() + " 批）…");
        }
        OtlpSpanLatencies.Aggregator routeAggregator = new OtlpSpanLatencies.Aggregator();
        OtlpSpanLatencies.Aggregator operationAggregator = new OtlpSpanLatencies.Aggregator();
        OtlpTraceDetails traceDetails = new OtlpTraceDetails(appPackages);
        OtlpPoolDetails poolDetails = new OtlpPoolDetails();
        OtlpLiveMetrics jvmMetrics = new OtlpLiveMetrics();
        Set<String> metrics = new TreeSet<String>();
        int processedBatches = 0;
        List<Path> traceBatches = new ArrayList<Path>();
        for (Path batch : batches) {
            if (aiHandle != null && aiHandle.isCancelled()) {
                return new ExportResult(null, OtlpAiAnalyzer.cancelledReport());
            }
            String name = batch.getFileName().toString();
            try (InputStream data = openBatch(batch)) {
                if (name.startsWith("traces-")) {
                    ExportTraceServiceRequest traces = ExportTraceServiceRequest.parseFrom(data);
                    routeAggregator.add(traces, true);
                    operationAggregator.add(traces, false);
                    traceDetails.observe(traces);
                    traceBatches.add(batch);
                } else if (name.startsWith("metrics-")) {
                    ExportMetricsServiceRequest metricBatch = ExportMetricsServiceRequest.parseFrom(data);
                    jvmMetrics.add(metricBatch);
                    for (ResourceMetrics resource : metricBatch.getResourceMetricsList()) {
                        for (ScopeMetrics scope : resource.getScopeMetricsList()) {
                            for (Metric metric : scope.getMetricsList()) {
                                metrics.add(metric.getName());
                                if (PoolTelemetry.SCOPE.equals(scope.getScope().getName())) {
                                    poolDetails.add(metric, resource.getResource().getAttributesList());
                                }
                            }
                        }
                    }
                }
                processedBatches++;
            } catch (NoSuchFileException ignored) {
                // 采集中若发生滚动淘汰，跳过已被清理的最旧批次文件。
            }
        }

        int totalRouteSamples = (int) Math.min(Integer.MAX_VALUE, routeAggregator.totalCount());
        int routeCount = routeAggregator.distinctCount();
        List<OtlpSpanLatencies.Row> topRoutes = routeAggregator.top(10);
        List<OtlpSpanLatencies.Row> topOperations = operationAggregator.top(10);
        Set<String> targetTraceIds = traceDetails.selectTargetTraces(topRoutes);
        if (!targetTraceIds.isEmpty()) {
            for (Path batch : traceBatches) {
                if (aiHandle != null && aiHandle.isCancelled()) {
                    return new ExportResult(null, OtlpAiAnalyzer.cancelledReport());
                }
                try (InputStream data = openBatch(batch)) {
                    traceDetails.addMatching(ExportTraceServiceRequest.parseFrom(data), targetTraceIds);
                } catch (NoSuchFileException ignored) {
                    // 采集中若发生滚动淘汰，跳过已被清理的最旧批次文件。
                }
            }
        }
        boolean limited = routeAggregator.isSampled() || operationAggregator.isSampled();
        OtlpPoolDetails.Summary poolSummary = poolDetails.summarize();
        long maxRouteP95 = topRoutes.isEmpty() ? 0L : topRoutes.get(0).p95;
        boolean poolFirst = topRoutes.isEmpty() && topOperations.isEmpty() && poolSummary.totalCount > 0;
        boolean hasAnyData = !topRoutes.isEmpty() || !topOperations.isEmpty()
                || poolSummary.totalCount > 0 || !metrics.isEmpty();

        if (!renderReport) {
            if (!hasAnyData || aiConfig == null || !aiConfig.isConfigured()) {
                return new ExportResult(null, null);
            }
            List<OtlpBusinessCodeResolver.HotCodeTarget> hotTargets = traceDetails.extractHotCodeTargets(
                    topRoutes, OtlpBusinessCodeResolver.DEFAULT_MAX_CLASSES);
            OtlpBusinessCodeResolver.CodeResolveResult code = OtlpBusinessCodeResolver.resolve(
                    hotTargets, appPackages, codePaths, progressCallback,
                    () -> aiHandle != null && aiHandle.isCancelled());
            AiContext context = buildAiContext(processedBatches, routeCount, totalRouteSamples, maxRouteP95,
                    topRoutes, topOperations, traceDetails, poolDetails, poolSummary, jvmMetrics, metrics.size(), code);
            OtlpAiAnalyzer.AiReport analysis = OtlpAiAnalyzer.analyze(
                    aiConfig, context.text, aiClient, context.code, progressCallback, aiHandle);
            if (aiHandle == null) {
                saveAnalysis(captureDirectory, analysis);
            } else {
                synchronized (aiHandle) {
                    if (aiHandle.isCancelled()) {
                        return new ExportResult(null, OtlpAiAnalyzer.cancelledReport());
                    }
                    saveAnalysis(captureDirectory, analysis);
                }
            }
            return new ExportResult(null, analysis);
        }

        OtlpAiAnalyzer.AiReport aiReport = OtlpAiAnalyzer.loadCache(captureDirectory);
        StringBuilder html = new StringBuilder(16384);
        OtlpReportTemplate.appendDocumentStart(html, poolFirst, aiReport != null);
        OtlpReportTemplate.appendOverview(
                html,
                FormatUtils.formatTimestamp(System.currentTimeMillis()),
                processedBatches,
                limited,
                RESERVOIR_PER_KEY,
                routeCount,
                totalRouteSamples,
                maxRouteP95,
                metrics.size(),
                poolSummary.totalCount,
                poolSummary.executorCount,
                poolSummary.connectionCount,
                poolSummary.pressureCount);
        OtlpAiAnalyzer.appendSection(html, aiReport);
        if (poolFirst) {
            poolDetails.appendTo(html, poolSummary);
            appendMetricsSection(html, metrics);
            appendEmptySection(html, "endpoints", "接口耗时", "当前采集没有 HTTP 服务端 Span。", true);
            appendEmptySection(html, "traces", "代表性慢请求调用链与快慢对比", "当前采集没有 HTTP 服务端 Span。", true);
            appendEmptySection(html, "operations", "方法与数据库操作耗时", "当前采集没有方法计时或数据库操作 Span。", true);
        } else {
            appendTable(html, "endpoints", "接口耗时", topRoutes, "当前采集没有 HTTP 服务端 Span。");
            traceDetails.appendTo(html, topRoutes);
            appendTable(html, "operations", "方法与数据库操作耗时", topOperations,
                    "当前采集没有方法计时或数据库操作 Span。");
            poolDetails.appendTo(html, poolSummary);
            appendMetricsSection(html, metrics);
        }
        OtlpReportTemplate.appendDocumentEnd(html);

        Path report = captureDirectory.resolve("analysis.html").toAbsolutePath();
        Path temp = Files.createTempFile(captureDirectory, "analysis-", ".tmp");
        try {
            Files.write(temp, html.toString().getBytes(StandardCharsets.UTF_8));
            Files.move(temp, report, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temp);
        }
        return new ExportResult(report, null);
    }

    private static void saveAnalysis(Path directory, OtlpAiAnalyzer.AiReport analysis) throws IOException {
        if (analysis == null || analysis.status == AiStatus.CANCELLED) {
            return;
        }
        OtlpAiAnalyzer.AiReport previous = OtlpAiAnalyzer.loadCache(directory);
        if (analysis.status == AiStatus.COMPLETE || previous == null || previous.status == AiStatus.FAILED
                || (analysis.status == AiStatus.PARTIAL && previous.status == AiStatus.PARTIAL)) {
            OtlpAiAnalyzer.saveCache(directory, analysis);
        }
    }

    private static AiContext buildAiContext(
            int processedBatches,
            int routeCount,
            int totalRouteSamples,
            long maxRouteP95,
            List<OtlpSpanLatencies.Row> topRoutes,
            List<OtlpSpanLatencies.Row> topOperations,
            OtlpTraceDetails traceDetails,
            OtlpPoolDetails poolDetails,
            OtlpPoolDetails.Summary poolSummary,
            OtlpLiveMetrics jvmMetrics,
            int metricCount,
            OtlpBusinessCodeResolver.CodeResolveResult codeResult) {
        StringBuilder sb = new StringBuilder(4096);
        sb.append("# Capy 压测遥测数据摘要\n\n");
        sb.append("## 采集总览\n");
        sb.append("- 已读取批次数: ").append(processedBatches).append('\n');
        sb.append("- HTTP 接口数: ").append(routeCount)
                .append(" | 总请求样本数: ").append(totalRouteSamples)
                .append(" | 最高 P95: ").append(maxRouteP95 > 0 ? OtlpSpanLatencies.millis(maxRouteP95) + " ms" : "—").append('\n');
        sb.append("- 监控池总数: ").append(poolSummary.totalCount)
                .append("（线程池 ").append(poolSummary.executorCount)
                .append(" / 连接池 ").append(poolSummary.connectionCount)
                .append(" / 高压或等待 ").append(poolSummary.pressureCount).append("）")
                .append(" | 已采集指标种数: ").append(metricCount).append("\n\n");

        if (!topRoutes.isEmpty()) {
            sb.append("## HTTP 接口耗时 Top ").append(topRoutes.size()).append("（按 P95 降序）\n");
            for (OtlpSpanLatencies.Row row : topRoutes) {
                sb.append("- ").append(shortAiField(row.name, 110))
                        .append(" | 样本=").append(row.count)
                        .append(" | P50=").append(OtlpSpanLatencies.millis(row.p50)).append("ms")
                        .append(" | P95=").append(OtlpSpanLatencies.millis(row.p95)).append("ms")
                        .append(" | P99=").append(OtlpSpanLatencies.millis(row.p99)).append("ms\n");
            }
            sb.append('\n');
        }

        StringBuilder section = new StringBuilder();
        traceDetails.appendAiContext(section, topRoutes);
        appendAiSection(sb, section, 11500);

        section.setLength(0);
        if (!topOperations.isEmpty()) {
            section.append("## 方法与数据库操作耗时 Top ").append(topOperations.size()).append("（按 P95 降序）\n");
            for (OtlpSpanLatencies.Row row : topOperations) {
                section.append("- ").append(shortAiField(row.name, 110))
                        .append(" | 样本=").append(row.count)
                        .append(" | P50=").append(OtlpSpanLatencies.millis(row.p50)).append("ms")
                        .append(" | P95=").append(OtlpSpanLatencies.millis(row.p95)).append("ms")
                        .append(" | P99=").append(OtlpSpanLatencies.millis(row.p99)).append("ms\n");
            }
            section.append('\n');
        }
        appendAiSection(sb, section, 1900);

        section.setLength(0);
        poolDetails.appendAiContext(section, poolSummary);
        appendAiSection(sb, section, 1800);
        section.setLength(0);
        jvmMetrics.appendJvmAiContext(section);
        appendAiSection(sb, section, 900);
        OtlpBusinessCodeResolver.CodeResolveResult sentCode =
                OtlpBusinessCodeResolver.appendAiContext(sb, codeResult, 9900);
        return new AiContext(sb.toString(), sentCode);
    }

    private static void appendAiSection(StringBuilder context, StringBuilder section, int budget) {
        if (section.length() <= budget) {
            context.append(section);
            return;
        }
        String notice = "（本节仅包含部分记录）\n\n";
        int end = section.lastIndexOf("\n", budget - notice.length() - 1);
        if (end >= 0) {
            context.append(section, 0, end + 1);
        }
        context.append(notice);
    }

    static String shortAiField(String value, int limit) {
        int length = Math.min(value.length(), limit);
        if (length < value.length() && Character.isHighSurrogate(value.charAt(length - 1))) {
            length--;
        }
        String text = value.substring(0, length).replace('\n', ' ').replace('\r', ' ');
        return length == value.length() ? text : text + "…";
    }

    private static boolean isBatchFile(String name) {
        return name.endsWith(".pb") || name.endsWith(".pb.gz");
    }

    private static long batchOrder(String name) {
        int dash = name.indexOf('-');
        int dot = name.indexOf('.', dash + 1);
        if (dash < 0 || dot <= dash + 1) {
            return Long.MAX_VALUE;
        }
        try {
            return Long.parseLong(name.substring(dash + 1, dot));
        } catch (NumberFormatException e) {
            return Long.MAX_VALUE;
        }
    }

    private static InputStream openBatch(Path batch) throws IOException {
        InputStream buffered = new BufferedInputStream(Files.newInputStream(batch));
        if (batch.getFileName().toString().endsWith(".gz")) {
            try {
                return new GZIPInputStream(buffered);
            } catch (IOException e) {
                buffered.close();
                throw e;
            }
        }
        return buffered;
    }

    private static void appendTable(
            StringBuilder html,
            String sectionId,
            String title,
            List<OtlpSpanLatencies.Row> rows,
            String empty) {
        if (rows.isEmpty()) {
            appendEmptySection(html, sectionId, title, empty, false);
            return;
        }
        html.append("<section id=\"").append(sectionId).append("\" class=\"report-section\">")
                .append("<h2>").append(title).append("</h2>");
        long maxP95 = 0L;
        for (OtlpSpanLatencies.Row row : rows) {
            if (row.p95 > maxP95) {
                maxP95 = row.p95;
            }
        }
        html.append("<div class=\"table-wrap\"><table class=\"latency-table\"><caption>按 P95 排序，最多显示 10 项</caption>")
                .append("<thead><tr><th>名称</th><th>样本数</th><th>P50 (ms)</th><th>P95 (ms)</th><th>P99 (ms)</th>")
                .append("<th class=\"latency-dist-col\">P95 分布</th></tr></thead><tbody>");
        for (OtlpSpanLatencies.Row row : rows) {
            String width = maxP95 > 0 ? String.format(Locale.ROOT, "%.2f", row.p95 * 100.0 / maxP95) : "0.00";
            html.append("<tr><td>").append(FormatUtils.escapeHtml(row.name)).append("</td><td>").append(row.count)
                    .append("</td><td>").append(OtlpSpanLatencies.millis(row.p50))
                    .append("</td><td>").append(OtlpSpanLatencies.millis(row.p95))
                    .append("</td><td>").append(OtlpSpanLatencies.millis(row.p99))
                    .append("</td><td><div class=\"latency-track\" aria-hidden=\"true\"><span class=\"latency-bar\" style=\"width:")
                    .append(width).append("%\"></span></div></td></tr>");
        }
        html.append("</tbody></table></div></section>");
    }

    private static void appendEmptySection(
            StringBuilder html,
            String sectionId,
            String title,
            String empty,
            boolean compact) {
        html.append("<section id=\"").append(sectionId).append("\" class=\"report-section");
        if (compact) {
            html.append(" report-section-empty");
        }
        html.append("\"><h2>").append(title).append("</h2><p class=\"empty-state\">")
                .append(empty).append("</p></section>");
    }

    private static void appendMetricsSection(StringBuilder html, Set<String> metrics) {
        html.append("<section id=\"metrics\" class=\"report-section\">");
        if (metrics.isEmpty()) {
            html.append("<h2>指标</h2><p class=\"empty-state\">当前采集没有指标记录。</p></section>");
            return;
        }
        html.append("<div class=\"section-head\"><h2>指标</h2>")
                .append("<div class=\"metric-toolbar\"><label class=\"sr-only\" for=\"metric-filter\">筛选指标名称</label>")
                .append("<input type=\"search\" id=\"metric-filter\" class=\"metric-search\" placeholder=\"输入关键字筛选指标，例如 jvm.gc\" autocomplete=\"off\">")
                .append("<span id=\"metric-count\" class=\"metric-count\">共 ").append(metrics.size()).append(" 项</span>")
                .append("</div></div>")
                .append("<ul class=\"metrics-grid\" id=\"metrics-list\">");
        for (String metric : metrics) {
            html.append("<li><code>").append(FormatUtils.escapeHtml(metric)).append("</code></li>");
        }
        html.append("</ul><p id=\"metric-empty\" class=\"empty-state\" hidden>没有匹配的指标名称。</p></section>");
    }
}
