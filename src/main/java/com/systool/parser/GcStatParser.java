package com.systool.parser;

import com.systool.model.GcSamplePoint;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * jstat -gcutil 与 jstat -gc 动态表头解析器（兼容 JDK 8/11/17/21）。
 */
public final class GcStatParser {

    private GcStatParser() {
    }

    /**
     * 组合解析单次 jstat -gcutil 与 jstat -gc 输出为完整 GcSamplePoint。
     */
    public static GcSamplePoint parseCombined(long sampleTimeMs, String gcutilOutput, String gcOutput) {
        Map<String, String> utilCols = parseSingleRowTable(gcutilOutput);
        Map<String, String> gcCols = parseSingleRowTable(gcOutput);

        if (utilCols.isEmpty() && gcCols.isEmpty()) {
            return null;
        }

        double s0 = parseDouble(utilCols.get("S0"), -1.0);
        double s1 = parseDouble(utilCols.get("S1"), -1.0);
        double e = parseDouble(utilCols.get("E"), -1.0);
        double o = parseDouble(utilCols.get("O"), -1.0);
        double m = parseDouble(utilCols.get("M"), -1.0);
        double ccs = parseDouble(utilCols.get("CCS"), -1.0);

        double ec = parseDouble(gcCols.get("EC"), -1.0);
        double eu = parseDouble(gcCols.get("EU"), -1.0);
        double oc = parseDouble(gcCols.get("OC"), -1.0);
        double ou = parseDouble(gcCols.get("OU"), -1.0);
        double mc = parseDouble(gcCols.get("MC"), -1.0);
        double mu = parseDouble(gcCols.get("MU"), -1.0);

        // 若 gcutil 缺失但 gc 容量可用，反算百分比
        if (e < 0 && ec > 0 && eu >= 0) {
            e = (eu * 100.0) / ec;
        }
        if (o < 0 && oc > 0 && ou >= 0) {
            o = (ou * 100.0) / oc;
        }
        if (m < 0 && mc > 0 && mu >= 0) {
            m = (mu * 100.0) / mc;
        }

        Map<String, String> primary = utilCols.isEmpty() ? gcCols : utilCols;
        long ygc = parseLong(firstNonNull(utilCols.get("YGC"), gcCols.get("YGC")), 0L);
        double ygct = parseDouble(firstNonNull(utilCols.get("YGCT"), gcCols.get("YGCT")), 0.0);
        long fgc = parseLong(firstNonNull(utilCols.get("FGC"), gcCols.get("FGC")), 0L);
        double fgct = parseDouble(firstNonNull(utilCols.get("FGCT"), gcCols.get("FGCT")), 0.0);
        long cgc = parseLong(firstNonNull(utilCols.get("CGC"), gcCols.get("CGC")), 0L);
        double cgct = parseDouble(firstNonNull(utilCols.get("CGCT"), gcCols.get("CGCT")), 0.0);
        double gct = parseDouble(firstNonNull(primary.get("GCT"), gcCols.get("GCT")), ygct + fgct + cgct);

        return new GcSamplePoint(
                sampleTimeMs,
                "jstat",
                s0, s1, e, o, m, ccs,
                ec, eu, oc, ou, mc, mu,
                ygc, ygct, fgc, fgct, cgc, cgct, gct,
                -1.0);
    }

    public static Map<String, String> parseSingleRowTable(String output) {
        Map<String, String> result = new LinkedHashMap<String, String>();
        if (output == null || output.trim().isEmpty()) {
            return result;
        }
        String[] lines = output.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        String[] headers = null;
        String[] values = null;
        for (int i = 0; i < lines.length; i++) {
            String trimmed = lines[i].trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (headers == null) {
                headers = trimmed.split("\\s+");
            } else {
                values = trimmed.split("\\s+");
                break;
            }
        }
        if (headers == null || values == null) {
            return result;
        }
        int len = Math.min(headers.length, values.length);
        for (int i = 0; i < len; i++) {
            result.put(headers[i].toUpperCase(Locale.ROOT), values[i]);
        }
        return result;
    }

    private static String firstNonNull(String a, String b) {
        if (a != null && !a.trim().isEmpty() && !"-".equals(a.trim())) {
            return a;
        }
        return b;
    }

    private static double parseDouble(String raw, double fallback) {
        if (raw == null) {
            return fallback;
        }
        String s = raw.trim();
        if (s.isEmpty() || "-".equals(s)) {
            return fallback;
        }
        try {
            return Double.parseDouble(s.replace(',', '.'));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static long parseLong(String raw, long fallback) {
        if (raw == null) {
            return fallback;
        }
        String s = raw.trim();
        if (s.isEmpty() || "-".equals(s)) {
            return fallback;
        }
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
