package com.systool.parser;

import com.systool.model.GcSamplePoint;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * view 只读降级专用 GC 日志解析器（兼容 JDK 8 -XX:+PrintGCDetails 与 JDK 9~21 Unified -Xlog:gc*）。
 */
public final class GcLogParser {

    // JDK 8 日期时间戳示例：2026-12-03T18:10:05.123+0800
    private static final Pattern JDK8_DATE_PATTERN = Pattern.compile(
            "^(\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d+)?)");
    // JDK 9+ Unified GC 日期时间戳示例：[2026-12-03T18:10:05.123+0800]
    private static final Pattern JDK9_DATE_PATTERN = Pattern.compile(
            "^\\[(\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d+)?)");
    // JDK 8 Young/Full 堆变化格式：102400K->12800K(256000K) 或 1056K->1056K(128M)
    private static final Pattern KB_ARROW_PATTERN = Pattern.compile(
            "(\\d+(?:\\.\\d+)?)([BKMG])->(\\d+(?:\\.\\d+)?)([BKMG])\\((\\d+(?:\\.\\d+)?)([BKMG])\\)");
    // JDK 8 G1 [Eden: 3072.0K(65536.0K)->0.0B(64512.0K) Survivors: ... Heap: 32768.9K(128.0M)->544.0K(128.0M)]
    private static final Pattern JDK8_G1_EDEN_PATTERN = Pattern.compile(
            "Eden:\\s*\\d+(?:\\.\\d+)?[BKMG]\\(\\d+(?:\\.\\d+)?[BKMG]\\)->(\\d+(?:\\.\\d+)?)([BKMG])\\((\\d+(?:\\.\\d+)?)([BKMG])\\)");
    private static final Pattern JDK8_G1_HEAP_PATTERN = Pattern.compile(
            "Heap:\\s*\\d+(?:\\.\\d+)?[BKMG]\\(\\d+(?:\\.\\d+)?[BKMG]\\)->(\\d+(?:\\.\\d+)?)([BKMG])\\((\\d+(?:\\.\\d+)?)([BKMG])\\)");
    private static final Pattern JDK8_PAUSE_HEADER_TIME = Pattern.compile(
            "^(\\d+(?:\\.\\d+)?):\\s+\\[GC\\s+pause.*?([0-9.]+)\\s*secs\\]");
    // JDK 8 老年代明细（ParOldGen / PSOldGen / Tenured / CMS）
    private static final Pattern JDK8_OLD_DETAIL_PATTERN = Pattern.compile(
            "(?:ParOldGen|PSOldGen|Tenured|CMS|old):\\s*(\\d+)K->(\\d+)K\\((\\d+)K\\)");
    // JDK 8 Metaspace 明细
    private static final Pattern JDK8_META_DETAIL_PATTERN = Pattern.compile(
            "Metaspace:\\s*(\\d+)K->(\\d+)K\\((\\d+)K\\)");
    // JDK 8 耗时 real=0.05 secs 或 , 0.0521230 secs]
    private static final Pattern JDK8_REAL_TIME_PATTERN = Pattern.compile(
            "real=([0-9.]+)\\s*secs");
    private static final Pattern JDK8_TRAILING_TIME_PATTERN = Pattern.compile(
            ",\\s*([0-9.]+)\\s*secs\\]");

    // JDK 9+ Unified GC 行：GC(12) Pause Young (...) 120M->45M(512M) 12.345ms
    private static final Pattern JDK9_EVENT_PATTERN = Pattern.compile(
            "GC\\(\\d+\\)\\s+(Pause\\s+[^\\n]*?)(\\d+(?:\\.\\d+)?)([KMG])(?:->(\\d+(?:\\.\\d+)?)([KMG]))?\\((\\d+(?:\\.\\d+)?)([KMG])\\)\\s+([0-9.]+)ms");

    private GcLogParser() {
    }

