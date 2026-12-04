package com.systool;

import com.systool.model.GcAnalysisSummary;
import com.systool.model.GcSamplePoint;
import com.systool.parser.GcAnalyzer;
import com.systool.parser.GcLogParser;
import com.systool.parser.GcStatParser;
import org.junit.Assert;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;

/**
 * jstat 动态表头解析（JDK 8 & JDK 17）及 view 只读降级 GC 日志解析测试。
 */
public class GcStatAndLogParserTest {

    @Test
    public void testJstatDynamicHeaderJdk8AndJdk17() {
        String util17 = "  S0     S1     E      O      M     CCS    YGC     YGCT    FGC    FGCT    CGC    CGCT     GCT   \n"
                + "  0.00 100.00  68.50  88.20  91.10  85.00    120    1.450     3   2.100     6   0.120    3.670\n";
        String gc17 = " S0C    S1C    S0U    S1U      EC       EU        OC         OU       MC     MU    CCSC   CCSU   YGC     YGCT    FGC    FGCT    CGC    CGCT     GCT\n"
                + " 0.0   2048.0  0.0   2048.0  51200.0  35072.0   102400.0   90316.8  40960.0 37314.0 4096.0 3481.0 120 1.450 3 2.100 6 0.120 3.670\n";

        GcSamplePoint pt = GcStatParser.parseCombined(1000L, util17, gc17);
        Assert.assertNotNull(pt);
        Assert.assertEquals(88.20, pt.getOldPct(), 0.01);
        Assert.assertEquals(91.10, pt.getMetaspacePct(), 0.01);
        Assert.assertEquals(120L, pt.getYgcCount());
        Assert.assertEquals(3L, pt.getFgcCount());
        Assert.assertEquals(6L, pt.getCgcCount());

        // 测试带 '-' 占位的 JDK 8 ZGC/G1 输出不抛异常
        String utilDash = "  S0     S1     E      O      M     CCS    YGC     YGCT    FGC    FGCT     GCT\n"
                + "   -    12.50  40.00  50.00  60.00    -       10    0.100     0   0.000    0.100\n";
        GcSamplePoint ptDash = GcStatParser.parseCombined(2000L, utilDash, "");
        Assert.assertNotNull(ptDash);
        Assert.assertEquals(-1.0, ptDash.getS0Pct(), 0.01);
        Assert.assertEquals(50.00, ptDash.getOldPct(), 0.01);
    }

    @Test
    public void testReadOnlyGcLogParserJdk8AndJdk9() {
        String jdk8Log = "2026-12-03T18:01:00.123+0800: 10.123: [GC (Allocation Failure) [PSYoungGen: 50000K->5000K(60000K)] 120000K->85000K(200000K), 0.0250000 secs] [Times: user=0.05 sys=0.01, real=0.02 secs]\n"
                + "2026-12-03T18:01:05.456+0800: 15.456: [Full GC (Metadata GC Threshold) [PSYoungGen: 5000K->0K(60000K)] [ParOldGen: 90000K->95000K(100000K)] 95000K->95000K(160000K), [Metaspace: 40000K->39000K(42000K)], 1.2500000 secs] [Times: user=2.00 sys=0.10, real=1.25 secs]\n";

        List<GcSamplePoint> pts8 = GcLogParser.parseLogContent(jdk8Log, 50);
        Assert.assertEquals(2, pts8.size());
        Assert.assertEquals(95.0, pts8.get(1).getOldPct(), 0.01);
        Assert.assertEquals(1L, pts8.get(1).getFgcCount());
        Assert.assertEquals(1.25, pts8.get(1).getLastEventPauseSec(), 0.01);

        String jdk17Log = "[2026-12-03T18:02:00.100+0800][info][gc] GC(5) Pause Young (Normal) (G1 Evacuation Pause) 512M->256M(1024M) 18.450ms\n"
                + "[2026-12-03T18:02:05.200+0800][info][gc] GC(6) Pause Full (G1 Compaction Pause) 960M->900M(1024M) 1200.000ms\n";
        List<GcSamplePoint> pts17 = GcLogParser.parseLogContent(jdk17Log, 50);
        Assert.assertEquals(2, pts17.size());
        Assert.assertEquals(25.0, pts17.get(0).getOldPct(), 0.1);
        Assert.assertEquals(1L, pts17.get(1).getFgcCount());

        GcAnalysisSummary sum = GcAnalyzer.summarize(pts8, "只读GC日志");
        Assert.assertFalse(sum.getAlerts().isEmpty());

        // 连续上升趋势检测
        GcSamplePoint a = new GcSamplePoint(1000, "jstat", 0, 0, 10, 70, 50, 0, 0, 0, 0, 0, 0, 0, 1, 0.1, 0, 0, 0, 0, 0.1, -1);
        GcSamplePoint b = new GcSamplePoint(2000, "jstat", 0, 0, 10, 73, 50, 0, 0, 0, 0, 0, 0, 0, 2, 0.2, 0, 0, 0, 0, 0.2, -1);
        GcSamplePoint c = new GcSamplePoint(3000, "jstat", 0, 0, 10, 76, 50, 0, 0, 0, 0, 0, 0, 0, 3, 0.3, 0, 0, 0, 0, 0.3, -1);
        GcSamplePoint d = new GcSamplePoint(4000, "jstat", 0, 0, 10, 80, 50, 0, 0, 0, 0, 0, 0, 0, 4, 0.4, 0, 0, 0, 0, 0.4, -1);
        GcAnalysisSummary risingSum = GcAnalyzer.summarize(Arrays.asList(a, b, c, d), "jstat");
        Assert.assertTrue(risingSum.isOldMonotonicRising());

        // JDK 8 G1GC 多行 [GC pause ...] 与 [Eden: ... Heap: ...] 解析
        String g1Log = "3.188: [GC pause (G1 Humongous Allocation) (young) (initial-mark), 0.0035210 secs]\n"
                + "   [Parallel Time: 3.1 ms, GC Workers: 12]\n"
                + "   [Eden: 3072.0K(65536.0K)->0.0B(64512.0K) Survivors: 0.0B->1024.0K Heap: 32768.9K(128.0M)->65536.0K(128.0M)]\n"
                + "16.915: [GC cleanup 1056K->1056K(128M), 0.0003202 secs]\n";
        List<GcSamplePoint> g1Pts = GcLogParser.parseLogContent(g1Log, 50);
        Assert.assertFalse(g1Pts.isEmpty());
        Assert.assertEquals(50.0, g1Pts.get(0).getOldPct(), 0.2);
        Assert.assertEquals(0.0, g1Pts.get(0).getEdenPct(), 0.2);
    }
}
