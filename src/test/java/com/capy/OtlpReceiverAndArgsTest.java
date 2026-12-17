package com.capy;

import com.capy.config.AppConfig;
import com.capy.otlp.OtlpAgentArguments;
import com.capy.otlp.OtlpReceiver;
import com.capy.report.OtlpReportExporter;
import com.capy.report.OtlpWebServer;
import com.google.protobuf.ByteString;
import io.opentelemetry.proto.collector.metrics.v1.ExportMetricsServiceRequest;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.metrics.v1.Gauge;
import io.opentelemetry.proto.metrics.v1.Metric;
import io.opentelemetry.proto.metrics.v1.NumberDataPoint;
import io.opentelemetry.proto.metrics.v1.ResourceMetrics;
import io.opentelemetry.proto.metrics.v1.ScopeMetrics;
import io.opentelemetry.proto.trace.v1.ResourceSpans;
import io.opentelemetry.proto.trace.v1.ScopeSpans;
import io.opentelemetry.proto.trace.v1.Span;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.zip.GZIPOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class OtlpReceiverAndArgsTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void compressesAndRotatesOldestTracesWhileKeepingMetricsContinuous() throws Exception {
        Path outDir = folder.newFolder().toPath();
        // 设置极小 Trace 配额（300 字节）以验证多批写入时自动滚动淘汰而不返回 507。
        try (OtlpReceiver receiver = new OtlpReceiver(0, outDir, null, 300L)) {
            receiver.start();
            for (int i = 1; i <= 8; i++) {
                ExportTraceServiceRequest traceBatch = ExportTraceServiceRequest.newBuilder()
                        .addResourceSpans(ResourceSpans.newBuilder().addScopeSpans(ScopeSpans.newBuilder()
                                .addSpans(httpSpan("trace-batch-0000" + i, "span-00" + i, "/api/item-" + i, 50L + i * 10))))
                        .build();
                int status = postProtobuf(receiver.getEndpoint() + "/v1/traces", traceBatch.toByteArray());
                assertEquals(200, status);
            }
            for (int i = 1; i <= 2; i++) {
                ExportMetricsServiceRequest metricBatch = ExportMetricsServiceRequest.newBuilder()
                        .addResourceMetrics(ResourceMetrics.newBuilder().addScopeMetrics(ScopeMetrics.newBuilder()
                                .addMetrics(Metric.newBuilder().setName("jvm.thread.count")
                                        .setGauge(Gauge.newBuilder().addDataPoints(NumberDataPoint.newBuilder()
                                                .setTimeUnixNano(1000L * i).setAsInt(20 + i))))))
                        .build();
                int status = postProtobuf(receiver.getEndpoint() + "/v1/metrics", metricBatch.toByteArray());
                assertEquals(200, status);
            }

            OtlpReceiver.CaptureStatus status = receiver.getCaptureStatus();
            assertEquals("", status.error);
            assertEquals(8L, status.spanCount);
            assertEquals(2L, status.metricCount);
            assertTrue(status.evictedTraceBatches > 0);
            assertTrue(status.savedBytes > 0);

            Path captureDir = receiver.getCaptureDirectory();
            assertFalse(Files.exists(captureDir.resolve("traces-1.pb.gz")));
            assertTrue(Files.exists(captureDir.resolve("traces-8.pb.gz")));
            assertTrue(Files.exists(captureDir.resolve("metrics-9.pb.gz")));
            assertTrue(Files.exists(captureDir.resolve("metrics-10.pb.gz")));

            Path report = OtlpReportExporter.export(captureDir);
            assertTrue(Files.isRegularFile(report));
            String html = new String(Files.readAllBytes(report), StandardCharsets.UTF_8);
            assertTrue(html.contains("jvm.thread.count"));
        }
    }

    @Test
    public void sortsBatchesNumericallyMixesLegacyPbAndPreservesSlowestAfterLargeVolume() throws Exception {
        Path capture = folder.newFolder().toPath();
        ExportTraceServiceRequest fastBatch = ExportTraceServiceRequest.newBuilder()
                .addResourceSpans(ResourceSpans.newBuilder().addScopeSpans(ScopeSpans.newBuilder()
                        .addSpans(httpSpan("trace-fast-00002", "root---2", "/orders", 30))))
                .build();
        Span slowRoot = httpSpan("trace-slow-00010", "root--10", "/orders", 550);
        Span slowSql = Span.newBuilder()
                .setTraceId(slowRoot.getTraceId())
                .setSpanId(ByteString.copyFromUtf8("sql---10"))
                .setParentSpanId(slowRoot.getSpanId())
                .setKind(Span.SpanKind.SPAN_KIND_CLIENT)
                .setStartTimeUnixNano(10_000_001L)
                .setEndTimeUnixNano(510_000_001L)
                .addAttributes(attr("db.system.name", "mysql"))
                .addAttributes(attr("db.query.text", "SELECT * FROM orders WHERE status = ?"))
                .build();
        ExportTraceServiceRequest slowBatch = ExportTraceServiceRequest.newBuilder()
                .addResourceSpans(ResourceSpans.newBuilder().addScopeSpans(ScopeSpans.newBuilder()
                        .addSpans(slowRoot).addSpans(slowSql)))
                .build();

        Files.write(capture.resolve("traces-2.pb"), fastBatch.toByteArray());
        Files.write(capture.resolve("traces-10.pb.gz"), gzip(slowBatch.toByteArray()));

        Path report = OtlpReportExporter.export(capture);
        String html = new String(Files.readAllBytes(report), StandardCharsets.UTF_8);
        assertTrue(html.contains("550.00"));
        assertTrue(html.contains("30.00"));
        assertTrue(html.contains("SELECT * FROM orders WHERE status = ?"));
    }

    @Test
    public void buildsCompressedSampledAgentArgumentsAndParsesCliFlags() throws Exception {
        Path outDir = folder.newFolder().toPath();
        try (OtlpReceiver receiver = new OtlpReceiver(0, outDir, null)) {
            Path fakeAgent = outDir.resolve("opentelemetry-javaagent.jar");
            List<String> sampled = OtlpAgentArguments.forReceiver(receiver, fakeAgent, 0.1);
            assertTrue(sampled.contains("-Dotel.exporter.otlp.compression=gzip"));
            assertTrue(sampled.contains("-Dotel.traces.sampler=parentbased_traceidratio"));
            assertTrue(sampled.contains("-Dotel.traces.sampler.arg=0.1"));

            List<String> full = OtlpAgentArguments.forReceiver(receiver, fakeAgent, 1.0);
            assertTrue(full.contains("-Dotel.traces.sampler=parentbased_always_on"));
            assertFalse(full.contains("-Dotel.traces.sampler.arg=1.0"));

            // 常规无空格路径不包裹多余单引号，含空格路径才加单引号
            Path cleanAgent = outDir.resolve("opentelemetry-javaagent.jar");
            Path cleanExt = outDir.resolve("capy-request-stack.jar");
            Files.write(cleanExt, new byte[]{1});
            List<String> cleanArgs = OtlpAgentArguments.forReceiver(receiver, cleanAgent, 0.1);
            String expectedExtArg = "-Dotel.javaagent.extensions=" + cleanExt.toString();
            if (!cleanExt.toString().contains(" ")) {
                assertTrue(cleanArgs.contains(expectedExtArg));
            }
            Path spacedDir = outDir.resolve("dir with space");
            Files.createDirectories(spacedDir);
            Path spacedAgent = spacedDir.resolve("opentelemetry-javaagent.jar");
            Path spacedExt = spacedDir.resolve("capy-request-stack.jar");
            Files.write(spacedExt, new byte[]{1});
            List<String> spacedArgs = OtlpAgentArguments.forReceiver(receiver, spacedAgent, 0.1);
            assertTrue(spacedArgs.contains("-Dotel.javaagent.extensions='" + spacedExt.toString() + "'"));
        }

        AppConfig parsed = Main.parseArgs(new String[]{"--otlp-sample-rate", "0.25", "--otlp-max-mb", "512"});
        assertEquals(0.25, parsed.getOtlpSampleRate(), 1e-9);
        assertEquals(512L * 1024 * 1024, parsed.getOtlpMaxCaptureBytes());
        assertEquals("127.0.0.1", parsed.getOtlpWebHost());

        AppConfig loopbackCfg = Main.parseArgs(new String[]{"--otlp-web-host", "127.0.0.1", "--app-pkg", "com.foo., cn.bar"});
        assertEquals("127.0.0.1", loopbackCfg.getOtlpWebHost());
        assertEquals(Arrays.asList("com.foo", "cn.bar"), loopbackCfg.getAppPackages());

        assertInvalidArgs("--otlp-sample-rate", "0");
        assertInvalidArgs("--otlp-sample-rate", "1.5");
        assertInvalidArgs("--otlp-max-mb", "0");
        assertInvalidArgs("--otlp-web-host", "   ");
    }

    @Test
    public void webServerRestrictsLocalHostAndAuthenticatesRemoteRequests() throws Exception {
        try (OtlpWebServer local = new OtlpWebServer(0, () -> null)) {
            int port = local.getPort();
            assertTrue(sendWebRequest(port, "GET", "/live", "192.0.2.1:" + port, "").contains("403"));
            assertTrue(sendWebRequest(port, "GET", "/live", "127.0.0.1:" + port, "").contains("200"));
        }
        try {
            new OtlpWebServer("0.0.0.0", 0, () -> null, null, null, null, "").close();
            org.junit.Assert.fail("跨机访问必须配置口令");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("CAPY_OTLP_WEB_TOKEN"));
        }
        java.util.concurrent.atomic.AtomicInteger triggered = new java.util.concurrent.atomic.AtomicInteger();
        try (OtlpWebServer remote = new OtlpWebServer("0.0.0.0", 0, () -> null,
                () -> "次数 " + triggered.incrementAndGet(),
                () -> "次数 " + triggered.incrementAndGet(), null, "fixture-secret")) {
            int port = remote.getPort();
            String host = "127.0.0.1:" + port;
            String auth = "Authorization: Basic " + java.util.Base64.getEncoder().encodeToString(
                    "capy:fixture-secret".getBytes(StandardCharsets.UTF_8)) + "\r\n";
            assertTrue(sendWebRequest(port, "GET", "/report", host, "").contains("401"));
            assertTrue(sendWebRequest(port, "POST", "/analyze", host, "").contains("401"));
            assertTrue(sendWebRequest(port, "POST", "/analyze/cancel", host, "").contains("401"));
            assertTrue(sendWebRequest(port, "POST", "/analyze", host,
                    auth + "Origin: http://outside.example\r\n").contains("403"));
            assertEquals(0, triggered.get());
            assertTrue(sendWebRequest(port, "GET", "/live", host, auth).contains("200"));
            assertTrue(sendWebRequest(port, "POST", "/analyze", host, auth + "Origin: http://" + host + "\r\n").contains("200"));
            assertEquals(1, triggered.get());
        }
    }

    private static String sendWebRequest(int port, String method, String path, String hostHeader, String headers)
            throws IOException {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(3000);
            OutputStream out = socket.getOutputStream();
            String req = method + " " + path + " HTTP/1.1\r\n"
                    + "Host: " + hostHeader + "\r\n"
                    + headers + "Connection: close\r\n\r\n";
            out.write(req.getBytes(StandardCharsets.US_ASCII));
            out.flush();
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            return reader.readLine();
        }
    }

    private static void assertInvalidArgs(String... args) {
        boolean failed = false;
        try {
            Main.parseArgs(args);
        } catch (IllegalArgumentException expected) {
            failed = true;
        }
        assertTrue("预期参数应校验失败", failed);
    }

    private static int postProtobuf(String url, byte[] body) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/x-protobuf");
        try (OutputStream out = conn.getOutputStream()) {
            out.write(body);
        }
        int code = conn.getResponseCode();
        conn.disconnect();
        return code;
    }

    private static byte[] gzip(byte[] raw) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            gzip.write(raw);
        }
        return out.toByteArray();
    }

    private static Span httpSpan(String traceId, String spanId, String route, long durationMillis) {
        return Span.newBuilder()
                .setTraceId(ByteString.copyFromUtf8(traceId))
                .setSpanId(ByteString.copyFromUtf8(spanId))
                .setName("GET " + route)
                .setKind(Span.SpanKind.SPAN_KIND_SERVER)
                .setStartTimeUnixNano(1L)
                .setEndTimeUnixNano(1L + durationMillis * 1_000_000L)
                .addAttributes(attr("http.request.method", "GET"))
                .addAttributes(attr("http.route", route))
                .build();
    }

    private static KeyValue attr(String key, String value) {
        return KeyValue.newBuilder().setKey(key).setValue(AnyValue.newBuilder().setStringValue(value)).build();
    }
}
