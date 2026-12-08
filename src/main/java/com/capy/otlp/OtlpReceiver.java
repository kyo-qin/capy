package com.capy.otlp;

import com.capy.report.OtlpLiveMetrics;
import com.google.protobuf.CodedOutputStream;
import com.google.protobuf.InvalidProtocolBufferException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.opentelemetry.proto.collector.metrics.v1.ExportMetricsServiceRequest;
import io.opentelemetry.proto.collector.metrics.v1.ExportMetricsServiceResponse;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceResponse;
import io.opentelemetry.proto.metrics.v1.ResourceMetrics;
import io.opentelemetry.proto.metrics.v1.ScopeMetrics;
import io.opentelemetry.proto.trace.v1.ResourceSpans;
import io.opentelemetry.proto.trace.v1.ScopeSpans;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;

/** 接收并保存一次本地会话的 OTLP/HTTP Protobuf 批次。 */
public final class OtlpReceiver implements AutoCloseable {

    private static final String PROTOBUF = "application/x-protobuf";
    private static final String TRACES_PATH = "/v1/traces";
    private static final String METRICS_PATH = "/v1/metrics";
    private static final int MAX_BATCH_BYTES = 4 * 1024 * 1024;
    private static final long MAX_CAPTURE_BYTES = 128L * 1024 * 1024;
    private static final long MAX_CAPTURE_BATCHES = 10000L;
    private static final int MAX_LIVE_SAMPLES = 20000;
    private static final long LIVE_WINDOW_MS = 60000L;

    private final HttpServer server;
    private final int port;
    private final Path captureDirectory;
    private final PrintStream status;
    private volatile boolean running;
    private volatile CaptureStatus captureStatus = new CaptureStatus(0L, 0L, 0L, "");
    private final OtlpLiveMetrics liveMetrics = new OtlpLiveMetrics();
    private final Deque<OtlpSpanLatencies.Sample> recentRoutes = new ArrayDeque<OtlpSpanLatencies.Sample>();
    private List<OtlpSpanLatencies.Row> topRoutes = Collections.emptyList();
    private long topRoutesRefreshNanos = System.nanoTime() - TimeUnit.SECONDS.toNanos(1);
    private long savedBytes;
    private long savedBatches;

    public static final class CaptureStatus {
        public final long spanCount;
        public final long metricCount;
        public final long lastReceivedAt;
        public final String error;

        private CaptureStatus(long spanCount, long metricCount, long lastReceivedAt, String error) {
            this.spanCount = spanCount;
            this.metricCount = metricCount;
            this.lastReceivedAt = lastReceivedAt;
            this.error = error;
        }
    }

