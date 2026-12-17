package com.capy;

import com.googlecode.lanterna.TerminalSize;
import com.googlecode.lanterna.graphics.BasicTextImage;
import com.googlecode.lanterna.graphics.TextImage;
import com.capy.config.AppConfig;
import com.capy.model.DiagnosticReport;
import com.capy.model.GcSamplePoint;
import com.capy.model.JavaProcessInfo;
import com.capy.model.NetworkAnalysisResult;
import com.capy.model.NetworkConnectionItem;
import com.capy.model.ProcessDeepResource;
import com.capy.model.RiskDiagnosisResult;
import com.capy.model.SystemHealthSnapshot;
import com.capy.model.ThreadDumpSnapshot;
import com.capy.parser.GcAnalyzer;
import com.capy.parser.JStackParser;
import com.capy.parser.LockAnalyzer;
import com.capy.parser.NetworkParser;
import com.capy.parser.RiskDiagnosisEngine;
import com.capy.report.ConsoleInspectionPrinter;
import com.capy.report.HtmlReportRenderer;
import com.capy.tui.AppState;
import com.capy.tui.RenderCanvas;
import com.capy.tui.TuiApp;
import com.capy.util.DisplayWidthUtils;
import com.capy.util.SensitiveArgMasker;
import org.junit.Assert;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;

/**
 * 敏感参数脱敏、单文件离线 HTML+SVG 渲染、屏幕巡检输出、CJK 宽字符对齐与九大 TUI 视图无头渲染测试。
 */
public class ReportAndTuiRenderTest {

    @Test
    public void testSensitiveMaskingAndHtmlSvgRenderAndConsolePrint() throws Exception {
        String rawCmd = "/usr/bin/java -Xmx2g -Ddb.password=MySecretPass123 --api.token=tok_abc_999 -jar app.jar";
        String masked = SensitiveArgMasker.maskCommandLine(rawCmd, true);
        Assert.assertFalse(masked.contains("MySecretPass123"));
        Assert.assertFalse(masked.contains("tok_abc_999"));
        Assert.assertTrue(masked.contains("******"));

        JavaProcessInfo proc = new JavaProcessInfo(
                54321, 1, "app", "pay-service", "com.demo.PayApp",
                "/usr/bin/java", "/opt/pay", rawCmd,
                "-Xms2g", "-Xmx2g", "G1GC", "", 8080,
                Collections.<String>emptyList(), 42.5, 18.0, 512000L, 88, "02:15:00", "");
        SystemHealthSnapshot sys = new SystemHealthSnapshot(
                512000L, 0L, 600000L, 120, 65535L, 65535L, 10,
                -1L, 2L * 1024L * 1024L, 2L * 1024L * 1024L,
                false, false, false, false, "",
                Collections.singletonList("未配置 -XX:+HeapDumpOnOutOfMemoryError"), "/proc");
        ProcessDeepResource deep = new ProcessDeepResource(
                54321, 1000L, "/opt/pay", sys, null, "", Collections.singletonList("TCP *:8080"), "");
        ThreadDumpSnapshot dump = JStackParser.parse(
                "s1", 1000L, 54321, "jstack -l", false,
                "\"main <script>alert(1)</script>\" #1 prio=5 tid=0x01 nid=0x01 runnable\n"
                        + "   java.lang.Thread.State: RUNNABLE\n"
                        + "\tat com.demo.PayApp.main(PayApp.java:10)\n");
        GcSamplePoint g1 = new GcSamplePoint(1000L, "jstat", 0, 50, 30, 40, 60, 50, 1024, 300, 4096, 1638, 1024, 614, 5, 0.1, 0, 0, 0, 0, 0.1, -1);
        GcSamplePoint g2 = new GcSamplePoint(3000L, "jstat", 0, 50, 45, 42, 61, 50, 1024, 460, 4096, 1720, 1024, 624, 6, 0.12, 0, 0, 0, 0, 0.12, -1);
        NetworkAnalysisResult net = NetworkParser.aggregate(
                1000L, "lsof", false,
                Collections.singletonList(new NetworkConnectionItem("TCP", "*", 8080, "", -1, "LISTEN", "")));
        RiskDiagnosisResult risk = RiskDiagnosisEngine.evaluate(
                1000L, 1500L, false, proc, sys, dump, LockAnalyzer.analyze(dump), null, null,
                Arrays.asList(g1, g2), GcAnalyzer.summarize(Arrays.asList(g1, g2), "jstat"), net);

        DiagnosticReport report = new DiagnosticReport(
                1500L, "test-host", "Linux x86_64", "jstack:PATH",
                false, true, proc, deep, risk, dump, null,
                LockAnalyzer.analyze(dump), null, Arrays.asList(g1, g2),
                GcAnalyzer.summarize(Arrays.asList(g1, g2), "jstat"), net, null, null,
                null, null, Collections.<String>emptyList());

        String html = HtmlReportRenderer.render(report);
        Assert.assertTrue(html.contains("<svg "));
        Assert.assertTrue(html.contains("<polyline "));
        Assert.assertFalse(html.contains("MySecretPass123"));
        Assert.assertFalse(html.contains("<script>alert(1)</script>"));
        Assert.assertTrue(html.contains("&lt;script&gt;alert(1)&lt;/script&gt;"));

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        PrintStream ps = new PrintStream(baos, true, "UTF-8");
        ConsoleInspectionPrinter.printSingleReport(ps, report, null);
        String screenOut = new String(baos.toByteArray(), StandardCharsets.UTF_8);
        Assert.assertTrue(screenOut.contains("Capy VM 巡检报告"));
        Assert.assertTrue(screenOut.contains("pay-service"));
    }

