package com.capy.report;

import com.capy.otlp.OtlpSpanLatencies;
import com.capy.otlp.PoolTelemetry;
import com.capy.util.FormatUtils;
import io.opentelemetry.proto.collector.metrics.v1.ExportMetricsServiceRequest;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.metrics.v1.Metric;
import io.opentelemetry.proto.metrics.v1.NumberDataPoint;
import io.opentelemetry.proto.metrics.v1.ResourceMetrics;
import io.opentelemetry.proto.metrics.v1.ScopeMetrics;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class OtlpLiveMetrics {

    private static final int MAX_JVMS = 128;
    private final OtlpPoolDetails pools = new OtlpPoolDetails(8000, true);
    private final List<JvmSample> processes = new ArrayList<JvmSample>();
    private String cachedHtml;

    public synchronized void add(ExportMetricsServiceRequest batch) {
        for (ResourceMetrics resource : batch.getResourceMetricsList()) {
            List<KeyValue> attributes = resource.getResource().getAttributesList();
            JvmSample sample = new JvmSample(OtlpSpanLatencies.attribute(attributes, "service.name"),
                    instance(attributes));
            for (ScopeMetrics scope : resource.getScopeMetricsList()) {
                for (Metric metric : scope.getMetricsList()) {
                    if (PoolTelemetry.SCOPE.equals(scope.getScope().getName())) {
                        pools.add(metric, attributes);
                    } else {
                        sample.add(metric);
                    }
                }
            }
            if (sample.hasData()) {
                updateProcess(sample);
            }
        }
        cachedHtml = null;
    }

    private void updateProcess(JvmSample sample) {
        for (JvmSample process : processes) {
            if (process.service.equals(sample.service) && process.instance.equals(sample.instance)) {
                process.cpu.update(sample.cpu);
                process.threads.update(sample.threads);
                process.heap.update(sample.heap);
                return;
            }
        }
        if (processes.size() < MAX_JVMS) {
            processes.add(sample);
        }
    }

    public synchronized String render() {
        if (cachedHtml != null) {
            return cachedHtml;
        }
        StringBuilder html = new StringBuilder();
        html.append("<section id=\"jvm\" class=\"report-section\"><h2>JVM 指标</h2>");
        if (processes.isEmpty()) {
            html.append("<p class=\"empty-state\">暂未收到 JVM 指标。</p>");
        } else {
            html.append("<div class=\"table-wrap\"><table><thead><tr><th>服务 · 实例</th><th>进程 CPU</th>")
                    .append("<th>线程数</th><th>堆内存已用</th><th>最后采样</th></tr></thead><tbody>");
            for (JvmSample process : processes) {
                html.append("<tr><th scope=\"row\">").append(FormatUtils.escapeHtml(process.service))
                        .append("<small class=\"instance-id\">").append(FormatUtils.escapeHtml(process.instance))
                        .append("</small></th><td>")
                        .append(process.cpu.time == 0 ? "—"
                                : String.format(Locale.ROOT, "%.1f%%", process.cpu.value * 100.0))
                        .append("</td><td>").append(process.threads.time == 0 ? "—" : Long.toString((long) process.threads.value))
                        .append("</td><td>").append(process.heap.time == 0 ? "—"
                                : String.format(Locale.ROOT, "%.1f MiB", process.heap.value / (1024 * 1024)))
                        .append("</td><td>").append(FormatUtils.formatTimestamp(process.latest() / 1000000))
                        .append("</td></tr>");
            }
            html.append("</tbody></table></div>");
        }
        html.append("</section>");
        pools.appendTo(html);
        cachedHtml = html.toString();
        return cachedHtml;
    }

    /**
     * 为大模型生成 JVM 运行态摘要（进程 CPU、线程数、堆内存已用）。
     */
    synchronized void appendJvmAiContext(StringBuilder sb) {
        if (processes.isEmpty()) {
            return;
        }
        sb.append("## JVM 运行态指标摘要\n");
        for (JvmSample process : processes) {
            sb.append("- ").append(process.service.isEmpty() ? "(未命名服务)" : process.service);
            if (!process.instance.isEmpty()) {
                sb.append(" [").append(process.instance).append("]");
            }
            sb.append(" | 进程CPU=").append(process.cpu.time == 0 ? "—"
                    : String.format(Locale.ROOT, "%.1f%%", process.cpu.value * 100.0));
            sb.append(" | 线程数=").append(process.threads.time == 0 ? "—"
                    : Long.toString((long) process.threads.value));
            sb.append(" | 堆内存已用=").append(process.heap.time == 0 ? "—"
                    : String.format(Locale.ROOT, "%.1f MiB", process.heap.value / (1024 * 1024)));
            sb.append('\n');
        }
        sb.append('\n');
    }

    private static String instance(List<KeyValue> attributes) {
        String id = OtlpSpanLatencies.attribute(attributes, "service.instance.id");
        if (!id.isEmpty()) {
            return id;
        }
        for (KeyValue attribute : attributes) {
            if ("process.pid".equals(attribute.getKey())) {
                return Long.toString(attribute.getValue().getIntValue());
            }
        }
        return "";
    }

    private static final class JvmSample {
        private final String service;
        private final String instance;
        private final Reading cpu = new Reading();
        private final Reading threads = new Reading();
        private final Reading heap = new Reading();

        private JvmSample(String service, String instance) {
            this.service = service;
            this.instance = instance;
        }

        private void add(Metric metric) {
            switch (metric.getName()) {
                case "jvm.cpu.recent_utilization":
                    collect(cpu, metric, "");
                    break;
                case "jvm.thread.count":
                    collect(threads, metric, "");
                    break;
                case "jvm.memory.used":
                    collect(heap, metric, "heap");
                    break;
                default:
                    break;
            }
        }

        private static void collect(Reading reading, Metric metric, String memoryType) {
            if (!metric.hasGauge() && !metric.hasSum()) {
                return;
            }
            List<NumberDataPoint> points = metric.hasGauge()
                    ? metric.getGauge().getDataPointsList() : metric.getSum().getDataPointsList();
            for (NumberDataPoint point : points) {
                if ((point.hasAsInt() || point.hasAsDouble()) && (memoryType.isEmpty()
                        || memoryType.equals(OtlpSpanLatencies.attribute(point.getAttributesList(), "jvm.memory.type")))) {
                    double value = point.hasAsInt() ? point.getAsInt() : point.getAsDouble();
                    if (point.getTimeUnixNano() >= reading.time && Double.isFinite(value)) {
                        if (point.getTimeUnixNano() > reading.time) {
                            reading.time = point.getTimeUnixNano();
                            reading.value = 0;
                        }
                        reading.value += value;
                    }
                }
            }
        }

        private long latest() {
            return Math.max(cpu.time, Math.max(threads.time, heap.time));
        }

        private boolean hasData() {
            return latest() > 0;
        }
    }

    private static final class Reading {
        private long time;
        private double value;

        private void update(Reading other) {
            if (other.time > 0 && other.time >= time) {
                time = other.time;
                value = other.value;
            }
        }
    }
}
