package com.capy.report;

import com.capy.config.AppConfig;
import com.capy.otlp.OtlpReceiver;
import com.capy.otlp.OtlpSpanLatencies;
import com.capy.util.FormatUtils;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Pattern;

public final class OtlpWebServer implements AutoCloseable {

    /**
     * Web 端展示的 AI 压测诊断状态（专有 DTO）。
     */
    public static final class AiWebStatus {
        public final String state;
        public final String message;

        public AiWebStatus(String state, String message) {
            this.state = state == null ? "idle" : state;
            this.message = message == null ? "" : message;
        }
    }

    private static final Pattern LOOPBACK_HOST = Pattern.compile("(?:127\\.0\\.0\\.1|localhost|\\[::1\\])(?::[0-9]{1,5})?",
            Pattern.CASE_INSENSITIVE);
    private final HttpServer server;
    private final String bindHost;
    private final boolean loopbackOnly;
    private final byte[] remoteCredentials;
    private final int port;
    private final byte[] page;
    private final Supplier<OtlpReceiver> currentCapture;
    private final Supplier<String> aiAnalyzeTrigger;
    private final Supplier<String> aiCancelTrigger;
    private final Supplier<AiWebStatus> aiStatusSupplier;
    private final ThreadPoolExecutor requests = new ThreadPoolExecutor(2, 4, 30L, TimeUnit.SECONDS,
            new ArrayBlockingQueue<Runnable>(32), task -> {
                Thread thread = new Thread(task, "capy-otlp-web");
                thread.setDaemon(true);
                return thread;
            });

    public OtlpWebServer(int port, Supplier<OtlpReceiver> currentCapture) throws IOException {
        this(AppConfig.DEFAULT_OTLP_WEB_HOST, port, currentCapture, null, null, null);
    }

    public OtlpWebServer(String bindHost, int port, Supplier<OtlpReceiver> currentCapture) throws IOException {
        this(bindHost, port, currentCapture, null, null, null);
    }

    public OtlpWebServer(
            String bindHost,
            int port,
            Supplier<OtlpReceiver> currentCapture,
            Supplier<String> aiAnalyzeTrigger,
            Supplier<AiWebStatus> aiStatusSupplier) throws IOException {
        this(bindHost, port, currentCapture, aiAnalyzeTrigger, null, aiStatusSupplier);
    }

    public OtlpWebServer(
            String bindHost,
            int port,
            Supplier<OtlpReceiver> currentCapture,
            Supplier<String> aiAnalyzeTrigger,
            Supplier<String> aiCancelTrigger,
            Supplier<AiWebStatus> aiStatusSupplier) throws IOException {
        this(bindHost, port, currentCapture, aiAnalyzeTrigger, aiCancelTrigger, aiStatusSupplier,
                System.getenv("CAPY_OTLP_WEB_TOKEN"));
    }

    public OtlpWebServer(
            String bindHost,
            int port,
            Supplier<OtlpReceiver> currentCapture,
            Supplier<String> aiAnalyzeTrigger,
            Supplier<String> aiCancelTrigger,
            Supplier<AiWebStatus> aiStatusSupplier,
            String remoteToken) throws IOException {
        this.bindHost = (bindHost == null || bindHost.trim().isEmpty())
                ? AppConfig.DEFAULT_OTLP_WEB_HOST : bindHost.trim();
        this.loopbackOnly = isLoopbackHost(this.bindHost);
        if (!loopbackOnly && (remoteToken == null || remoteToken.trim().isEmpty())) {
            throw new IOException("跨机访问遥测 Web 需要设置 CAPY_OTLP_WEB_TOKEN。");
        }
        this.remoteCredentials = loopbackOnly ? null : ("capy:" + remoteToken).getBytes(StandardCharsets.UTF_8);
        this.currentCapture = currentCapture;
        this.aiAnalyzeTrigger = aiAnalyzeTrigger;
        this.aiCancelTrigger = aiCancelTrigger;
        this.aiStatusSupplier = aiStatusSupplier;
        page = loadPage();
        server = HttpServer.create(new InetSocketAddress(this.bindHost, port), 32);
        this.port = server.getAddress().getPort();
        server.setExecutor(requests);
        server.createContext("/", this::serve);
        server.start();
    }

