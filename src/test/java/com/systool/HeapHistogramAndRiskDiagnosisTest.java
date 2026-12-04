package com.systool;

import com.systool.model.GcSamplePoint;
import com.systool.model.HeapDiffResult;
import com.systool.model.HeapHistogramSnapshot;
import com.systool.model.HotThreadItem;
import com.systool.model.HotThreadReport;
import com.systool.model.JavaProcessInfo;
import com.systool.model.NetworkAnalysisResult;
import com.systool.model.NetworkConnectionItem;
import com.systool.model.RiskDiagnosisResult;
import com.systool.model.RiskItem;
import com.systool.model.SystemHealthSnapshot;
import com.systool.parser.GcAnalyzer;
import com.systool.parser.HeapHistogramParser;
import com.systool.parser.NetworkParser;
import com.systool.parser.RiskDiagnosisEngine;
import org.junit.Assert;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

/**
 * 堆对象直方图 Diff 与一键 VM 风险诊断（含 view 只读降级模式）测试。
 */
public class HeapHistogramAndRiskDiagnosisTest {

    @Test
    public void testHeapHistogramPrettifyAndDiff() {
        String h1 = " num     #instances         #bytes  class name\n"
                + "----------------------------------------------\n"
                + "   1:         1000        100000  [B\n"
                + "   2:          500         20000  [Ljava.lang.String;\n"
                + "Total         1500        120000\n";
        String h2 = " num     #instances         #bytes  class name\n"
                + "----------------------------------------------\n"
                + "   1:         3000        500000  [B\n"
                + "   2:          500         20000  [Ljava.lang.String;\n"
                + "Total         3500        520000\n";

        HeapHistogramSnapshot s1 = HeapHistogramParser.parse(1000L, 1, "jmap", h1, 100);
        HeapHistogramSnapshot s2 = HeapHistogramParser.parse(2000L, 1, "jmap", h2, 100);
        Assert.assertEquals("byte[]", s1.getItems().get(0).getClassName());
        Assert.assertEquals("java.lang.String[]", s1.getItems().get(1).getClassName());

        HeapDiffResult diff = HeapHistogramParser.diff(s1, s2);
        Assert.assertEquals(1, diff.getItems().size());
        Assert.assertEquals("byte[]", diff.getItems().get(0).getClassName());
        Assert.assertEquals(400000L, diff.getItems().get(0).getDeltaBytes());
    }

    @Test
    public void testRiskDiagnosisInReadOnlyViewMode() {
        JavaProcessInfo proc = new JavaProcessInfo(
                18000, 1, "app", "order-svc", "com.demo.OrderApp",
                "/opt/jdk8/bin/java", "/opt/app",
                "/opt/jdk8/bin/java -Xmx4g -Ddb.password=secret -jar order.jar",
                "", "4g", "G1GC", "/opt/app/logs/gc.log", 8080,
                Collections.<String>emptyList(), 165.0, 40.0, 2048000L, 620, "1d", "");

        SystemHealthSnapshot sys = new SystemHealthSnapshot(
                2048000L, 120 * 1024L, 2200000L,
                920, 1000L, 1000L, 600,
                4L * 1024L * 1024L, 4L * 1024L * 1024L, -1L,
                false, true, false, false, "/opt/app/logs/gc.log",
                Arrays.asList("未配置 -XX:+HeapDumpOnOutOfMemoryError"),
                "/proc/status /proc/limits cgroup");

        HotThreadReport hot = new HotThreadReport(
                2000L, 1000L, "Linux /proc (只读OS级)", true, true,
                Collections.singletonList(new HotThreadItem(
                        "0x4651", 18001L, "calc-thread", "R", 96.0, 960.0, 1, 1, null)),
                Collections.<com.systool.model.HotMethodItem>emptyList(),
                Collections.<String>emptyList(), "");

        GcSamplePoint gcPt = new GcSamplePoint(
                2000L, "gc-log", -1, -1, -1, 93.5, -1, -1, -1, -1, 100000, 93500, -1, -1,
                20, 1.0, 2, 3.5, 0, 0, 4.5, 1.8);
        NetworkAnalysisResult net = NetworkParser.aggregate(
                2000L, "ss -tan 只读端口过滤", true,
                Collections.nCopies(55, new NetworkConnectionItem(
                        "TCP", "10.0.0.1", 8080, "10.0.0.2", 3306, "CLOSE_WAIT", "")));

        RiskDiagnosisResult res = RiskDiagnosisEngine.evaluate(
                1000L, 2000L, true, proc, sys,
                null, null, hot, null,
                Collections.singletonList(gcPt),
                GcAnalyzer.summarize(Collections.singletonList(gcPt), "只读GC日志"),
                net);

        Assert.assertTrue(res.isReadOnlyMode());
        Assert.assertTrue(res.getCriticalCount() >= 4);
        Assert.assertTrue(res.getSkippedCount() >= 1); // 无离线 jstack 时标注受限跳过
        Assert.assertEquals(RiskItem.Severity.CRITICAL, res.getItems().get(0).getSeverity());
        Assert.assertTrue(res.getHealthScore() < 50);
    }
}