    @Test
    public void testDisplayWidthAndAllNineTuiViewsRenderWithoutException() {
        String cjk = "中文应用诊断名称abcdef";
        String truncated = DisplayWidthUtils.truncateToWidth(cjk, 10);
        Assert.assertTrue(DisplayWidthUtils.displayWidth(truncated) <= 10);
        Assert.assertEquals(12, DisplayWidthUtils.displayWidth(DisplayWidthUtils.padRightToWidth("诊断", 12)));

        AppState state = new AppState(AppConfig.defaults());
        JavaProcessInfo proc = new JavaProcessInfo(
                1001, 1, "view", "demo-app", "com.demo.Main",
                "/usr/bin/java", "/opt/demo", "java -jar demo.jar",
                "-Xms1g", "-Xmx1g", "G1GC", "", 8080,
                Collections.<String>emptyList(), 22.0, 10.0, 102400L, 25, "01:00", "");
        state.setProcessList(Collections.singletonList(proc));
        state.lockTargetProcess(proc);

        int[][] sizes = new int[][]{{80, 24}, {140, 40}};
        for (int s = 0; s < sizes.length; s++) {
            int w = sizes[s][0];
            int h = sizes[s][1];
            TextImage img = new BasicTextImage(new TerminalSize(w, h));
            RenderCanvas canvas = new RenderCanvas(img.newTextGraphics(), w, h);
            for (int tab = 0; tab < AppState.TAB_TITLES.length; tab++) {
                state.setActiveTab(tab);
                TuiApp.renderToCanvas(canvas, state);
            }
            state.setActiveModal(AppState.ModalType.HELP);
            TuiApp.renderToCanvas(canvas, state);
            state.setActiveModal(AppState.ModalType.EXPORT);
            TuiApp.renderToCanvas(canvas, state);
            state.setActiveModal(AppState.ModalType.OTLP_CAPTURE);
            TuiApp.renderToCanvas(canvas, state);
            state.setActiveModal(AppState.ModalType.NONE);
        }

        // 验证左右循环切页与 80 列窄屏向右切至第 10 个标签时该标签在导航栏可见
        Assert.assertEquals(9, TuiApp.nextTabIndex(0, -1));
        Assert.assertEquals(0, TuiApp.nextTabIndex(9, 1));
        TextImage narrowImg = new BasicTextImage(new TerminalSize(80, 24));
        RenderCanvas narrowCanvas = new RenderCanvas(narrowImg.newTextGraphics(), 80, 24);
        state.setActiveTab(9);
        TuiApp.renderToCanvas(narrowCanvas, state);
        StringBuilder row1 = new StringBuilder();
        for (int col = 0; col < 80; col++) {
            com.googlecode.lanterna.TextCharacter tc = narrowImg.getCharacterAt(col, 1);
            String s = tc.getCharacterString();
            row1.append(s);
            if (com.capy.util.DisplayWidthUtils.displayWidth(s) == 2) {
                col++;
            }
        }
        Assert.assertTrue(row1.toString().contains("[0]容量调优"));

        // 验证 140x40 与 100x30 尺寸下应用列表表头完整展示 均CPU 与 运行，绝不出现 "运…"
        int[][] procSizes = new int[][]{{140, 40}, {100, 30}};
        for (int s = 0; s < procSizes.length; s++) {
            int pw = procSizes[s][0];
            int ph = procSizes[s][1];
            TextImage pImg = new BasicTextImage(new TerminalSize(pw, ph));
            RenderCanvas pCanvas = new RenderCanvas(pImg.newTextGraphics(), pw, ph);
            state.setActiveTab(0);
            TuiApp.renderToCanvas(pCanvas, state);
            StringBuilder hdrRow = new StringBuilder();
            for (int col = 0; col < pw; col++) {
                com.googlecode.lanterna.TextCharacter tc = pImg.getCharacterAt(col, 3);
                String chStr = tc.getCharacterString();
                hdrRow.append(chStr);
                if (com.capy.util.DisplayWidthUtils.displayWidth(chStr) == 2) {
                    col++;
                }
            }
            String hdr = hdrRow.toString();
            Assert.assertTrue("缺失 均CPU 列: " + hdr, hdr.contains("均CPU"));
            Assert.assertTrue("运行 列被截断: " + hdr, hdr.contains("运行"));
            Assert.assertFalse("不应出现 运… 截断: " + hdr, hdr.contains("运…"));
        }
    }

