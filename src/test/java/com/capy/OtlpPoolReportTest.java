package com.capy;

import com.capy.otlp.PoolTelemetry;
import com.capy.otlp.PoolTelemetry.Measure;
import com.capy.report.OtlpLiveMetrics;
import com.capy.report.OtlpReportExporter;
import io.opentelemetry.proto.collector.metrics.v1.ExportMetricsServiceRequest;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.InstrumentationScope;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.metrics.v1.Gauge;
import io.opentelemetry.proto.metrics.v1.Metric;
import io.opentelemetry.proto.metrics.v1.NumberDataPoint;
import io.opentelemetry.proto.metrics.v1.ResourceMetrics;
import io.opentelemetry.proto.metrics.v1.ScopeMetrics;
import io.opentelemetry.proto.resource.v1.Resource;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class OtlpPoolReportTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void preservesPeaksAndSeparatesPoolsByInstanceAndKind() throws Exception {
        Path capture = folder.newFolder().toPath();
        long older = 1000000000L;
        long latest = 2000000000L;
        ExportMetricsServiceRequest batch = ExportMetricsServiceRequest.newBuilder()
                .addResourceMetrics(resource("a", metric(Measure.QUEUE,
                        point(PoolTelemetry.EXECUTOR, "1", "订单<&>", older, 9, ""),
                        point(PoolTelemetry.EXECUTOR, "1", "订单<&>", latest, 2, "")),
                        metric(Measure.CAPACITY, point(PoolTelemetry.EXECUTOR, "1", "订单<&>", latest, 10, "")),
                        metric(Measure.STATES, point(PoolTelemetry.EXECUTOR, "1", "订单<&>", latest, 3, "BLOCKED")),
                        metric(Measure.WAITERS, point(PoolTelemetry.DATABASE, "1", "orders-db", older, 4, ""),
                                point(PoolTelemetry.DATABASE, "1", "orders-db", latest, 1, ""),
                                point(PoolTelemetry.REDIS, "1", "cache", latest, 2, ""))))
                .addResourceMetrics(resource("b", metric(Measure.QUEUE,
                        point(PoolTelemetry.EXECUTOR, "1", "订单<&>", latest, 5, ""))))
                .build();
        Files.write(capture.resolve("metrics-1.pb"), batch.toByteArray());
        String html = new String(Files.readAllBytes(OtlpReportExporter.export(capture)), StandardCharsets.UTF_8);

        assertTrue(html.contains("<tr class=\"pool-row-critical\">"));
        assertTrue(html.contains("2 / 10<div class=\"pool-meter\""));
        assertTrue(html.contains("<td class=\"pool-num-warn\">9</td>"));
        assertTrue(html.contains("<span class=\"pool-state-bad\">阻塞 3</span>"));
        assertTrue(html.contains("5 / —</td><td>5</td>"));

        assertTrue(html.contains("<span title=\"a / 1\"><span class=\"pool-service\">orders</span>"
                + "<span class=\"pool-sep\"> · </span><span class=\"pool-name\">orders-db</span></span></th>"
                + "<td class=\"pool-kind\">数据库</td>"));
        assertTrue(html.contains("<td class=\"pool-num-bad\">1</td><td class=\"pool-num-bad\">4</td>"));
        assertTrue(html.contains("<span title=\"a / 1\"><span class=\"pool-service\">orders</span>"
                + "<span class=\"pool-sep\"> · </span><span class=\"pool-name\">cache</span></span></th>"
                + "<td class=\"pool-kind\">Redis</td>"));
        assertTrue(html.contains("订单&lt;&amp;&gt;"));

        assertFalse(html.contains("<th>RUNNABLE</th>"));
        assertFalse(html.contains("<th>BLOCKED</th>"));
        assertFalse(html.contains("<th>WAITING</th>"));
        assertFalse(html.contains("<th>TIMED_WAITING</th>"));

        assertTrue(html.contains("<dt>监控池数</dt><dd>4</dd>"));
        assertTrue(html.contains("<dt>高压 / 等待池</dt><dd class=\"overview-value-alert\">3</dd>"));
        assertTrue(html.contains("<dt>线程池 / 连接池</dt><dd>2 / 2</dd>"));
        assertTrue(html.indexOf("id=\"pools\"") < html.indexOf("id=\"endpoints\""));
    }

    @Test
    public void formatsUnboundedLimitsMarksDuplicateNamesAndHighlightsQueuePressure() throws Exception {
        Path capture = folder.newFolder().toPath();
        long latest = 2000000000L;
        ExportMetricsServiceRequest batch = ExportMetricsServiceRequest.newBuilder()
                .addResourceMetrics(resource("inst-1",
                        metric(Measure.CORE,
                                point(PoolTelemetry.EXECUTOR, "2", "ThreadPoolExecutor", latest, 0, ""),
                                point(PoolTelemetry.EXECUTOR, "5", "ThreadPoolExecutor", latest, 1, ""),
                                point(PoolTelemetry.EXECUTOR, "1", "probe-worker", latest, 1, "")),
                        metric(Measure.SIZE,
                                point(PoolTelemetry.EXECUTOR, "2", "ThreadPoolExecutor", latest, 0, ""),
                                point(PoolTelemetry.EXECUTOR, "5", "ThreadPoolExecutor", latest, 0, ""),
                                point(PoolTelemetry.EXECUTOR, "1", "probe-worker", latest, 1, "")),
                        metric(Measure.MAX,
                                point(PoolTelemetry.EXECUTOR, "2", "ThreadPoolExecutor", latest, Integer.MAX_VALUE, ""),
                                point(PoolTelemetry.EXECUTOR, "5", "ThreadPoolExecutor", latest, 1, ""),
                                point(PoolTelemetry.EXECUTOR, "1", "probe-worker", latest, 1, "")),
                        metric(Measure.ACTIVE,
                                point(PoolTelemetry.EXECUTOR, "1", "probe-worker", latest, 1, "")),
                        metric(Measure.IDLE,
                                point(PoolTelemetry.EXECUTOR, "1", "probe-worker", latest, 0, "")),
                        metric(Measure.QUEUE,
                                point(PoolTelemetry.EXECUTOR, "2", "ThreadPoolExecutor", latest, 2, ""),
                                point(PoolTelemetry.EXECUTOR, "1", "probe-worker", latest, 3, "")),
                        metric(Measure.CAPACITY,
                                point(PoolTelemetry.EXECUTOR, "2", "ThreadPoolExecutor", latest, -1, ""),
                                point(PoolTelemetry.EXECUTOR, "1", "probe-worker", latest, 4, ""))))
                .build();
        Files.write(capture.resolve("metrics-1.pb"), batch.toByteArray());
        String html = new String(Files.readAllBytes(OtlpReportExporter.export(capture)), StandardCharsets.UTF_8);

        assertFalse(html.contains("2147483647"));
        assertTrue(html.contains("0 / 0 / 不限"));
        assertTrue(html.contains("2 / 不限"));
        assertTrue(html.contains("<span class=\"pool-id-hint\">#2</span>"));
        assertTrue(html.contains("<span class=\"pool-id-hint\">#5</span>"));
        assertTrue(html.contains("<tr class=\"pool-row-warn\">"));
        assertTrue(html.contains("<span class=\"pool-meter-bar is-warn\" style=\"width:75.00%\"></span>"));
    }

    @Test
    public void liveMetricsKeepTheLatestJvmReadingAndRecentQueueSamples() {
        OtlpLiveMetrics live = new OtlpLiveMetrics();
        String scope = "io.opentelemetry.runtime-telemetry";
        for (long time : new long[]{100, 300, 200}) {
            ResourceMetrics resource = resource("a", metric(Measure.QUEUE,
                    point(PoolTelemetry.EXECUTOR, "2", "订单", time, time / 100, "")));
            ResourceMetrics withJvm = resource.toBuilder()
                    .addScopeMetrics(ScopeMetrics.newBuilder().setScope(InstrumentationScope.newBuilder().setName(scope))
                            .addMetrics(Metric.newBuilder().setName("jvm.cpu.recent_utilization")
                                    .setGauge(Gauge.newBuilder().addDataPoints(NumberDataPoint.newBuilder()
                                            .setTimeUnixNano(time).setAsDouble(time / 1000.0))))
                            .addMetrics(Metric.newBuilder().setName("jvm.memory.used")
                                    .setGauge(Gauge.newBuilder().addDataPoints(NumberDataPoint.newBuilder()
                                            .setTimeUnixNano(time).setAsInt(16 * 1024 * 1024)
                                            .addAttributes(attribute("jvm.memory.type", "heap"))))))
                    .build();
            live.add(ExportMetricsServiceRequest.newBuilder().addResourceMetrics(withJvm).build());
        }
        String html = live.render();
        assertTrue(html.contains("30.0%"));
        assertTrue(html.contains("16.0 MiB"));
        assertTrue(html.contains("近期样本：1、2、3"));
        assertTrue(html.contains("3 / —"));
        assertFalse(html.contains("20.0%"));
    }

    private static ResourceMetrics resource(String instance, Metric... values) {
        return ResourceMetrics.newBuilder().setResource(Resource.newBuilder()
                        .addAttributes(attribute("service.instance.id", instance))
                        .addAttributes(attribute("service.name", "orders")))
                .addScopeMetrics(ScopeMetrics.newBuilder().setScope(InstrumentationScope.newBuilder().setName(PoolTelemetry.SCOPE))
                        .addAllMetrics(java.util.Arrays.asList(values))).build();
    }

    private static Metric metric(Measure measure, NumberDataPoint... points) {
        return Metric.newBuilder().setName(measure.metric)
                .setGauge(Gauge.newBuilder().addAllDataPoints(java.util.Arrays.asList(points))).build();
    }

    private static NumberDataPoint point(String type, String id, String name, long time, long value, String state) {
        return NumberDataPoint.newBuilder().setTimeUnixNano(time).setAsInt(value)
                .addAttributes(attribute(PoolTelemetry.POOL_ID, id))
                .addAttributes(attribute(PoolTelemetry.POOL_TYPE, type))
                .addAttributes(attribute(PoolTelemetry.POOL_NAME, name))
                .addAttributes(attribute(PoolTelemetry.THREAD_STATE, state)).build();
    }

    private static KeyValue attribute(String name, String value) {
        return KeyValue.newBuilder().setKey(name).setValue(AnyValue.newBuilder().setStringValue(value)).build();
    }
}
