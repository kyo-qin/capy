package com.capy;

import com.capy.otlp.OtlpSpanLatencies;
import com.capy.report.OtlpReportExporter;
import com.google.protobuf.ByteString;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.trace.v1.ResourceSpans;
import io.opentelemetry.proto.trace.v1.ScopeSpans;
import io.opentelemetry.proto.trace.v1.Span;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class OtlpLatencyReportTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void groupsHttpSpansByRouteAndRanksByP95() throws Exception {
        ExportTraceServiceRequest batch = ExportTraceServiceRequest.newBuilder()
                .addResourceSpans(ResourceSpans.newBuilder().addScopeSpans(ScopeSpans.newBuilder()
                        .addSpans(request("http.request.method", "/slow<&>", 240))
                        .addSpans(request("http.method", "/slow<&>", 100))
                        .addSpans(request("http.request.method", "/fast", 10))
                        .addSpans(Span.newBuilder().setName("background").setKind(Span.SpanKind.SPAN_KIND_INTERNAL)
                                .setStartTimeUnixNano(1).setEndTimeUnixNano(2))))
                .build();
        List<OtlpSpanLatencies.Row> rows = OtlpSpanLatencies.top(OtlpSpanLatencies.collect(batch, true), 10);
        assertEquals(2, rows.size());
        assertEquals("GET /slow<&>", rows.get(0).name);
        assertEquals(2, rows.get(0).count);
        assertEquals(100000000L, rows.get(0).p50);
        assertEquals(240000000L, rows.get(0).p95);

        Path capture = folder.newFolder().toPath();
        Files.write(capture.resolve("traces-1.pb"), batch.toByteArray());
        Files.write(capture.resolve("traces-2.pb.tmp"), new byte[]{-1});
        Path report = OtlpReportExporter.export(capture);
        assertEquals(report, OtlpReportExporter.export(capture));
        String html = new String(Files.readAllBytes(report), StandardCharsets.UTF_8);
        assertTrue(html.contains("GET /slow&lt;&amp;&gt;"));
        assertTrue(html.contains("240.00"));
        assertTrue(html.contains("background"));
        assertFalse(html.contains("GET /slow<&>"));
    }

    @Test
    public void reportShowsChildSpansFromTheSameRequest() throws Exception {
        ByteString traceId = ByteString.copyFromUtf8("request-trace-id");
        ByteString rootId = ByteString.copyFromUtf8("root----");
        ByteString methodId = ByteString.copyFromUtf8("method--");
        Span root = request("http.request.method", "/orders", 240).toBuilder()
                .setTraceId(traceId).setSpanId(rootId).build();
        Span method = Span.newBuilder().setTraceId(traceId).setSpanId(methodId).setParentSpanId(rootId)
                .setName("OrderService.list").setKind(Span.SpanKind.SPAN_KIND_INTERNAL)
                .setStartTimeUnixNano(10000001).setEndTimeUnixNano(200000001).build();
        Span sql = Span.newBuilder().setTraceId(traceId).setSpanId(ByteString.copyFromUtf8("query---"))
                .setParentSpanId(methodId).setKind(Span.SpanKind.SPAN_KIND_CLIENT)
                .setStartTimeUnixNano(20000001).setEndTimeUnixNano(170000001)
                .addAttributes(attribute("db.system.name", "postgresql"))
                .addAttributes(attribute("db.query.summary", "SELECT orders"))
                .addAttributes(attribute("db.query.text", "SELECT total FROM orders WHERE order_id < ?"))
                .addAttributes(attribute("db.statement", "旧字段"))
                .addAttributes(attribute("db.query.parameter.1", "private_data")).build();
        Span legacySql = sql.toBuilder().setSpanId(ByteString.copyFromUtf8("legacy--"))
                .clearAttributes()
                .addAttributes(attribute("db.system", "h2"))
                .addAttributes(attribute("db.statement", "SELECT price FROM products WHERE id = ?")).build();
        Span missingSql = legacySql.toBuilder().setSpanId(ByteString.copyFromUtf8("missing-"))
                .clearAttributes().addAttributes(attribute("db.system", "h2")).build();
        Span unrelated = method.toBuilder().setTraceId(ByteString.copyFromUtf8("unrelated--trace"))
                .setName("OtherService.list").build();
        ExportTraceServiceRequest batch = ExportTraceServiceRequest.newBuilder()
                .addResourceSpans(ResourceSpans.newBuilder().addScopeSpans(ScopeSpans.newBuilder()
                        .addSpans(root).addSpans(method).addSpans(sql).addSpans(legacySql)
                        .addSpans(missingSql).addSpans(unrelated))).build();
        Path capture = folder.newFolder().toPath();
        Files.write(capture.resolve("traces-1.pb"), batch.toByteArray());
        String html = new String(Files.readAllBytes(OtlpReportExporter.export(capture)), StandardCharsets.UTF_8);
        String detail = html.substring(html.indexOf("代表性慢请求调用链"), html.indexOf("方法与数据库操作耗时"));
        assertTrue(detail.contains("GET /orders"));
        assertTrue(detail.contains("只有一条可展开的请求样本"));
        assertTrue(detail.contains("OrderService.list"));
        assertTrue(detail.contains("SELECT orders"));
        assertTrue(detail.contains("SELECT total FROM orders WHERE order_id &lt; ?"));
        assertTrue(detail.contains("SELECT price FROM products WHERE id = ?"));
        assertTrue(detail.contains("未采集 SQL 文本"));
        assertTrue(detail.contains("150.00"));
        assertFalse(detail.contains("旧字段"));
        assertFalse(detail.contains("OtherService.list"));
        assertFalse(html.contains("private_data"));
    }

    @Test
    public void comparesMedianAndSlowestAndMergesOverlappingChildIntervals() throws Exception {
        Span fast = traceRequest("request-fast----", 40);
        Span typical = traceRequest("request-typical-", 100);
        Span slow = traceRequest("request-slowest-", 200);
        Span work = child(slow, "slowwork", "Slow.work", 30, 90);
        Span query = child(slow, "slow-sql", "JDBC", 70, 120).toBuilder()
                .addAttributes(attribute("db.system", "h2")).build();
        Span nested = child(work, "nested--", "Nested.work", 35, 50);
        Span detached = child(slow, "detached", "Detached.work", 0, 200).toBuilder().clearParentSpanId().build();
        ExportTraceServiceRequest batch = ExportTraceServiceRequest.newBuilder()
                .addResourceSpans(ResourceSpans.newBuilder().addScopeSpans(ScopeSpans.newBuilder()
                        .addSpans(fast).addSpans(typical).addSpans(slow)
                        .addSpans(child(typical, "typical-", "Typical.work", 10, 30))
                        .addSpans(work).addSpans(query).addSpans(nested)
                        .addSpans(child(slow, "tail----", "Tail.work", 190, 220)).addSpans(detached))).build();
        Path capture = folder.newFolder().toPath();
        Files.write(capture.resolve("traces-1.pb"), batch.toByteArray());
        String html = new String(Files.readAllBytes(OtlpReportExporter.export(capture)), StandardCharsets.UTF_8);
        String detail = html.substring(html.indexOf("代表性慢请求调用链"), html.indexOf("方法与数据库操作耗时"));
        assertTrue(detail.contains("请求耗时</th><td>100.00 ms</td><td>200.00 ms"));
        assertTrue(detail.contains("子调用覆盖时间</th><td>20.00 ms</td><td>100.00 ms"));
        assertTrue(detail.contains("未覆盖时间</th><td>80.00 ms</td><td>100.00 ms</td><td>+20.00 ms"));
        assertTrue(detail.contains("数据库调用数</th><td>0</td><td>1"));
        assertTrue(detail.contains("120.00 ms 至 190.00 ms</strong>，共 70.00 ms"));
        assertTrue(detail.contains("class=\"request-bar\" style=\"left:0.00000%;width:50.00000%"));
        assertTrue(detail.contains("class=\"request-bar\" style=\"left:0.00000%;width:100.00000%"));
        assertFalse(detail.contains("Detached.work"));
    }

    @Test
    public void displaysOnlyTheRequestStackSamplesInUncoveredIntervals() throws Exception {
        Span root = traceRequest("request-slowest-", 150).toBuilder()
                .addEvents(stackEvent(25, "java.lang.Thread.sleep(Native Method)\nHandler.run(Handler.java:42)"))
                .addEvents(stackEvent(50, "java.lang.Thread.sleep(Native Method)\nHandler.run(Handler.java:42)"))
                .addEvents(stackEvent(125, "Covered.run(Covered.java:2)"))
                .addEvents(stackEvent(200, "Outside.run(Outside.java:2)")).build();
        Span jdbc = child(root, "database", "JDBC", 100, 140);
        ExportTraceServiceRequest batch = ExportTraceServiceRequest.newBuilder()
                .addResourceSpans(ResourceSpans.newBuilder().addScopeSpans(ScopeSpans.newBuilder()
                        .addSpans(jdbc).addSpans(root))).build();
        Path capture = folder.newFolder().toPath();
        Files.write(capture.resolve("traces-1.pb"), batch.toByteArray());
        String report = new String(Files.readAllBytes(OtlpReportExporter.export(capture)), StandardCharsets.UTF_8);
        assertTrue(report.contains("未覆盖区间的请求线程栈"));
        assertTrue(report.contains("2 个样本 · 25.00 ms、50.00 ms"));
        assertTrue(report.contains("TIMED_WAITING"));
        assertTrue(report.contains("java.lang.Thread.sleep"));
        assertTrue(report.contains("class=\"stack-point\""));
        assertFalse(report.contains("Covered.run"));
        assertFalse(report.contains("Outside.run"));
    }

    private static Span.Event stackEvent(long millis, String frames) {
        return Span.Event.newBuilder().setName("capy.request.stack").setTimeUnixNano(1 + millis * 1000000L)
                .addAttributes(attribute("capy.stack.frames", frames))
                .addAttributes(attribute("capy.stack.thread.state", "TIMED_WAITING"))
                .addAttributes(KeyValue.newBuilder().setKey("capy.stack.thread.id")
                        .setValue(AnyValue.newBuilder().setIntValue(12))).build();
    }

    private static Span traceRequest(String id, long millis) {
        return request("http.request.method", "/orders", millis).toBuilder()
                .setTraceId(ByteString.copyFromUtf8(id)).setSpanId(ByteString.copyFromUtf8("root----")).build();
    }

    private static Span child(Span parent, String id, String name, long startMillis, long endMillis) {
        return Span.newBuilder().setTraceId(parent.getTraceId()).setSpanId(ByteString.copyFromUtf8(id))
                .setParentSpanId(parent.getSpanId()).setName(name).setKind(Span.SpanKind.SPAN_KIND_INTERNAL)
                .setStartTimeUnixNano(1 + startMillis * 1000000L)
                .setEndTimeUnixNano(1 + endMillis * 1000000L).build();
    }

    private static Span request(String methodKey, String route, long millis) {
        return Span.newBuilder().setName("GET").setKind(Span.SpanKind.SPAN_KIND_SERVER)
                .setStartTimeUnixNano(1).setEndTimeUnixNano(1 + millis * 1000000L)
                .addAttributes(attribute(methodKey, "GET")).addAttributes(attribute("http.route", route)).build();
    }

    private static KeyValue attribute(String name, String value) {
        return KeyValue.newBuilder().setKey(name).setValue(AnyValue.newBuilder().setStringValue(value)).build();
    }
}
