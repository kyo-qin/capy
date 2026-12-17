package com.capy;

import com.capy.otlp.OtlpSpanLatencies;
import com.capy.report.OtlpReportExporter;
import com.google.protobuf.ByteString;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.InstrumentationScope;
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
import java.util.Arrays;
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

    @Test
    public void foldsTracesSqlAndStacksByDefault() throws Exception {
        Span root = traceRequest("request-folded--", 180).toBuilder()
                .addEvents(stackEvent(25, "java.lang.Thread.sleep(Native Method)\nHandler.run(Handler.java:42)"))
                .build();
        Span jdbc = child(root, "database", "JDBC", 90, 140).toBuilder()
                .addAttributes(attribute("db.system.name", "mysql"))
                .addAttributes(attribute("db.query.text",
                        "SELECT id, order_no, user_id, total_amount FROM orders WHERE status = ? ORDER BY id DESC"))
                .build();
        ExportTraceServiceRequest batch = ExportTraceServiceRequest.newBuilder()
                .addResourceSpans(ResourceSpans.newBuilder().addScopeSpans(ScopeSpans.newBuilder()
                        .addSpans(jdbc).addSpans(root))).build();
        Path capture = folder.newFolder().toPath();
        Files.write(capture.resolve("traces-1.pb"), batch.toByteArray());
        String report = new String(Files.readAllBytes(OtlpReportExporter.export(capture)), StandardCharsets.UTF_8);

        assertTrue(report.contains("data-trace-action=\"collapse\" aria-pressed=\"true\""));
        assertTrue(report.contains("<details class=\"request-trace\"><summary>"));
        assertFalse(report.contains("<details class=\"request-trace\" open>"));
        assertTrue(report.contains("<details class=\"sql-fold\"><summary class=\"sql-summary\">"));
        assertFalse(report.contains("<details class=\"sql-fold\" open>"));
        assertTrue(report.contains("<details class=\"stack-section\"><summary class=\"stack-section-summary\">"));
        assertFalse(report.contains("<details class=\"stack-section\" open>"));
        assertTrue(report.contains("<details class=\"stack-group\"><summary class=\"stack-meta\">"));
        assertFalse(report.contains("<details class=\"stack-group\" open>"));
        assertTrue(report.contains("子调用 1"));
        assertTrue(report.contains("SQL 1"));
        assertTrue(report.contains("线程栈 1"));
    }

    @Test
    public void highlightsBusinessFramesAndFoldsFrameworkFrames() throws Exception {
        String stack = "java.lang.Thread.sleep(Native Method)\n"
                + "com.myapp.order.OrderService.calc(OrderService.java:88)\n"
                + "com.myapp.order.OrderService$$EnhancerBySpringCGLIB$$123.calc(<generated>)\n"
                + "org.springframework.aop.framework.CglibAopProxy$DynamicAdvisedInterceptor.intercept(CglibAopProxy.java:700)\n"
                + "com.myapp.order.OrderController.submit(OrderController.java:42)\n"
                + "org.apache.catalina.core.ApplicationFilterChain.doFilter(ApplicationFilterChain.java:166)\n";
        Span root = traceRequest("request-biz-----", 180).toBuilder()
                .addEvents(stackEvent(30, stack))
                .build();
        ExportTraceServiceRequest batch = ExportTraceServiceRequest.newBuilder()
                .addResourceSpans(ResourceSpans.newBuilder().addScopeSpans(ScopeSpans.newBuilder().addSpans(root)))
                .build();
        Path capture = folder.newFolder().toPath();
        Files.write(capture.resolve("traces-1.pb"), batch.toByteArray());

        String defaultReport = new String(Files.readAllBytes(OtlpReportExporter.export(capture)), StandardCharsets.UTF_8);
        assertTrue(defaultReport.contains("业务热点：com.myapp.order.OrderService.calc(OrderService.java:88)"));
        assertTrue(defaultReport.contains("<span class=\"stack-biz-pill\">业务</span><span class=\"stack-biz-frame\">com.myapp.order.OrderService.calc(OrderService.java:88)</span>"));
        assertTrue(defaultReport.contains("<span class=\"stack-frame is-top\"><span class=\"frame-tag frame-tag-top\">栈顶</span>java.lang.Thread.sleep(Native Method)"));
        assertTrue(defaultReport.contains("<span class=\"stack-frame is-biz\"><span class=\"frame-tag frame-tag-biz\">业务</span>com.myapp.order.OrderService.calc(OrderService.java:88)"));
        assertTrue(defaultReport.contains("⋯ 已折叠 2 帧框架/JDK/代理调用"));
        assertTrue(defaultReport.contains("⋯ 已折叠 1 帧框架/JDK/代理调用"));
        assertTrue(defaultReport.contains("data-stack-mode=\"biz\""));
        assertTrue(defaultReport.contains("data-stack-mode-btn=\"full\""));

        // 显式指定业务包前缀时仅匹配给定包，排除其他未指定包
        String customReport = new String(Files.readAllBytes(
                OtlpReportExporter.export(capture, Arrays.asList("com.onlyme."))), StandardCharsets.UTF_8);
        assertFalse(customReport.contains("<span class=\"stack-frame is-biz\">"));
        assertFalse(customReport.contains("业务热点："));
    }

    @Test
    public void doesNotHideBusinessStacksBehindSpringWebMvcControllerSpan() throws Exception {
        Span root = traceRequest("spring-boot-req-", 200).toBuilder()
                .addEvents(stackEvent(45, "com.myapp.OrderService.heavyCalc(OrderService.java:66)\n"
                        + "org.springframework.web.servlet.DispatcherServlet.doDispatch(DispatcherServlet.java:1089)"))
                .build();
        Span controller = child(root, "ctrl----", "OrderController.getOrders", 1, 199);
        Span sql = child(controller, "sql-----", "SELECT orders", 120, 160).toBuilder()
                .setKind(Span.SpanKind.SPAN_KIND_CLIENT)
                .addAttributes(attribute("db.system.name", "mysql"))
                .addAttributes(attribute("db.query.text", "SELECT id FROM orders WHERE id = ?"))
                .build();
        ExportTraceServiceRequest batch = ExportTraceServiceRequest.newBuilder()
                .addResourceSpans(ResourceSpans.newBuilder()
                        .addScopeSpans(ScopeSpans.newBuilder()
                                .setScope(InstrumentationScope.newBuilder().setName("io.opentelemetry.tomcat-10.0"))
                                .addSpans(root))
                        .addScopeSpans(ScopeSpans.newBuilder()
                                .setScope(InstrumentationScope.newBuilder().setName("io.opentelemetry.spring-webmvc-6.0"))
                                .addSpans(controller))
                        .addScopeSpans(ScopeSpans.newBuilder()
                                .setScope(InstrumentationScope.newBuilder().setName("io.opentelemetry.jdbc"))
                                .addSpans(sql)))
                .build();
        Path capture = folder.newFolder().toPath();
        Files.write(capture.resolve("traces-1.pb"), batch.toByteArray());
        String report = new String(Files.readAllBytes(OtlpReportExporter.export(capture)), StandardCharsets.UTF_8);

        assertTrue("Spring MVC 包装 Span 不应遮挡业务线程栈",
                report.contains("com.myapp.OrderService.heavyCalc(OrderService.java:66)"));
        assertTrue(report.contains("业务热点：com.myapp.OrderService.heavyCalc(OrderService.java:66)"));
        assertTrue(report.contains("最大未覆盖区间 <strong>0.00 ms 至 120.00 ms</strong>，共 120.00 ms"));
    }

    @Test
    public void fallsBackToShowingStacksWhenAllSamplesFallInsideChildSpans() throws Exception {
        Span root = traceRequest("all-covered-req-", 100).toBuilder()
                .addEvents(stackEvent(50, "com.mysql.cj.NativeSession.execSQL(NativeSession.java:100)\n"
                        + "com.myapp.OrderDao.query(OrderDao.java:33)"))
                .build();
        Span sql = child(root, "sql-----", "SELECT orders", 0, 100).toBuilder()
                .setKind(Span.SpanKind.SPAN_KIND_CLIENT)
                .addAttributes(attribute("db.system.name", "mysql"))
                .addAttributes(attribute("db.query.text", "SELECT * FROM orders"))
                .build();
        ExportTraceServiceRequest batch = ExportTraceServiceRequest.newBuilder()
                .addResourceSpans(ResourceSpans.newBuilder().addScopeSpans(ScopeSpans.newBuilder()
                        .addSpans(root).addSpans(sql)))
                .build();
        Path capture = folder.newFolder().toPath();
        Files.write(capture.resolve("traces-1.pb"), batch.toByteArray());
        String report = new String(Files.readAllBytes(OtlpReportExporter.export(capture)), StandardCharsets.UTF_8);

        assertTrue(report.contains("请求线程栈（采自子调用期间）"));
        assertTrue(report.contains("com.myapp.OrderDao.query(OrderDao.java:33)"));
    }

    @Test
    public void rendersOrderedTimelineWithBreakdownCacheAndBusinessPath() throws Exception {
        String bizStack = "java.lang.Object.wait(Native Method)\n"
                + "com.myapp.pay.OrderService.calc(OrderService.java:88)\n"
                + "com.myapp.pay.OrderController.pay(OrderController.java:42)\n"
                + "org.apache.catalina.core.ApplicationFilterChain.doFilter(ApplicationFilterChain.java:166)";
        String sqlCallerStack = "com.mysql.cj.NativeSession.execSQL(NativeSession.java:100)\n"
                + "com.myapp.pay.OrderDao.query(OrderDao.java:55)\n"
                + "com.myapp.pay.OrderService.calc(OrderService.java:95)";
        Span root = traceRequest("ordered-timeline", 200).toBuilder()
                .addEvents(stackEvent(20, "BLOCKED", bizStack))
                .addEvents(stackEvent(100, "RUNNABLE", sqlCallerStack))
                .build();
        Span cache = child(root, "cache---", "GET", 40, 60).toBuilder()
                .setKind(Span.SpanKind.SPAN_KIND_CLIENT)
                .addAttributes(attribute("db.system.name", "redis"))
                .addAttributes(attribute("db.query.text", "GET pay:ord:1"))
                .build();
        Span sql = child(root, "sql-----", "SELECT orders", 60, 160).toBuilder()
                .setKind(Span.SpanKind.SPAN_KIND_CLIENT)
                .addAttributes(attribute("db.system.name", "mysql"))
                .addAttributes(attribute("db.query.text", "SELECT * FROM orders WHERE id = ?"))
                .build();
        ExportTraceServiceRequest batch = ExportTraceServiceRequest.newBuilder()
                .addResourceSpans(ResourceSpans.newBuilder().addScopeSpans(ScopeSpans.newBuilder()
                        .addSpans(root).addSpans(cache).addSpans(sql)))
                .build();
        Path capture = folder.newFolder().toPath();
        Files.write(capture.resolve("traces-1.pb"), batch.toByteArray());
        String report = new String(Files.readAllBytes(OtlpReportExporter.export(capture)), StandardCharsets.UTF_8);

        assertTrue(report.contains("耗时构成"));
        assertTrue(report.contains("未覆盖耗时"));
        assertTrue(report.contains("数据库 SQL"));
        assertTrue(report.contains("缓存"));
        assertTrue(report.contains("按时间顺序的执行剖析"));
        assertTrue(report.contains("OrderController.pay:42 → OrderService.calc:88"));
        assertTrue(report.contains("锁竞争阻塞"));
        assertTrue(report.contains("主要耗时"));
        assertTrue(report.contains("发起代码"));
        assertTrue(report.contains("OrderDao.query(OrderDao.java:55)"));
        assertTrue(report.contains("<details class=\"raw-waterfall\">"));
        assertFalse(report.contains("<details class=\"raw-waterfall\" open>"));

        // 校验业务代码段 → 缓存段 → 数据库段严格按执行时间顺序出现
        int storyStart = report.indexOf("按时间顺序的执行剖析");
        int bizIdx = report.indexOf("OrderController.pay:42 → OrderService.calc:88", storyStart);
        int cacheIdx = report.indexOf("GET pay:ord:1", storyStart);
        int dbIdx = report.indexOf("SELECT * FROM orders WHERE id = ?", storyStart);
        assertTrue("业务代码段应早于缓存段", bizIdx > storyStart && cacheIdx > bizIdx);
        assertTrue("缓存段应早于数据库段", dbIdx > cacheIdx);
    }

    private static Span.Event stackEvent(long millis, String frames) {
        return stackEvent(millis, "TIMED_WAITING", frames);
    }

    private static Span.Event stackEvent(long millis, String threadState, String frames) {
        return Span.Event.newBuilder().setName("capy.request.stack").setTimeUnixNano(1 + millis * 1000000L)
                .addAttributes(attribute("capy.stack.frames", frames))
                .addAttributes(attribute("capy.stack.thread.state", threadState))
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