    public OtlpReceiver(int port, Path outputDirectory, PrintStream status) throws IOException {
        this.status = status;
        Files.createDirectories(outputDirectory);
        captureDirectory = Files.createTempDirectory(outputDirectory, "otlp-");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 16);
        this.port = server.getAddress().getPort();
        server.createContext(TRACES_PATH, exchange -> receive(exchange, TRACES_PATH, true));
        server.createContext(METRICS_PATH, exchange -> receive(exchange, METRICS_PATH, false));
    }

    public void start() {
        server.start();
        running = true;
    }

    public int getPort() {
        return port;
    }

    public String getEndpoint() {
        return "http://127.0.0.1:" + getPort();
    }

    public boolean isRunning() {
        return running;
    }

    public CaptureStatus getCaptureStatus() {
        return captureStatus;
    }

    public Path getCaptureDirectory() {
        return captureDirectory;
    }

    public OtlpLiveMetrics getLiveMetrics() {
        return liveMetrics;
    }

    public List<OtlpSpanLatencies.Row> getTopRoutes() {
        synchronized (recentRoutes) {
            long now = System.nanoTime();
            if (now - topRoutesRefreshNanos >= TimeUnit.SECONDS.toNanos(1)) {
                long cutoff = System.currentTimeMillis() - LIVE_WINDOW_MS;
                recentRoutes.removeIf(sample -> sample.endMillis < cutoff);
                topRoutes = OtlpSpanLatencies.top(new ArrayList<OtlpSpanLatencies.Sample>(recentRoutes), 10);
                topRoutesRefreshNanos = now;
            }
            return topRoutes;
        }
    }

    @Override
    public void close() {
        if (running) {
            running = false;
            server.stop(1);
        }
    }

    private void receive(HttpExchange exchange, String path, boolean traces) throws IOException {
        try {
            if (!path.equals(exchange.getRequestURI().getRawPath())) {
                sendError(exchange, 404, 5, "采集路径不存在");
                return;
            }
            if (!"POST".equals(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().set("Allow", "POST");
                sendError(exchange, 405, 12, "请使用 POST 发送 OTLP 数据");
                return;
            }
            String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
            String encoding = exchange.getRequestHeaders().getFirst("Content-Encoding");
            boolean gzip = "gzip".equalsIgnoreCase(encoding);
            if (contentType == null || !PROTOBUF.equalsIgnoreCase(contentType.split(";", 2)[0].trim())
                    || (encoding != null && !gzip && !"identity".equalsIgnoreCase(encoding))) {
                sendError(exchange, 415, 3, "接收端支持 Protobuf 和可选的 gzip 压缩");
                return;
            }

            byte[] data;
            int count;
            ExportTraceServiceRequest traceBatch;
            ExportMetricsServiceRequest metricBatch;
            try {
                data = readBatch(exchange, gzip);
                traceBatch = traces ? ExportTraceServiceRequest.parseFrom(data) : null;
                metricBatch = traces ? null : ExportMetricsServiceRequest.parseFrom(data);
                count = traces ? countSpans(traceBatch) : countMetrics(metricBatch);
            } catch (BatchTooLargeException e) {
                sendError(exchange, 413, 8, "采集批次解压后超过 4 MiB");
                return;
            } catch (InvalidProtocolBufferException e) {
                sendError(exchange, 400, 3, "OTLP Protobuf 数据格式无效");
                return;
            } catch (IOException e) {
                sendError(exchange, 400, 3, "无法读取 OTLP 请求体或解压 gzip 数据");
                return;
            }

            if (count > 0) {
                if (savedBytes + data.length > MAX_CAPTURE_BYTES || savedBatches >= MAX_CAPTURE_BATCHES) {
                    String message = "采集会话已达到保存上限，请启动新的采集会话";
                    updateError(message);
                    sendError(exchange, 507, 8, message);
                    return;
                }
                try {
                    saveBatch(data, traces, count);
                } catch (IOException e) {
                    String message = "保存 OTLP 批次失败：" + e.getMessage();
                    updateError(message);
                    if (status != null) {
                        status.println(message);
                    }
                    sendError(exchange, 503, 14, "Capy 暂时无法写入采集目录");
                    return;
                }
                if (traceBatch != null) {
                    List<OtlpSpanLatencies.Sample> routes = OtlpSpanLatencies.collect(traceBatch, true);
                    synchronized (recentRoutes) {
                        for (OtlpSpanLatencies.Sample sample : routes) {
                            if (recentRoutes.size() >= MAX_LIVE_SAMPLES) {
                                recentRoutes.removeFirst();
                            }
                            recentRoutes.addLast(sample);
                        }
                    }
                } else {
                    liveMetrics.add(metricBatch);
                }
            }
            byte[] response = traces
                    ? ExportTraceServiceResponse.getDefaultInstance().toByteArray()
                    : ExportMetricsServiceResponse.getDefaultInstance().toByteArray();
            send(exchange, 200, response);
        } finally {
            exchange.close();
        }
    }

    private static byte[] readBatch(HttpExchange exchange, boolean gzip) throws IOException {
        try (InputStream raw = exchange.getRequestBody();
             InputStream input = gzip ? new GZIPInputStream(raw) : raw) {
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                if (data.size() + read > MAX_BATCH_BYTES) {
                    throw new BatchTooLargeException();
                }
                data.write(buffer, 0, read);
            }
            return data.toByteArray();
        }
    }

    private static int countSpans(ExportTraceServiceRequest batch) {
        int count = 0;
        for (ResourceSpans resource : batch.getResourceSpansList()) {
            for (ScopeSpans scope : resource.getScopeSpansList()) {
                count += scope.getSpansCount();
            }
        }
        return count;
    }

    private static int countMetrics(ExportMetricsServiceRequest batch) {
        int count = 0;
        for (ResourceMetrics resource : batch.getResourceMetricsList()) {
            for (ScopeMetrics scope : resource.getScopeMetricsList()) {
                count += scope.getMetricsCount();
            }
        }
        return count;
    }

    private void saveBatch(byte[] data, boolean traces, int count) throws IOException {
        String name = (traces ? "traces-" : "metrics-") + (savedBatches + 1) + ".pb";
        Path temporary = captureDirectory.resolve(name + ".tmp");
        try {
            Files.write(temporary, data);
            Files.move(temporary, captureDirectory.resolve(name), StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary);
        }
        savedBytes += data.length;
        savedBatches++;
        CaptureStatus current = captureStatus;
        captureStatus = new CaptureStatus(current.spanCount + (traces ? count : 0),
                current.metricCount + (traces ? 0 : count), System.currentTimeMillis(), "");
        if (status != null) {
            status.printf("已保存 %s（累计 %d 个 Span、%d 条指标记录）%n",
                    name, captureStatus.spanCount, captureStatus.metricCount);
        }
    }

    private void updateError(String error) {
        CaptureStatus current = captureStatus;
        captureStatus = new CaptureStatus(current.spanCount, current.metricCount, current.lastReceivedAt, error);
    }

    private static void sendError(HttpExchange exchange, int status, int code, String message) throws IOException {
        // OTLP/HTTP 的失败响应采用 google.rpc.Status。
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        CodedOutputStream protobuf = CodedOutputStream.newInstance(body);
        protobuf.writeInt32(1, code);
        protobuf.writeString(2, message);
        protobuf.flush();
        send(exchange, status, body.toByteArray());
    }

    private static void send(HttpExchange exchange, int status, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", PROTOBUF);
        if (body.length == 0) {
            exchange.getResponseHeaders().set("Content-Length", "0");
            exchange.sendResponseHeaders(status, -1);
            return;
        }
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(body);
        }
    }

    private static final class BatchTooLargeException extends IOException {
        private static final long serialVersionUID = 1L;
    }
}
