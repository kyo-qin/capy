package com.systool;

import com.googlecode.lanterna.TerminalSize;
import com.googlecode.lanterna.graphics.BasicTextImage;
import com.googlecode.lanterna.graphics.TextImage;
import com.systool.config.AppConfig;
import com.systool.model.HostCapacityTuningReport;
import com.systool.model.HostResourceSnapshot;
import com.systool.model.JavaProcessInfo;
import com.systool.model.VmTuningEvaluation;
import com.systool.parser.VmTuningAnalyzer;
import com.systool.report.ConsoleInspectionPrinter;
import com.systool.report.HtmlReportRenderer;
import com.systool.tui.AppState;
import com.systool.tui.RenderCanvas;
import com.systool.tui.TuiApp;
import org.junit.Assert;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 宿主机系统资源与多 VM 启动参数合理性评估及调优建议测试。
 */
public class VmTuningAnalyzerTest {

    private static final long GB = 1024L * 1024L;

    @Test
    public void testMultiVmOversubscribeAndConflictDetection() throws Exception {
        // 16GB 8核宿主机，混部 6 个 VM，出现内存超卖、未设Xmx、G1+-Xmn冲突、缺MaxMetaspaceSize、未限GC线程
        HostResourceSnapshot host = new HostResourceSnapshot(
                16L * GB, 16L * GB, 1500L * 1024L, 2L * GB, 512L * 1024L,
                8, 8, 5.20, "/proc/meminfo");

        List<JavaProcessInfo> procs = new ArrayList<JavaProcessInfo>();
        // VM1: G1GC + -Xmn 冲突 + 堆偏大(4g) + 无MaxMetaspaceSize + 400线程无-Xss
        procs.add(new JavaProcessInfo(
                101, 1, "app", "order-svc", "com.demo.OrderApp", "/usr/bin/java", "/opt/order",
                "java -Xms4g -Xmx4g -Xmn1g -XX:+UseG1GC -jar order.jar",
                "4g", "4g", "G1GC", "", 8080,
                Collections.<String>emptyList(), 55.0, 22.0, 3200L * 1024L, 420, "2d", ""));
        // VM2: 未显式设置 -Xmx（将按 1/4=4g 估算）
        procs.add(new JavaProcessInfo(
                102, 1, "app", "pay-svc", "com.demo.PayApp", "/usr/bin/java", "/opt/pay",
                "java -jar pay.jar",
                "", "", "默认GC", "", 8081,
                Collections.<String>emptyList(), 12.0, 8.0, 900L * 1024L, 80, "1d", ""));
        // VM3..VM6: 另外 4 个 2g 实例
        for (int i = 3; i <= 6; i++) {
            procs.add(new JavaProcessInfo(
                    100 + i, 1, "app", "worker-" + i, "com.demo.Worker", "/usr/bin/java", "/opt/w",
                    "java -Xms2g -Xmx2g -XX:+UseG1GC -jar worker.jar",
                    "2g", "2g", "G1GC", "", 8080 + i,
                    Collections.<String>emptyList(), 10.0, 12.0, 1500L * 1024L, 60, "1d", ""));
        }

        HostCapacityTuningReport report = VmTuningAnalyzer.analyze(
                1000000L, "prod-node-1", "Linux x86_64", host, procs);

        Assert.assertEquals(6, report.getVmCount());
        // 承诺内存必定超过 16GB (100%)
        Assert.assertTrue(report.getMemoryOversubscribePct() > 100.0);
        Assert.assertFalse(report.getHostLevelAdvices().isEmpty());

        VmTuningEvaluation orderEval = report.findByPid(101);
        Assert.assertNotNull(orderEval);
        Assert.assertTrue(orderEval.getCriticalCount() >= 1);
        Assert.assertTrue(orderEval.getWarningCount() >= 2);
        // 16GB 安全预算 ~12.8GB，6 个 VM 均分后扣除堆外，单实例推荐堆应远小于 4g（如 <= 2g）
        Assert.assertTrue(orderEval.getRecommendedXmxKb() <= 2L * GB);
        Assert.assertTrue(orderEval.getRecommendedJvmArgs().contains("-XX:ParallelGCThreads="));
        Assert.assertTrue(orderEval.getRecommendedJvmArgs().contains("-XX:MaxMetaspaceSize="));
        Assert.assertTrue(orderEval.getRecommendedJvmArgs().contains("-Xss512k"));

        // 验证 HTML 报告与屏幕输出
        String html = HtmlReportRenderer.renderHostTuningReport(report);
        Assert.assertTrue(html.contains("宿主机容量与多 VM 启动参数调优报告"));
        Assert.assertTrue(html.contains("order-svc"));

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ConsoleInspectionPrinter.printHostTuningReport(new PrintStream(baos, true, "UTF-8"), report, null);
        String screen = new String(baos.toByteArray(), StandardCharsets.UTF_8);
        Assert.assertTrue(screen.contains("整机内存承诺占比") || screen.contains("超卖评估"));
        Assert.assertTrue(screen.contains("order-svc"));

        // 验证 HostTuningView 在 80x24 和 140x40 无头渲染不越界
        AppState state = new AppState(AppConfig.defaults());
        state.setHostTuningReport(report);
        state.setActiveTab(9);
        int[][] sizes = new int[][]{{80, 24}, {140, 40}};
        for (int s = 0; s < sizes.length; s++) {
            TextImage img = new BasicTextImage(new TerminalSize(sizes[s][0], sizes[s][1]));
            RenderCanvas canvas = new RenderCanvas(img.newTextGraphics(), sizes[s][0], sizes[s][1]);
            TuiApp.renderToCanvas(canvas, state);
        }
    }

    @Test
    public void testHealthySingleVmEvaluation() {
        HostResourceSnapshot host = new HostResourceSnapshot(
                32L * GB, 32L * GB, 24L * GB, 0L, 0L, 16, 16, 0.80, "/proc/meminfo");
        JavaProcessInfo healthy = new JavaProcessInfo(
                201, 1, "app", "gateway", "com.demo.Gateway", "/usr/bin/java", "/opt/gw",
                "java -Xms4g -Xmx4g -XX:+UseG1GC -XX:MaxGCPauseMillis=200 "
                        + "-XX:MetaspaceSize=256m -XX:MaxMetaspaceSize=512m "
                        + "-XX:+HeapDumpOnOutOfMemoryError -Xloggc:/var/log/gw-gc.log -jar gw.jar",
                "4g", "4g", "G1GC", "/var/log/gw-gc.log", 8080,
                Collections.<String>emptyList(), 8.0, 12.0, 4200L * 1024L, 90, "5d", "");

        HostCapacityTuningReport report = VmTuningAnalyzer.analyze(
                1000000L, "prod-gw", "Linux x86_64", host, Collections.singletonList(healthy));
        VmTuningEvaluation ev = report.findByPid(201);
        Assert.assertNotNull(ev);
        Assert.assertEquals(0, ev.getCriticalCount());
        Assert.assertEquals(0, ev.getWarningCount());
        Assert.assertEquals("合理", ev.getHealthLabel());
    }
}
