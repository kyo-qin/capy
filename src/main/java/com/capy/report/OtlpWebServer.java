package com.capy.report;

import com.capy.otlp.OtlpReceiver;
import com.capy.otlp.OtlpSpanLatencies;
import com.capy.util.FormatUtils;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Pattern;

public final class OtlpWebServer implements AutoCloseable {

    private static final Pattern LOOPBACK_HOST = Pattern.compile("(?:127\\.0\\.0\\.1|localhost)(?::[0-9]{1,5})?",
            Pattern.CASE_INSENSITIVE);
    private final HttpServer server;
    private final int port;
    private final byte[] page;
    private final Supplier<OtlpReceiver> currentCapture;
    private final ThreadPoolExecutor requests = new ThreadPoolExecutor(2, 2, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<Runnable>(16), task -> {
                Thread thread = new Thread(task, "capy-otlp-web");
                thread.setDaemon(true);
                return thread;
            });

    public OtlpWebServer(int port, Supplier<OtlpReceiver> currentCapture) throws IOException {
        this.currentCapture = currentCapture;
        page = loadPage();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 16);
        this.port = server.getAddress().getPort();
        server.setExecutor(requests);
        server.createContext("/", this::serve);
        server.start();
    }

    public String getUrl() {
        return "http://127.0.0.1:" + port;
    }

    @Override
    public void close() {
        server.stop(0);
        requests.shutdownNow();
    }

    private void serve(HttpExchange exchange) throws IOException {
        try {
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            exchange.getResponseHeaders().set("X-Frame-Options", "SAMEORIGIN");
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
            String host = exchange.getRequestHeaders().getFirst("Host");
            if (host == null || !LOOPBACK_HOST.matcher(host).matches()) {
                write(exchange, 403, "请使用本机 Web 地址。");
                return;
            }
            if (!"GET".equals(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().set("Allow", "GET");
                write(exchange, 405, "请使用 GET。");
                return;
            }
            switch (exchange.getRequestURI().getRawPath()) {
                case "/":
                    write(exchange, 200, page);
                    break;
                case "/live":
                    write(exchange, 200, renderLive(currentCapture.get()));
                    break;
                case "/report":
                    serveReport(exchange, currentCapture.get());
                    break;
                default:
                    write(exchange, 404, "页面不存在。");
                    break;
            }
        } finally {
            exchange.close();
        }
    }

    private static void serveReport(HttpExchange exchange, OtlpReceiver receiver) throws IOException {
        Path path = reportPath(receiver);
        if (path == null || !Files.isRegularFile(path)) {
            write(exchange, 404, "当前采集尚未生成报告。");
            return;
        }
        try (InputStream report = Files.newInputStream(path)) {
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream body = exchange.getResponseBody()) {
                copy(report, body);
            }
        }
    }

    private static String renderLive(OtlpReceiver receiver) throws IOException {
        if (receiver == null) {
            return "<div id=\"live-state\" data-report-version=\"\"><p class=\"empty-state\">等待 Capy 开始采集。</p></div>";
        }
        Path path = reportPath(receiver);
        long reportTime = Files.isRegularFile(path) ? Files.getLastModifiedTime(path).toMillis() : 0L;
        String version = reportTime > 0 ? receiver.getCaptureDirectory().getFileName() + "-" + reportTime : "";
        OtlpReceiver.CaptureStatus capture = receiver.getCaptureStatus();
        StringBuilder html = new StringBuilder("<div id=\"live-state\" data-report-version=\"")
                .append(FormatUtils.escapeHtml(version)).append("\">")
                .append("<dl class=\"capture-readings\"><div><dt>采集状态</dt><dd class=\"")
                .append(receiver.isRunning() ? "collecting\">采集中" : "stopped\">已停止")
                .append("</dd></div><div><dt>Span</dt><dd>").append(capture.spanCount)
                .append("</dd></div><div><dt>指标记录</dt><dd>").append(capture.metricCount)
                .append("</dd></div><div><dt>最后收到</dt><dd class=\"reading-time\">")
                .append(time(capture.lastReceivedAt)).append("</dd></div>")
                .append("<div><dt>报告快照</dt><dd class=\"reading-time\">").append(time(reportTime))
                .append("</dd></div></dl>");
        if (!capture.error.isEmpty()) {
            html.append("<p class=\"capture-error\">").append(FormatUtils.escapeHtml(capture.error)).append("</p>");
        }
        html.append("<section id=\"routes\" class=\"report-section\"><div class=\"section-head\">")
                .append("<h2>接口耗时</h2><p class=\"section-desc\">最近 60 秒 · 按 P95 排序</p></div>");
        appendRoutes(html, receiver.getTopRoutes());
        html.append("</section>").append(receiver.getLiveMetrics().render()).append("</div>");
        return html.toString();
    }

    private static void appendRoutes(StringBuilder html, List<OtlpSpanLatencies.Row> routes) {
        if (routes.isEmpty()) {
            html.append("<p class=\"empty-state\">暂未收到 HTTP 请求样本。</p>");
            return;
        }
        long max = Math.max(1L, routes.get(0).p95);
        html.append("<div class=\"table-wrap\"><table class=\"latency-table\"><thead><tr><th>接口</th><th>样本数</th>")
                .append("<th>P50 (ms)</th><th>P95 (ms)</th><th>P99 (ms)</th><th class=\"latency-dist-col\">P95 分布</th>")
                .append("</tr></thead><tbody>");
        for (OtlpSpanLatencies.Row row : routes) {
            html.append("<tr><th scope=\"row\">").append(FormatUtils.escapeHtml(row.name)).append("</th><td>")
                    .append(row.count).append("</td><td>").append(OtlpSpanLatencies.millis(row.p50))
                    .append("</td><td>").append(OtlpSpanLatencies.millis(row.p95))
                    .append("</td><td>").append(OtlpSpanLatencies.millis(row.p99))
                    .append("</td><td><div class=\"latency-track\" aria-hidden=\"true\"><span class=\"latency-bar\" style=\"width:")
                    .append(row.p95 * 100.0 / max).append("%\"></span></div></td></tr>");
        }
        html.append("</tbody></table></div>");
    }

    private static Path reportPath(OtlpReceiver receiver) {
        return receiver == null ? null : receiver.getCaptureDirectory().resolve("analysis.html");
    }

    private static String time(long millis) {
        return millis > 0 ? FormatUtils.formatTimestamp(millis) : "—";
    }

    private static byte[] loadPage() throws IOException {
        try (InputStream template = OtlpWebServer.class.getResourceAsStream("otlp-live.html")) {
            if (template == null) {
                throw new IOException("缺少遥测 Web 页面资源");
            }
            ByteArrayOutputStream content = new ByteArrayOutputStream();
            copy(template, content);
            StringBuilder css = new StringBuilder();
            OtlpReportTemplate.appendCss(css);
            return new String(content.toByteArray(), StandardCharsets.UTF_8).replace("/* CAPY_REPORT_STYLE */", css)
                    .getBytes(StandardCharsets.UTF_8);
        }
    }

    private static void copy(InputStream input, OutputStream output) throws IOException {
        byte[] buffer = new byte[8192];
        int read;
        while ((read = input.read(buffer)) != -1) {
            output.write(buffer, 0, read);
        }
    }

    private static void write(HttpExchange exchange, int status, String body) throws IOException {
        write(exchange, status, body.getBytes(StandardCharsets.UTF_8));
    }

    private static void write(HttpExchange exchange, int status, byte[] body) throws IOException {
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(body);
        }
    }
}
