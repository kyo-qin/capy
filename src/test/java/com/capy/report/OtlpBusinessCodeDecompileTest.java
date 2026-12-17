package com.capy.report;

import com.capy.Main;
import com.capy.config.AiConfig;
import com.capy.config.AppConfig;
import com.capy.tui.AppState;
import com.google.protobuf.ByteString;
import com.sun.net.httpserver.HttpServer;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.trace.v1.ResourceSpans;
import io.opentelemetry.proto.trace.v1.ScopeSpans;
import io.opentelemetry.proto.trace.v1.Span;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 验证指定构建产物中的压测热点业务类定位、Spring Boot Fat JAR（含嵌套 BOOT-INF/lib）CFR 反编译、
 * 注入 AI 请求上下文及在 HTML 报告中默认折叠展示与缓存持久化。
 */
public class OtlpBusinessCodeDecompileTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    /**
     * 模拟真实存在全局锁竞争的业务类（用于提供真实 .class 字节码供 CFR 反编译测试）。
     */
    public static class SampleSlowPayService {
        private final Object globalPayLock = new Object();

        public long calculateDiscount(long baseAmount, int level) {
            synchronized (globalPayLock) {
                long discount = baseAmount * level / 100L;
                if (discount < 0L) {
                    throw new IllegalArgumentException("折扣金额非法");
                }
                return baseAmount - discount;
            }
        }
    }

    @Test
    public void decompilesFromSpringBootFatJarInjectsIntoAiPromptAndPersistsCache() throws Exception {
        // 1. 构造真实 Spring Boot Fat JAR（BOOT-INF/classes/...）
        Path fatJar = folder.newFile("unifypay-biz-payonline.jar").toPath();
        byte[] classBytes = loadClassBytes(SampleSlowPayService.class);
        String entryPath = "BOOT-INF/classes/" + SampleSlowPayService.class.getName().replace('.', '/') + ".class";
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(fatJar.toFile()))) {
            zos.putNextEntry(new ZipEntry(entryPath));
            zos.write(classBytes);
            zos.closeEntry();
        }

        // 2. 启动本地 Mock OpenAI 服务，捕获实际发往大模型的请求体
        AtomicReference<String> capturedRequest = new AtomicReference<String>("");
        HttpServer mockAi = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        mockAi.createContext("/v1/chat/completions", exchange -> {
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
                    + "P0 根因：`SampleSlowPayService.calculateDiscount` 使用了全局锁 `globalPayLock` 导致高并发 BLOCKED。\\n\"}}]}\n\n"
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
            Path capture = prepareCaptureWithStack(
                    SampleSlowPayService.class.getName() + ".calculateDiscount(OtlpBusinessCodeDecompileTest.java:54)\n"
                            + SampleSlowPayService.class.getName() + "$$EnhancerBySpringCGLIB$$abc123.calculateDiscount(<generated>)\n"
                            + "org.apache.catalina.core.ApplicationFilterChain.doFilter(ApplicationFilterChain.java:166)\n");
            int port = mockAi.getAddress().getPort();
            AiConfig aiConfig = new AiConfig("http://127.0.0.1:" + port + "/v1/chat/completions",
                    "sk-test-key", "test-model");

            // 3. 显式传入 Spring Boot Fat JAR 路径执行反编译 + AI 诊断
            Path reportPath = OtlpReportExporter.export(
                    capture,
                    Collections.<String>emptyList(),
                    Collections.singletonList(fatJar.toString()),
                    aiConfig,
                    true);
            String html = new String(Files.readAllBytes(reportPath), StandardCharsets.UTF_8);

            // 校验发往大模型的请求中已注入真实反编译的源码与源码级分析提示词
            String aiReq = capturedRequest.get();
            assertTrue("System Prompt 应切换为源码级分析模式", aiReq.contains("对照附带的反编译 Java 片段检查问题"));
            assertTrue("User Context 应包含反编译源码章节", aiReq.contains("热点业务代码反编译源码"));
            assertTrue("User Context 应包含反编译后的真实变量与同步锁代码", aiReq.contains("globalPayLock"));
            assertTrue("User Context 应保留中文业务异常提示", aiReq.contains("折扣金额非法"));
            assertTrue("高延迟 SQL 出现在前 14 段之后也应保留", aiReq.contains("SELECT delayed_statement"));
            assertTrue("应保留后续接口的明细", aiReq.contains("### 5."));
            assertTrue("未观测区间应保留未知归因", aiReq.contains("[未覆盖区间]"));

            // 校验 HTML 报告默认折叠展示本次反编译源码参考区
            assertTrue("HTML 应包含默认折叠的反编译源码核对区", html.contains("<details class=\"ai-code-ref\">"));
            assertFalse("反编译源码核对区默认不应展开", html.contains("<details class=\"ai-code-ref\" open>"));
            assertTrue("HTML 应包含反编译源码内容", html.contains("globalPayLock"));
            assertTrue("HTML 应展示字节码来源 JAR", html.contains("unifypay-biz-payonline.jar"));

            // 4. 模拟后续 Web 定时刷新（runAiAnalysis=false），验证缓存完整保留反编译源码区
            Path refreshed = OtlpReportExporter.export(capture, Collections.<String>emptyList(), aiConfig, false);
            String refreshedHtml = new String(Files.readAllBytes(refreshed), StandardCharsets.UTF_8);
            assertTrue("刷新报告后仍应保留反编译源码核对区", refreshedHtml.contains("<details class=\"ai-code-ref\">"));
            assertTrue("刷新报告后仍应保留反编译源码内容", refreshedHtml.contains("globalPayLock"));
        } finally {
            mockAi.stop(0);
        }
    }

    @Test
    public void decompilesFromSpecifiedNestedBootInfLibJar() throws Exception {
        // 构造嵌套业务子模块 JAR：outer-app.jar!/BOOT-INF/lib/unifypay-biz-core-1.0.jar!/.../SampleSlowPayService.class
        Path appDir = folder.newFolder("target-app").toPath();
        Path outerJar = appDir.resolve("outer-app.jar");
        byte[] classBytes = loadClassBytes(SampleSlowPayService.class);
        String innerClassEntry = SampleSlowPayService.class.getName().replace('.', '/') + ".class";

        ByteArrayOutputStream nestedJarBytes = new ByteArrayOutputStream();
        try (ZipOutputStream nestedZos = new ZipOutputStream(nestedJarBytes)) {
            nestedZos.putNextEntry(new ZipEntry(innerClassEntry));
            nestedZos.write(classBytes);
            nestedZos.closeEntry();
        }
        try (ZipOutputStream outerZos = new ZipOutputStream(new FileOutputStream(outerJar.toFile()))) {
            outerZos.putNextEntry(new ZipEntry("BOOT-INF/lib/unifypay-biz-core-1.0.jar"));
            outerZos.write(nestedJarBytes.toByteArray());
            outerZos.closeEntry();
        }

        String normalized = OtlpBusinessCodeResolver.normalizeClassName(
                SampleSlowPayService.class.getName() + "$$EnhancerBySpringCGLIB$$9988");
        assertEquals(SampleSlowPayService.class.getName(), normalized);

        OtlpBusinessCodeResolver.HotCodeTarget target = new OtlpBusinessCodeResolver.HotCodeTarget(
                SampleSlowPayService.class.getName(),
                Collections.singletonList("calculateDiscount"),
                Collections.singletonList(54),
                Collections.singletonList("POST /api/pay 业务代码段"),
                150_000_000L);

        OtlpBusinessCodeResolver.CodeResolveResult result = OtlpBusinessCodeResolver.resolve(
                Collections.singletonList(target),
                Collections.singletonList(outerJar.toString()));

        assertTrue("应从指定的嵌套 BOOT-INF/lib 成功反编译", result.hasCode());
        assertEquals(1, result.snippets.size());
        OtlpBusinessCodeResolver.DecompiledSnippet snippet = result.snippets.get(0);
        assertTrue(snippet.sourceLocation.contains("BOOT-INF/lib/unifypay-biz-core-1.0.jar"));
        assertTrue(snippet.code.contains("calculateDiscount"));
        assertTrue(snippet.code.contains("globalPayLock"));

        // 验证当用户指定了不匹配的业务包前缀时，严格过滤绝不反编译非业务包类
        OtlpBusinessCodeResolver.CodeResolveResult filtered = OtlpBusinessCodeResolver.resolve(
                Collections.singletonList(target),
                Collections.singletonList("com.onlybiz.other"),
                Collections.singletonList(outerJar.toString()),
                null,
                () -> false);
        assertFalse("指定其他业务包前缀时不应反编译非匹配类", filtered.hasCode());
        assertTrue(filtered.statusNote.contains("未命中指定业务包"));
    }

    @Test
    public void skipsDifferentBytecodeForSameClassAcrossArtifacts() throws Exception {
        byte[] classBytes = loadClassBytes(SampleSlowPayService.class);
        byte[] otherVersion = java.util.Arrays.copyOf(classBytes, classBytes.length + 1);
        String classEntry = SampleSlowPayService.class.getName().replace('.', '/') + ".class";
        Path first = folder.newFolder("first").toPath();
        Path second = folder.newFolder("second").toPath();
        Files.createDirectories(first.resolve(classEntry).getParent());
        Files.createDirectories(second.resolve(classEntry).getParent());
        Files.write(first.resolve(classEntry), classBytes);
        Files.write(second.resolve(classEntry), otherVersion);
        OtlpBusinessCodeResolver.HotCodeTarget target = new OtlpBusinessCodeResolver.HotCodeTarget(
                SampleSlowPayService.class.getName(), Collections.singletonList("calculateDiscount"),
                Collections.emptyList(), Collections.emptyList(), 10L);
        OtlpBusinessCodeResolver.CodeResolveResult result = OtlpBusinessCodeResolver.resolve(
                Collections.singletonList(target), java.util.Arrays.asList(first.toString(), second.toString()));
        assertFalse(result.hasCode());
        assertTrue(result.statusNote.contains("同名类存在不同字节码"));
    }

    @Test
    public void parsesCodePathAndOtlpAnalyzeCliArgsAndTuiInput() {
        AppConfig cfg = Main.parseArgs(new String[]{
                "--otlp-analyze", "/tmp/otlp-cap-1", "--otlp-ai",
                "--code-path", "/opt/app/a.jar,/opt/app/lib",
                "--app-pkg", "com.biz.pay"
        });
        assertEquals(AppConfig.RunMode.OTLP_ANALYZE, cfg.getRunMode());
        assertEquals("/tmp/otlp-cap-1", cfg.getOtlpAnalyzeDir());
        assertTrue(cfg.isOtlpAiEnabled());
        assertFalse(Main.parseArgs(new String[]{"--otlp-analyze", "/tmp/otlp-cap-1"}).isOtlpAiEnabled());
        List<String> paths = cfg.getCodePaths();
        assertEquals(2, paths.size());
        assertEquals("/opt/app/a.jar", paths.get(0));
        assertEquals("/opt/app/lib", paths.get(1));

        AppState state = new AppState(cfg);
        assertEquals("/opt/app/a.jar,/opt/app/lib", state.formatOtlpCodePaths());
        state.setOtlpCodePathsFromInput("/home/ifsp/pay.jar；/home/ifsp/my app/core.jar");
        assertEquals(2, state.getOtlpCodePaths().size());
        assertEquals("/home/ifsp/my app/core.jar", state.getOtlpCodePaths().get(1));
        state.setOtlpCodePathsFromInput("   ");
        assertTrue(state.getOtlpCodePaths().isEmpty());
    }

    private Path prepareCaptureWithStack(String stackFrames) throws Exception {
        Path capture = folder.newFolder().toPath();
        Span root = Span.newBuilder()
                .setTraceId(ByteString.copyFromUtf8("trace-decompile1"))
                .setSpanId(ByteString.copyFromUtf8("root---1"))
                .setName("POST /api/discount")
                .setKind(Span.SpanKind.SPAN_KIND_SERVER)
                .setStartTimeUnixNano(1L)
                .setEndTimeUnixNano(1L + 1_000_000_000L)
                .addAttributes(attr("http.request.method", "POST"))
                .addAttributes(attr("http.route", "/api/discount"))
                .addEvents(Span.Event.newBuilder()
                        .setName("capy.request.stack")
                        .setTimeUnixNano(1L + 60_000_000L)
                        .addAttributes(attr("capy.stack.thread.state", "BLOCKED"))
                        .addAttributes(attr("capy.stack.frames", stackFrames))
                        .addAttributes(KeyValue.newBuilder().setKey("capy.stack.thread.id")
                                .setValue(AnyValue.newBuilder().setIntValue(21)))
                        .build())
                .build();
        ScopeSpans.Builder spans = ScopeSpans.newBuilder();
        String summary = "SELECT " + String.join(", ", Collections.nCopies(30, "inventory_column"));
        for (int route = 0; route < 5; route++) {
            Span request = root.toBuilder()
                    .setTraceId(ByteString.copyFromUtf8("trace-decompile" + route))
                    .clearAttributes()
                    .addAttributes(attr("http.request.method", "POST"))
                    .addAttributes(attr("http.route", "/api/discount-" + route))
                    .build();
            spans.addSpans(request);
            for (int i = 0; i < 15; i++) {
                long start = 1L + i * 1_000_000L;
                spans.addSpans(sql(request, i, start, start + 1_000_000L, summary, summary + " FROM inventory"));
            }
            spans.addSpans(sql(request, 15, 70_000_001L, 850_000_001L, "SELECT inventory",
                    "SELECT delayed_statement FROM inventory"));
        }
        ExportTraceServiceRequest traces = ExportTraceServiceRequest.newBuilder()
                .addResourceSpans(ResourceSpans.newBuilder().addScopeSpans(spans))
                .build();
        Files.write(capture.resolve("traces-1.pb"), traces.toByteArray());
        return capture;
    }

    private static Span sql(Span request, int id, long start, long end, String summary, String statement) {
        return Span.newBuilder()
                .setTraceId(request.getTraceId())
                .setSpanId(ByteString.copyFromUtf8(String.format(java.util.Locale.ROOT, "%08d", id)))
                .setParentSpanId(request.getSpanId())
                .setKind(Span.SpanKind.SPAN_KIND_CLIENT)
                .setStartTimeUnixNano(start)
                .setEndTimeUnixNano(end)
                .addAttributes(attr("db.system.name", "mysql"))
                .addAttributes(attr("db.query.summary", summary))
                .addAttributes(attr("db.query.text", statement))
                .build();
    }

    private static byte[] loadClassBytes(Class<?> clazz) throws Exception {
        String resource = clazz.getName().replace('.', '/') + ".class";
        try (InputStream in = clazz.getClassLoader().getResourceAsStream(resource)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static KeyValue attr(String key, String value) {
        return KeyValue.newBuilder().setKey(key).setValue(AnyValue.newBuilder().setStringValue(value)).build();
    }
}