    @Test
    public void testTargetLockToggleStaysOnCurrentTabAndRendersStatus() {
        AppState state = new AppState(AppConfig.defaults());
        JavaProcessInfo proc = new JavaProcessInfo(
                1001, 1, "app", "demo-app", "com.demo.Main",
                "/usr/bin/java", "/opt/demo", "java -jar demo.jar",
                "-Xms1g", "-Xmx1g", "G1GC", "", 8080,
                Collections.<String>emptyList(), 22.0, 10.0, 102400L, 25, "01:00", "");
        ProcessDeepResource deep = new ProcessDeepResource(
                1001, 1000L, "/opt/demo", null, null, "", Collections.<String>emptyList(), "");
        state.setProcessList(Collections.singletonList(proc));
        state.setSelectedDeepResource(deep);
        state.setActiveTab(0);

        Assert.assertTrue(TuiApp.toggleTargetLock(state, proc));
        Assert.assertTrue(state.isTargetLocked(1001));
        Assert.assertEquals(0, state.getActiveTab());
        Assert.assertNotNull(state.getSelectedDeepResource());
        Assert.assertTrue(state.getActiveToast().contains("已锁定目标"));

        int w = 140;
        int h = 40;
        TextImage lockedImg = new BasicTextImage(new TerminalSize(w, h));
        TuiApp.renderToCanvas(new RenderCanvas(lockedImg.newTextGraphics(), w, h), state);
        String lockedHeader = readRowText(lockedImg, 0, w);
        String lockedScreen = readAllText(lockedImg, w, h);
        Assert.assertTrue("顶栏应显示锁定标识: " + lockedHeader, lockedHeader.contains("已锁定 PID:1001"));
        Assert.assertTrue("进程行应分别显示选中和锁定标记", lockedScreen.contains(">*1001"));
        Assert.assertTrue("底部应提示可按回车取消锁定", lockedScreen.contains("Enter 解锁"));

        Assert.assertFalse(TuiApp.toggleTargetLock(state, proc));
        Assert.assertNull(state.getSelectedProcess());
        Assert.assertEquals(0, state.getActiveTab());
        Assert.assertTrue(state.getActiveToast().contains("已取消锁定"));

        TextImage unlockedImg = new BasicTextImage(new TerminalSize(w, h));
        TuiApp.renderToCanvas(new RenderCanvas(unlockedImg.newTextGraphics(), w, h), state);
        String unlockedHeader = readRowText(unlockedImg, 0, w);
        String unlockedScreen = readAllText(unlockedImg, w, h);
        Assert.assertTrue("顶栏应显示未锁定标识: " + unlockedHeader, unlockedHeader.contains("[未锁定目标]"));
        Assert.assertTrue("底部应提示可按回车锁定目标", unlockedScreen.contains("Enter 锁定"));
    }

