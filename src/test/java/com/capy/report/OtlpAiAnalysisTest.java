package com.capy.report;

import com.capy.ai.OpenAiChatStreamClient;
import com.capy.config.AiConfig;
import com.capy.otlp.PoolTelemetry;
import com.capy.otlp.PoolTelemetry.Measure;
import com.google.protobuf.ByteString;
import com.sun.net.httpserver.HttpServer;
import io.opentelemetry.proto.collector.metrics.v1.ExportMetricsServiceRequest;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.InstrumentationScope;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.metrics.v1.Gauge;
import io.opentelemetry.proto.metrics.v1.Metric;
import io.opentelemetry.proto.metrics.v1.NumberDataPoint;
import io.opentelemetry.proto.metrics.v1.ResourceMetrics;
import io.opentelemetry.proto.metrics.v1.ScopeMetrics;
import io.opentelemetry.proto.resource.v1.Resource;
import io.opentelemetry.proto.trace.v1.ResourceSpans;
import io.opentelemetry.proto.trace.v1.ScopeSpans;
import io.opentelemetry.proto.trace.v1.Span;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class OtlpAiAnalysisTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void attachesAiAnalysisToReportAndPreservesCacheOnSubsequentExports() throws Exception {
        AtomicInteger callCount = new AtomicInteger(0);
        AtomicReference<String> capturedRequest = new AtomicReference<String>("");
        HttpServer mockAi = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        mockAi.createContext("/v1/chat/completions", exchange -> {
            callCount.incrementAndGet();
            ByteArrayOutputStream reqBytes = new ByteArrayOutputStream();
            try (InputStream in = exchange.getRequestBody()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) != -1) {
                    reqBytes.write(buf, 0, n);
                }
            }
            capturedRequest.set(new String(reqBytes.toByteArray(), StandardCharsets.UTF_8));
            String sse = "data: {\"choices\":[{\"delta\":{\"content\":\"### 1. 压测核心结论与瓶颈定性\\n\\n"
                    + "**核心瓶颈**：P0 存在慢 SQL 与业务锁竞争。\\n"
                    + "- 重点排查 `OrderService.pay(OrderService.java:88)` 和 `SELECT * FROM pay_order`\\n"
                    + "- XSS测试 <script>alert(1)</script>\\n\\n"
                    + "### 6. 分级优化清单\\n1. P0 补充联合索引\\n2. P1 优化连接池上限\\n\"}}]}\n\n"
                    + "data: [DONE]\n\n";
            byte[] resp = sse.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=UTF-8");
            exchange.sendResponseHeaders(200, resp.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(resp);
            }
            exchange.close();
        });
        mockAi.start();
        try {
            Path capture = prepareSampleCapture();
            int port = mockAi.getAddress().getPort();
            AiConfig aiConfig = new AiConfig("http://127.0.0.1:" + port + "/v1/chat/completions",
                    "sk-test-key", "test-model");

            Path reportPath = OtlpReportExporter.export(capture, Collections.<String>emptyList(), aiConfig, true);
            String html = new String(Files.readAllBytes(reportPath), StandardCharsets.UTF_8);

            assertEquals(1, callCount.get());
            String req = capturedRequest.get();
            assertTrue("请求应包含慢接口路径", req.contains("/api/pay"));
            assertTrue("请求应包含 SQL 文本", req.contains("SELECT * FROM pay_order"));
            assertTrue("请求应包含业务线程栈行号", req.contains("OrderService.pay(OrderService.java:88)"));
            assertTrue("请求应包含池监控信息", req.contains("pay-pool"));

            assertTrue(html.contains("<a href=\"#ai-analysis\">AI 诊断</a>"));
            assertTrue(html.contains("id=\"ai-analysis\""));
            assertTrue(html.contains("test-model"));
            assertTrue(html.contains("压测核心结论与瓶颈定性"));
            assertTrue(html.contains("class=\"ai-priority ai-p0\">P0</span>"));
            assertTrue(html.contains("class=\"ai-priority ai-p1\">P1</span>"));
            assertTrue(html.contains("<code>OrderService.pay(OrderService.java:88)</code>"));
            assertFalse("AI 输出必须严格防 XSS", html.contains("<script>alert(1)</script>"));
            assertTrue(html.contains("&lt;script&gt;alert(1)&lt;/script&gt;"));

            // 模拟 Web 15 秒自动刷新（runAiAnalysis=false）：不应重调 AI，但应保留已有缓存结论
            Path refreshed = OtlpReportExporter.export(capture, Collections.<String>emptyList(), aiConfig, false);
            String refreshedHtml = new String(Files.readAllBytes(refreshed), StandardCharsets.UTF_8);
            assertEquals(1, callCount.get());
            assertTrue(refreshedHtml.contains("id=\"ai-analysis\""));
            assertTrue(refreshedHtml.contains("压测核心结论与瓶颈定性"));
        } finally {
            mockAi.stop(0);
        }
    }

    @Test
    public void degradesGracefullyWhenAiEndpointFails() throws Exception {
        HttpServer brokenAi = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        brokenAi.createContext("/v1/chat/completions", exchange -> {
            byte[] err = "{\"error\":{\"message\":\"rate limit exceeded\"}}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(500, err.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(err);
            }
            exchange.close();
        });
        brokenAi.start();
        try {
            Path capture = prepareSampleCapture();
            int port = brokenAi.getAddress().getPort();
            AiConfig aiConfig = new AiConfig("http://127.0.0.1:" + port + "/v1/chat/completions",
                    "sk-test-key", "test-model");

            Path reportPath = OtlpReportExporter.export(capture, Collections.<String>emptyList(), aiConfig, true);
            String html = new String(Files.readAllBytes(reportPath), StandardCharsets.UTF_8);

            assertTrue("AI 失败不应中断基础报告生成", html.contains("GET /api/pay"));
            assertTrue("应展示温和的失败提示", html.contains("本次 AI 压测分析未完成"));

            // 验证失败结果也会持久化到缓存，后续 Web 刷新不会把失败提示抹掉
            OtlpReportExporter.AiCacheSummary summary = OtlpReportExporter.readCachedAiSummary(capture);
            assertTrue(summary.present);
            assertFalse(summary.success);
            assertTrue(summary.errorMessage.contains("rate limit exceeded"));

            Path refreshed = OtlpReportExporter.export(capture, Collections.<String>emptyList(), aiConfig, false);
            String refreshedHtml = new String(Files.readAllBytes(refreshed), StandardCharsets.UTF_8);
            assertTrue("刷新后仍应保留 AI 失败原因，便于排查", refreshedHtml.contains("本次 AI 压测分析未完成"));
            assertTrue(refreshedHtml.contains("rate limit exceeded"));
        } finally {
            brokenAi.stop(0);
        }
    }

    @Test
    public void webServerExposesAnalyzeTriggerAndAiStatus() throws Exception {
        AtomicInteger triggered = new AtomicInteger(0);
        AtomicInteger cancelled = new AtomicInteger(0);
        try (OtlpWebServer web = new OtlpWebServer(
                "127.0.0.1",
                0,
                () -> null,
                () -> {
                    triggered.incrementAndGet();
                    return "已启动反编译与 AI 压测分析";
                },
                () -> {
                    cancelled.incrementAndGet();
                    return "已发送取消指令";
                },
                () -> new OtlpWebServer.AiWebStatus("running", "正在反编译热点业务代码"))) {
            java.net.HttpURLConnection liveConn = (java.net.HttpURLConnection)
                    new java.net.URL("http://127.0.0.1:" + web.getPort() + "/live").openConnection();
            assertEquals(200, liveConn.getResponseCode());
            String liveBody = readStream(liveConn.getInputStream());
            assertTrue(liveBody.contains("data-ai-state=\"running\""));
            assertTrue(liveBody.contains("正在反编译热点业务代码"));

            java.net.HttpURLConnection postConn = (java.net.HttpURLConnection)
                    new java.net.URL("http://127.0.0.1:" + web.getPort() + "/analyze").openConnection();
            postConn.setRequestMethod("POST");
            postConn.setDoOutput(true);
            assertEquals(200, postConn.getResponseCode());
            String postBody = readStream(postConn.getInputStream());
            assertEquals(1, triggered.get());
            assertTrue(postBody.contains("已启动反编译与 AI 压测分析"));

            java.net.HttpURLConnection cancelConn = (java.net.HttpURLConnection)
                    new java.net.URL("http://127.0.0.1:" + web.getPort() + "/analyze/cancel").openConnection();
            cancelConn.setRequestMethod("POST");
            cancelConn.setDoOutput(true);
            assertEquals(200, cancelConn.getResponseCode());
            String cancelBody = readStream(cancelConn.getInputStream());
            assertEquals(1, cancelled.get());
            assertTrue(cancelBody.contains("已发送取消指令"));
        }
    }

    @Test
    public void retriesOnceOnTransient503AndPreservesPartialContentOnMidwayDisconnect() throws Exception {
        AiConfig aiConfig = new AiConfig("http://127.0.0.1:9999/v1/chat/completions", "sk-test", "test-model");

        // 1. 模拟首字前 503 瞬断，自动重试 1 次后成功
        final AtomicInteger attempts = new AtomicInteger(0);
        OpenAiChatStreamClient flakyClient = new OpenAiChatStreamClient() {
            @Override
            public void streamChat(
                    AiConfig cfg,
                    String systemPrompt,
                    String userPrompt,
                    StreamHandle handle,
                    StreamListener listener) throws java.io.IOException {
                if (attempts.incrementAndGet() == 1) {
                    throw new java.io.IOException("AI 接口返回 HTTP 503: service temporarily unavailable");
                }
                listener.onDelta(new StreamDelta("", "### 1. 压测核心结论\n\n重试成功定位到慢 SQL。", "stop", false));
                listener.onComplete();
            }
        };
        OtlpAiAnalyzer.AiReport retried = OtlpAiAnalyzer.analyze(aiConfig, "ctx", flakyClient, null, null, null);
        assertEquals(2, attempts.get());
        assertEquals(OtlpReportExporter.AiStatus.COMPLETE, retried.status);
        assertTrue(retried.markdown.contains("重试成功定位到慢 SQL"));

        // 2. 模拟流式吐出 >=200 字后连接中断，保留已接收正文并附中断提示
        final StringBuilder longPartial = new StringBuilder("### 1. 压测核心结论与瓶颈定性\n\n");
        for (int i = 0; i < 15; i++) {
            longPartial.append("- 订单支付接口在并发压测下存在数据库行锁与慢 SQL 放大效应，需要立刻增加联合索引。");
        }
        OpenAiChatStreamClient midwayDropClient = new OpenAiChatStreamClient() {
            @Override
            public void streamChat(
                    AiConfig cfg,
                    String systemPrompt,
                    String userPrompt,
                    StreamHandle handle,
                    StreamListener listener) throws java.io.IOException {
                listener.onDelta(new StreamDelta("", longPartial.toString(), null, false));
                throw new java.io.IOException("Connection reset");
            }
        };
        OtlpAiAnalyzer.AiReport preserved = OtlpAiAnalyzer.analyze(aiConfig, "ctx", midwayDropClient, null, null, null);
        assertEquals(OtlpReportExporter.AiStatus.PARTIAL, preserved.status);
        assertTrue(preserved.markdown.contains("数据库行锁与慢 SQL"));
        assertEquals("Connection reset", preserved.errorMessage);

        // 3. 模拟已手动取消的句柄立刻返回取消状态，不发起请求
        OpenAiChatStreamClient.StreamHandle cancelledHandle =
                new OpenAiChatStreamClient.StreamHandle();
        cancelledHandle.cancel();
        OtlpAiAnalyzer.AiReport cancelledReport =
                OtlpAiAnalyzer.analyze(aiConfig, "ctx", flakyClient, null, null, cancelledHandle);
        assertEquals(OtlpReportExporter.AiStatus.CANCELLED, cancelledReport.status);
    }

    @Test
    public void distinguishesTruncatedStreamsAndReasoningFromCompleteReports() {
        String content = "data: {\"choices\":[{\"delta\":{\"content\":\"诊断正文\"}}]}\n\n";
        assertEquals(OtlpReportExporter.AiStatus.PARTIAL, analyzeFrames(content).status);
        OtlpAiAnalyzer.AiReport limited = analyzeFrames(content
                + "data: {\"choices\":[{\"finish_reason\":\"length\"}]}\n\ndata: [DONE]\n\n");
        assertEquals(OtlpReportExporter.AiStatus.PARTIAL, limited.status);
        assertTrue(limited.errorMessage.contains("length"));
        assertEquals(OtlpReportExporter.AiStatus.PARTIAL, analyzeFrames(content
                + "data: {\"error\":{\"message\":\"中途失败\"}}\n\n").status);

        OtlpAiAnalyzer.AiReport reasoning = analyzeFrames(
                "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"仅有推理\"}}]}\n\ndata: [DONE]\n\n");
        assertEquals(OtlpReportExporter.AiStatus.FAILED, reasoning.status);
        assertTrue(reasoning.markdown.isEmpty());
        assertEquals(OtlpReportExporter.AiStatus.COMPLETE, analyzeFrames(content
                + "data: {\"choices\":[{\"finish_reason\":\"stop\"}]}\n\n").status);
    }

    private static OtlpAiAnalyzer.AiReport analyzeFrames(String response) {
        AiConfig config = new AiConfig("http://127.0.0.1:9999", "sk-test", "test-model");
        return OtlpAiAnalyzer.analyze(config, "遥测数据", new OpenAiChatStreamClient() {
            @Override
            public void streamChat(AiConfig aiConfig, String system, String user, StreamHandle handle,
                                   StreamListener listener) throws IOException {
                consumeResponseStream(new ByteArrayInputStream(response.getBytes(StandardCharsets.UTF_8)),
                        new AtomicBoolean(), listener);
            }
        });
    }

    @Test
    public void cancelsWhileModelStreamWaitsForMoreData() throws Exception {
        CountDownLatch releaseResponse = new CountDownLatch(1);
        CountDownLatch receiving = new CountDownLatch(1);
        HttpServer model = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        model.createContext("/v1/chat/completions", exchange -> {
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write("data: {\"choices\":[{\"delta\":{\"content\":\"部分正文\"}}]}\n\n"
                        .getBytes(StandardCharsets.UTF_8));
                out.flush();
                releaseResponse.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        model.start();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            AiConfig config = new AiConfig("http://127.0.0.1:" + model.getAddress().getPort() + "/v1",
                    "sk-test", "test-model");
            OpenAiChatStreamClient.StreamHandle handle = new OpenAiChatStreamClient.StreamHandle();
            Future<OtlpAiAnalyzer.AiReport> result = executor.submit(() -> OtlpAiAnalyzer.analyze(
                    config, "遥测", null, null, progress -> {
                        if (progress.startsWith("[4/4]")) {
                            receiving.countDown();
                        }
                    }, handle));
            assertTrue("应先收到模型正文", receiving.await(5, TimeUnit.SECONDS));
            handle.cancelAsync();
            assertEquals(OtlpReportExporter.AiStatus.CANCELLED, result.get(4, TimeUnit.SECONDS).status);
        } finally {
            releaseResponse.countDown();
            executor.shutdownNow();
            model.stop(0);
        }
    }

    @Test
    public void publishesFreshTelemetryAndKeepsLastCompleteAnalysisAfterCancellation() throws Exception {
        Path capture = prepareSampleCapture();
        AiConfig config = new AiConfig("http://127.0.0.1:9999", "sk-test", "test-model");
        OpenAiChatStreamClient model = new OpenAiChatStreamClient() {
            @Override
            public void streamChat(AiConfig aiConfig, String system, String user, StreamHandle handle,
                                   StreamListener listener) throws IOException {
                Span newerRequest = Span.newBuilder()
                        .setTraceId(ByteString.copyFromUtf8("trace-ai-test-02"))
                        .setSpanId(ByteString.copyFromUtf8("root---2"))
                        .setKind(Span.SpanKind.SPAN_KIND_SERVER)
                        .setName("GET /api/new")
                        .setStartTimeUnixNano(1L)
                        .setEndTimeUnixNano(15_000_001L)
                        .addAttributes(attr("http.request.method", "GET"))
                        .addAttributes(attr("http.route", "/api/new"))
                        .build();
                Files.write(capture.resolve("traces-3.pb"), ExportTraceServiceRequest.newBuilder()
                        .addResourceSpans(ResourceSpans.newBuilder()
                                .addScopeSpans(ScopeSpans.newBuilder().addSpans(newerRequest)))
                        .build().toByteArray());
                assertTrue(new String(Files.readAllBytes(OtlpReportExporter.export(capture)), StandardCharsets.UTF_8)
                        .contains("/api/new"));
                listener.onDelta(new StreamDelta("", "已完成的诊断", "stop", false));
            }
        };
        Path report = OtlpReportExporter.export(capture, Collections.emptyList(), config, true, model);
        String html = new String(Files.readAllBytes(report), StandardCharsets.UTF_8);
        assertTrue(html.contains("/api/new"));
        assertTrue(html.contains("已完成的诊断"));

        OpenAiChatStreamClient.StreamHandle cancelled = new OpenAiChatStreamClient.StreamHandle();
        cancelled.cancel();
        OtlpReportExporter.AiCacheSummary summary = OtlpReportExporter.analyze(
                capture, Collections.emptyList(), Collections.emptyList(), config, null, cancelled);
        assertEquals(OtlpReportExporter.AiStatus.CANCELLED, summary.status);
        assertTrue(OtlpReportExporter.readCachedAiSummary(capture).success);
        assertTrue(new String(Files.readAllBytes(OtlpReportExporter.export(capture)), StandardCharsets.UTF_8)
                .contains("已完成的诊断"));
    }

    private static String readStream(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream s = in) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = s.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private Path prepareSampleCapture() throws Exception {
        Path capture = folder.newFolder().toPath();
        Span root = Span.newBuilder()
                .setTraceId(ByteString.copyFromUtf8("trace-ai-test-01"))
                .setSpanId(ByteString.copyFromUtf8("root---1"))
                .setName("GET /api/pay")
                .setKind(Span.SpanKind.SPAN_KIND_SERVER)
                .setStartTimeUnixNano(1L)
                .setEndTimeUnixNano(1L + 320_000_000L)
                .addAttributes(attr("http.request.method", "GET"))
                .addAttributes(attr("http.route", "/api/pay"))
                .addEvents(Span.Event.newBuilder()
                        .setName("capy.request.stack")
                        .setTimeUnixNano(1L + 50_000_000L)
                        .addAttributes(attr("capy.stack.thread.state", "BLOCKED"))
                        .addAttributes(attr("capy.stack.frames",
                                "com.biz.pay.OrderService.pay(OrderService.java:88)\n"
                                        + "org.apache.catalina.core.ApplicationFilterChain.doFilter(ApplicationFilterChain.java:166)\n"))
                        .addAttributes(KeyValue.newBuilder().setKey("capy.stack.thread.id")
                                .setValue(AnyValue.newBuilder().setIntValue(21))))
                .build();
        Span sql = Span.newBuilder()
                .setTraceId(root.getTraceId())
                .setSpanId(ByteString.copyFromUtf8("sql----1"))
                .setParentSpanId(root.getSpanId())
                .setKind(Span.SpanKind.SPAN_KIND_CLIENT)
                .setStartTimeUnixNano(1L + 150_000_000L)
                .setEndTimeUnixNano(1L + 300_000_000L)
                .addAttributes(attr("db.system.name", "mysql"))
                .addAttributes(attr("db.query.text", "SELECT * FROM pay_order WHERE user_id = ?"))
                .build();
        ExportTraceServiceRequest traceBatch = ExportTraceServiceRequest.newBuilder()
                .addResourceSpans(ResourceSpans.newBuilder()
                        .setResource(Resource.newBuilder().addAttributes(attr("service.name", "pay-svc")))
                        .addScopeSpans(ScopeSpans.newBuilder().addSpans(root).addSpans(sql)))
                .build();
        Files.write(capture.resolve("traces-1.pb"), traceBatch.toByteArray());

        ExportMetricsServiceRequest metricBatch = ExportMetricsServiceRequest.newBuilder()
                .addResourceMetrics(ResourceMetrics.newBuilder()
                        .setResource(Resource.newBuilder()
                                .addAttributes(attr("service.name", "pay-svc"))
                                .addAttributes(attr("service.instance.id", "inst-1")))
                        .addScopeMetrics(ScopeMetrics.newBuilder()
                                .setScope(InstrumentationScope.newBuilder().setName(PoolTelemetry.SCOPE))
                                .addMetrics(Metric.newBuilder().setName(Measure.WAITERS.metric)
                                        .setGauge(Gauge.newBuilder().addDataPoints(NumberDataPoint.newBuilder()
                                                .setTimeUnixNano(1000L).setAsInt(5)
                                                .addAttributes(attr(PoolTelemetry.POOL_TYPE, PoolTelemetry.DATABASE))
                                                .addAttributes(attr(PoolTelemetry.POOL_ID, "hikari-1"))
                                                .addAttributes(attr(PoolTelemetry.POOL_NAME, "pay-pool")))))))
                .build();
        Files.write(capture.resolve("metrics-2.pb"), metricBatch.toByteArray());
        return capture;
    }

    private static KeyValue attr(String key, String value) {
        return KeyValue.newBuilder().setKey(key).setValue(AnyValue.newBuilder().setStringValue(value)).build();
    }
}