    /**
     * 解析 GC 日志文本并生成时间序列 GcSamplePoint，供趋势图与风险分析复用。
     */
    public static List<GcSamplePoint> parseLogContent(String logContent, int maxPoints) {
        if (logContent == null || logContent.trim().isEmpty()) {
            return Collections.emptyList();
        }
        String[] lines = logContent.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        List<GcSamplePoint> points = new ArrayList<GcSamplePoint>();

        long ygcCount = 0L;
        double ygcTimeSec = 0.0;
        long fgcCount = 0L;
        double fgcTimeSec = 0.0;
        long seqFallbackTs = System.currentTimeMillis() - lines.length * 1000L;

        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) {
                continue;
            }
            // 先尝试 JDK 9+ Unified 日志
            Matcher m9 = JDK9_EVENT_PATTERN.matcher(line);
            if (m9.find()) {
                long ts = extractTimestamp(line, JDK9_DATE_PATTERN, seqFallbackTs + i * 1000L);
                String desc = m9.group(1).toLowerCase(Locale.ROOT);
                boolean isFull = desc.contains("full");
                double beforeKb = toKb(m9.group(2), m9.group(3));
                double afterKb = m9.group(4) != null ? toKb(m9.group(4), m9.group(5)) : beforeKb;
                double totalKb = toKb(m9.group(6), m9.group(7));
                double pauseSec = parseDouble(m9.group(8), 0.0) / 1000.0;

                if (isFull) {
                    fgcCount++;
                    fgcTimeSec += pauseSec;
                } else {
                    ygcCount++;
                    ygcTimeSec += pauseSec;
                }
                double heapPct = totalKb > 0 ? (afterKb * 100.0) / totalKb : -1.0;
                points.add(new GcSamplePoint(
                        ts, "gc-log",
                        -1.0, -1.0, -1.0, heapPct, -1.0, -1.0,
                        -1.0, -1.0, totalKb, afterKb, -1.0, -1.0,
                        ygcCount, ygcTimeSec, fgcCount, fgcTimeSec, 0L, 0.0,
                        ygcTimeSec + fgcTimeSec, pauseSec));
                continue;
            }

            // 处理 JDK 8 G1 多行 [GC pause ... secs] 与随后的 [Eden: ... Heap: ...] 行
            Matcher g1Hdr = JDK8_PAUSE_HEADER_TIME.matcher(line);
            if (g1Hdr.find()) {
                long ts = extractTimestamp(line, JDK8_DATE_PATTERN, seqFallbackTs + i * 1000L);
                boolean isFull = line.contains("(full)");
                double pauseSec = parseDouble(g1Hdr.group(2), 0.0);
                double edenPct = -1.0;
                double oldPct = -1.0;
                double oldUsedKb = -1.0;
                double oldCapKb = -1.0;
                double edenUsedKb = -1.0;
                double edenCapKb = -1.0;
                // 向前窥视最多 40 行寻找对应的 [Eden: ... Heap: ...] 汇总行
                for (int k = i + 1; k < lines.length && k <= i + 45; k++) {
                    String sub = lines[k].trim();
                    if (sub.contains("[GC pause") || sub.contains("[Full GC")) {
                        break;
                    }
                    Matcher hm = JDK8_G1_HEAP_PATTERN.matcher(sub);
                    if (hm.find()) {
                        oldUsedKb = toKb(hm.group(1), hm.group(2));
                        oldCapKb = toKb(hm.group(3), hm.group(4));
                        if (oldCapKb > 0) {
                            oldPct = (oldUsedKb * 100.0) / oldCapKb;
                        }
                        Matcher em = JDK8_G1_EDEN_PATTERN.matcher(sub);
                        if (em.find()) {
                            edenUsedKb = toKb(em.group(1), em.group(2));
                            edenCapKb = toKb(em.group(3), em.group(4));
                            if (edenCapKb > 0) {
                                edenPct = (edenUsedKb * 100.0) / edenCapKb;
                            }
                        }
                        break;
                    }
                }
                if (oldCapKb > 0) {
                    if (isFull) {
                        fgcCount++;
                        fgcTimeSec += pauseSec;
                    } else {
                        ygcCount++;
                        ygcTimeSec += pauseSec;
                    }
                    points.add(new GcSamplePoint(
                            ts, "gc-log",
                            -1.0, -1.0, edenPct, oldPct, -1.0, -1.0,
                            edenCapKb, edenUsedKb, oldCapKb, oldUsedKb, -1.0, -1.0,
                            ygcCount, ygcTimeSec, fgcCount, fgcTimeSec, 0L, 0.0,
                            ygcTimeSec + fgcTimeSec, pauseSec));
                    continue;
                }
            }