    @Test
    public void testOtlpAppPackagesInputAndModalRender() {
        AppState state = new AppState(AppConfig.defaults());
        Assert.assertTrue(state.getOtlpAppPackages().isEmpty());

        state.setOtlpAppPackagesFromInput("com.a.order., com.b.pay；com.a.order  cn.c");
        Assert.assertEquals(Arrays.asList("com.a.order", "com.b.pay", "cn.c"), state.getOtlpAppPackages());
        Assert.assertEquals("com.a.order,com.b.pay,cn.c", state.formatOtlpAppPackages());

        int w = 100;
        int h = 24;
        TextImage otlpImg = new BasicTextImage(new TerminalSize(w, h));
        state.setActiveModal(AppState.ModalType.OTLP_CAPTURE);
        TuiApp.renderToCanvas(new RenderCanvas(otlpImg.newTextGraphics(), w, h), state);
        String otlpText = readAllText(otlpImg, w, h);
        Assert.assertTrue("遥测窗口应展示业务包配置: " + otlpText, otlpText.contains("com.a.order, com.b.pay, cn.c"));
        Assert.assertTrue("遥测窗口应展示 Agent 参数和命令菜单入口", otlpText.contains("v Agent 参数") && otlpText.contains("m 菜单"));

        state.setInputBuffer(state.formatOtlpAppPackages());
        state.setActiveModal(AppState.ModalType.INPUT_APP_PACKAGES);
        TextImage inputImg = new BasicTextImage(new TerminalSize(w, h));
        TuiApp.renderToCanvas(new RenderCanvas(inputImg.newTextGraphics(), w, h), state);
        String inputText = readAllText(inputImg, w, h);
        Assert.assertTrue("输入弹窗应显示标题", inputText.contains("设置业务包前缀"));
        Assert.assertTrue("输入弹窗应回显预填内容", inputText.contains("com.a.order,com.b.pay,cn.c"));

        state.setOtlpAppPackagesFromInput("   ");
        Assert.assertTrue(state.getOtlpAppPackages().isEmpty());
    }

    private static String readRowText(TextImage img, int row, int width) {
        StringBuilder sb = new StringBuilder();
        for (int col = 0; col < width; col++) {
            com.googlecode.lanterna.TextCharacter tc = img.getCharacterAt(col, row);
            String chStr = tc.getCharacterString();
            sb.append(chStr);
            if (DisplayWidthUtils.displayWidth(chStr) == 2) {
                col++;
            }
        }
        return sb.toString();
    }

    private static String readAllText(TextImage img, int width, int height) {
        StringBuilder sb = new StringBuilder();
        for (int row = 0; row < height; row++) {
            sb.append(readRowText(img, row, width)).append('\n');
        }
        return sb.toString();
    }
}