    public int getPort() {
        return port;
    }

    public String getUrl() {
        String displayHost = isWildcardHost(bindHost) ? detectLanAddress() : bindHost;
        if (displayHost.indexOf(':') >= 0 && !displayHost.startsWith("[")) {
            displayHost = "[" + displayHost + "]";
        }
        return "http://" + displayHost + ":" + port;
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
            if (loopbackOnly) {
                if (host == null || !LOOPBACK_HOST.matcher(host).matches()) {
                    write(exchange, 403, "请使用本机 Web 地址。");
                    return;
                }
            } else if (host == null || host.trim().isEmpty() || containsControlChar(host)) {
                write(exchange, 400, "请求头 Host 无效。");
                return;
            }
            if (remoteCredentials != null && !isAuthorized(exchange)) {
                exchange.getResponseHeaders().set("WWW-Authenticate", "Basic realm=\"Capy OTLP\", charset=\"UTF-8\"");
                write(exchange, 401, "请登录 Capy 遥测 Web。");
                return;
            }
            String path = exchange.getRequestURI().getRawPath();
            if ("/analyze".equals(path) || "/analyze/cancel".equals(path)) {
                if (!"POST".equals(exchange.getRequestMethod())) {
                    exchange.getResponseHeaders().set("Allow", "POST");
                    write(exchange, 405, "请使用 POST。");
                    return;
                }
                exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=UTF-8");
                String origin = exchange.getRequestHeaders().getFirst("Origin");
                if (origin != null && !origin.equalsIgnoreCase("http://" + host)
                        && !origin.equalsIgnoreCase("https://" + host)) {
                    write(exchange, 403, "仅允许由当前遥测页面发起分析。");
                    return;
                }
                if ("/analyze/cancel".equals(path)) {
                    if (aiCancelTrigger == null) {
                        write(exchange, 400, "当前未绑定 AI 取消回调。");
                        return;
                    }
                    String msg = aiCancelTrigger.get();
                    write(exchange, 200, msg == null ? "已取消 AI 分析。" : msg);
                    return;
                }
                if (aiAnalyzeTrigger == null) {
                    write(exchange, 400, "当前未绑定 AI 压测分析回调。");
                    return;
                }
                String msg = aiAnalyzeTrigger.get();
                write(exchange, 200, msg == null ? "已触发 AI 分析。" : msg);
                return;
            }
            if (!"GET".equals(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().set("Allow", "GET");
                write(exchange, 405, "请使用 GET。");
                return;
            }
            switch (path) {
                case "/":
                    write(exchange, 200, page);
                    break;
                case "/live":
                    write(exchange, 200, renderLive(currentCapture.get(),
                            aiStatusSupplier == null ? null : aiStatusSupplier.get()));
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

    private boolean isAuthorized(HttpExchange exchange) {
        String authorization = exchange.getRequestHeaders().getFirst("Authorization");
        if (authorization == null || !authorization.regionMatches(true, 0, "Basic ", 0, 6)) {
            return false;
        }
        try {
            byte[] provided = Base64.getDecoder().decode(authorization.substring(6).trim());
            return MessageDigest.isEqual(remoteCredentials, provided);
        } catch (IllegalArgumentException ignored) {
            return false;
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

    private static String renderLive(OtlpReceiver receiver, AiWebStatus aiStatus) throws IOException {
        String aiState = aiStatus == null ? "" : aiStatus.state;
        String aiMsg = aiStatus == null ? "" : aiStatus.message;
        if (receiver == null) {
            return "<div id=\"live-state\" data-report-version=\"\" data-ai-state=\""
                    + FormatUtils.escapeHtml(aiState) + "\" data-ai-message=\""
                    + FormatUtils.escapeHtml(aiMsg)
                    + "\"><p class=\"empty-state\">等待 Capy 开始采集。</p></div>";
        }
        Path path = reportPath(receiver);
        long reportTime = Files.isRegularFile(path) ? Files.getLastModifiedTime(path).toMillis() : 0L;
        long reportSize = Files.isRegularFile(path) ? Files.size(path) : 0L;
        String version = reportTime > 0
                ? receiver.getCaptureDirectory().getFileName() + "-" + reportTime + "-" + reportSize + "-" + aiState
                : "";
        OtlpReceiver.CaptureStatus capture = receiver.getCaptureStatus();
        StringBuilder html = new StringBuilder("<div id=\"live-state\" data-report-version=\"")
                .append(FormatUtils.escapeHtml(version))
                .append("\" data-ai-state=\"").append(FormatUtils.escapeHtml(aiState))
                .append("\" data-ai-message=\"").append(FormatUtils.escapeHtml(aiMsg)).append("\">")
                .append("<dl class=\"capture-readings\"><div><dt>采集状态</dt><dd class=\"")
                .append(receiver.isRunning() ? "collecting\">采集中" : "stopped\">已停止")
                .append("</dd></div><div><dt>Span</dt><dd>").append(capture.spanCount)
                .append("</dd></div><div><dt>指标记录</dt><dd>").append(capture.metricCount)
                .append("</dd></div><div><dt>最后收到</dt><dd class=\"reading-time\">")
                .append(time(capture.lastReceivedAt)).append("</dd></div>")
                .append("<div><dt>报告快照</dt><dd class=\"reading-time\">").append(time(reportTime))
                .append("</dd></div></dl>");
        html.append("<p class=\"trace-footnote\">")
                .append(String.format(Locale.ROOT, "已保留 %.1f / %.0f MiB 压缩数据",
                        capture.savedBytes / (1024.0 * 1024.0),
                        receiver.getMaxTraceBytes() / (1024.0 * 1024.0)));
        if (capture.evictedTraceBatches > 0) {
            html.append(" · 已滚动淘汰 ").append(capture.evictedTraceBatches).append(" 批最旧 Trace（指标持续记录）");
        }
        html.append("</p>");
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

    private static boolean isLoopbackHost(String host) {
        String normalized = host.trim().toLowerCase(Locale.ROOT);
        return "127.0.0.1".equals(normalized)
                || "localhost".equals(normalized)
                || "::1".equals(normalized)
                || "[::1]".equals(normalized);
    }

    private static boolean isWildcardHost(String host) {
        return "0.0.0.0".equals(host) || "*".equals(host) || "::".equals(host) || "[::]".equals(host);
    }

    private static boolean containsControlChar(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\r' || c == '\n' || c < 0x20) {
                return true;
            }
        }
        return false;
    }

    private static String detectLanAddress() {
        String fallback = null;
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces == null) {
                return "127.0.0.1";
            }
            while (interfaces.hasMoreElements()) {
                NetworkInterface iface = interfaces.nextElement();
                if (!iface.isUp() || iface.isLoopback() || iface.isVirtual()) {
                    continue;
                }
                Enumeration<InetAddress> addresses = iface.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress addr = addresses.nextElement();
                    if (!(addr instanceof Inet4Address)
                            || addr.isLoopbackAddress()
                            || addr.isAnyLocalAddress()
                            || addr.isLinkLocalAddress()) {
                        continue;
                    }
                    if (addr.isSiteLocalAddress()) {
                        return addr.getHostAddress();
                    }
                    if (fallback == null) {
                        fallback = addr.getHostAddress();
                    }
                }
            }
        } catch (SocketException ignored) {
            return "127.0.0.1";
        }
        return fallback != null ? fallback : "127.0.0.1";
    }

    private static void write(HttpExchange exchange, int status, byte[] body) throws IOException {
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(body);
        }
    }
}