            // 尝试 JDK 8 传统单行 GC 日志
            if ((line.contains("[GC") || line.contains("[Full GC")) && KB_ARROW_PATTERN.matcher(line).find()) {
                long ts = extractTimestamp(line, JDK8_DATE_PATTERN, seqFallbackTs + i * 1000L);
                boolean isFull = line.contains("[Full GC");
                double pauseSec = extractJdk8PauseSec(line);

                if (isFull) {
                    fgcCount++;
                    fgcTimeSec += pauseSec;
                } else {
                    ygcCount++;
                    ygcTimeSec += pauseSec;
                }

                double oldCapKb = -1.0;
                double oldUsedKb = -1.0;
                double oldPct = -1.0;
                Matcher oldM = JDK8_OLD_DETAIL_PATTERN.matcher(line);
                if (oldM.find()) {
                    oldUsedKb = parseDouble(oldM.group(2), -1.0);
                    oldCapKb = parseDouble(oldM.group(3), -1.0);
                    if (oldCapKb > 0 && oldUsedKb >= 0) {
                        oldPct = (oldUsedKb * 100.0) / oldCapKb;
                    }
                } else {
                    // 回退取整堆变化作为老年代/堆参考值
                    Matcher lastHeapM = KB_ARROW_PATTERN.matcher(line);
                    while (lastHeapM.find()) {
                        oldUsedKb = toKb(lastHeapM.group(3), lastHeapM.group(4));
                        oldCapKb = toKb(lastHeapM.group(5), lastHeapM.group(6));
                    }
                    if (oldCapKb > 0 && oldUsedKb >= 0) {
                        oldPct = (oldUsedKb * 100.0) / oldCapKb;
                    }
                }

                double metaCapKb = -1.0;
                double metaUsedKb = -1.0;
                double metaPct = -1.0;
                Matcher metaM = JDK8_META_DETAIL_PATTERN.matcher(line);
                if (metaM.find()) {
                    metaUsedKb = parseDouble(metaM.group(2), -1.0);
                    metaCapKb = parseDouble(metaM.group(3), -1.0);
                    if (metaCapKb > 0 && metaUsedKb >= 0) {
                        metaPct = (metaUsedKb * 100.0) / metaCapKb;
                    }
                }

                points.add(new GcSamplePoint(
                        ts, "gc-log",
                        -1.0, -1.0, -1.0, oldPct, metaPct, -1.0,
                        -1.0, -1.0, oldCapKb, oldUsedKb, metaCapKb, metaUsedKb,
                        ygcCount, ygcTimeSec, fgcCount, fgcTimeSec, 0L, 0.0,
                        ygcTimeSec + fgcTimeSec, pauseSec));
            }
        }

        if (maxPoints > 0 && points.size() > maxPoints) {
            return new ArrayList<GcSamplePoint>(points.subList(points.size() - maxPoints, points.size()));
        }
        return points;
    }

    private static double extractJdk8PauseSec(String line) {
        Matcher mReal = JDK8_REAL_TIME_PATTERN.matcher(line);
        double found = -1.0;
        while (mReal.find()) {
            found = parseDouble(mReal.group(1), -1.0);
        }
        if (found >= 0) {
            return found;
        }
        Matcher mTrail = JDK8_TRAILING_TIME_PATTERN.matcher(line);
        if (mTrail.find()) {
            return parseDouble(mTrail.group(1), 0.0);
        }
        return 0.0;
    }

    private static long extractTimestamp(String line, Pattern p, long fallback) {
        Matcher m = p.matcher(line);
        if (!m.find()) {
            return fallback;
        }
        String raw = m.group(1);
        String[] formats = new String[]{"yyyy-MM-dd'T'HH:mm:ss.SSS", "yyyy-MM-dd'T'HH:mm:ss"};
        for (int i = 0; i < formats.length; i++) {
            try {
                return new SimpleDateFormat(formats[i], Locale.ROOT).parse(raw).getTime();
            } catch (ParseException ignored) {
            }
        }
        return fallback;
    }

    private static double toKb(String valStr, String unit) {
        double val = parseDouble(valStr, 0.0);
        if ("G".equalsIgnoreCase(unit)) {
            return val * 1024.0 * 1024.0;
        }
        if ("M".equalsIgnoreCase(unit)) {
            return val * 1024.0;
        }
        if ("B".equalsIgnoreCase(unit)) {
            return val / 1024.0;
        }
        return val;
    }

    private static double parseDouble(String s, double fallback) {
        if (s == null || s.trim().isEmpty()) {
            return fallback;
        }
        try {
            return Double.parseDouble(s.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
