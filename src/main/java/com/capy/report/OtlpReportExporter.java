package com.capy.report;

import com.capy.otlp.PoolTelemetry;
import com.capy.otlp.OtlpSpanLatencies;
import com.capy.util.FormatUtils;
import io.opentelemetry.proto.collector.metrics.v1.ExportMetricsServiceRequest;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.metrics.v1.Metric;
import io.opentelemetry.proto.metrics.v1.ResourceMetrics;
import io.opentelemetry.proto.metrics.v1.ScopeMetrics;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public final class OtlpReportExporter {

    private static final int MAX_SAMPLES = 100000;

    private OtlpReportExporter() {
    }

    public static Path export(Path captureDirectory) throws IOException {
        List<Path> batches;
        try (Stream<Path> files = Files.list(captureDirectory)) {
            batches = files.filter(file -> file.getFileName().toString().endsWith(".pb"))
                    .sorted().collect(Collectors.toList());
        }
        List<OtlpSpanLatencies.Sample> routes = new ArrayList<OtlpSpanLatencies.Sample>();
        List<OtlpSpanLatencies.Sample> operations = new ArrayList<OtlpSpanLatencies.Sample>();
        OtlpTraceDetails traceDetails = new OtlpTraceDetails();
        OtlpPoolDetails poolDetails = new OtlpPoolDetails();
        Set<String> metrics = new TreeSet<String>();
        boolean limited = false;
        for (Path batch : batches) {
            String name = batch.getFileName().toString();
            try (InputStream data = Files.newInputStream(batch)) {
                if (name.startsWith("traces-")) {
                    ExportTraceServiceRequest traces = ExportTraceServiceRequest.parseFrom(data);
                    limited |= addSamples(routes, OtlpSpanLatencies.collect(traces, true));
                    limited |= addSamples(operations, OtlpSpanLatencies.collect(traces, false));
                    traceDetails.add(traces);
                } else if (name.startsWith("metrics-")) {
                    for (ResourceMetrics resource : ExportMetricsServiceRequest.parseFrom(data).getResourceMetricsList()) {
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
            }
        }

        int totalRouteSamples = routes.size();
        int routeCount = countDistinctNames(routes);
        List<OtlpSpanLatencies.Row> topRoutes = OtlpSpanLatencies.top(routes, 10);
        List<OtlpSpanLatencies.Row> topOperations = OtlpSpanLatencies.top(operations, 10);
        OtlpPoolDetails.Summary poolSummary = poolDetails.summarize();
        long maxRouteP95 = topRoutes.isEmpty() ? 0L : topRoutes.get(0).p95;
        boolean poolFirst = topRoutes.isEmpty() && topOperations.isEmpty() && poolSummary.totalCount > 0;

        StringBuilder html = new StringBuilder(16384);
        OtlpReportTemplate.appendDocumentStart(html, poolFirst);
        OtlpReportTemplate.appendOverview(
                html,
                FormatUtils.formatTimestamp(System.currentTimeMillis()),
                batches.size(),
                limited,
                MAX_SAMPLES,
                routeCount,
                totalRouteSamples,
                maxRouteP95,
                metrics.size(),
                poolSummary.totalCount,
                poolSummary.executorCount,
                poolSummary.connectionCount,
                poolSummary.pressureCount);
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
        return report;
    }

    private static boolean addSamples(List<OtlpSpanLatencies.Sample> target, List<OtlpSpanLatencies.Sample> samples) {
        int count = Math.min(MAX_SAMPLES - target.size(), samples.size());
        target.addAll(samples.subList(0, count));
        return count < samples.size();
    }

    private static int countDistinctNames(List<OtlpSpanLatencies.Sample> samples) {
        Set<String> names = new HashSet<String>();
        for (OtlpSpanLatencies.Sample sample : samples) {
            names.add(sample.name);
        }
        return names.size();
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
