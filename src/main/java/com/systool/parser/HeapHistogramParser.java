package com.systool.parser;

import com.systool.model.HeapClassDiffItem;
import com.systool.model.HeapClassItem;
import com.systool.model.HeapDiffResult;
import com.systool.model.HeapHistogramSnapshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 堆对象直方图解析器与两次增量 Diff 分析引擎。
 */
public final class HeapHistogramParser {

    private static final Pattern ROW_PATTERN = Pattern.compile(
            "^\\s*(\\d+):\\s+(\\d+)\\s+(\\d+)\\s+(\\S+)(?:\\s+.*)?$");
    private static final Pattern TOTAL_PATTERN = Pattern.compile(
            "^Total\\s+(\\d+)\\s+(\\d+)");

    private HeapHistogramParser() {
    }

    public static HeapHistogramSnapshot parse(
            long sampleTimeMs,
            int targetPid,
            String sourceDescription,
            String output,
            int maxItems) {
        List<HeapClassItem> items = new ArrayList<HeapClassItem>();
        long totalInstances = 0L;
        long totalBytes = 0L;
        long sumInst = 0L;
        long sumBytes = 0L;

        if (output != null && !output.isEmpty()) {
            String[] lines = output.replace("\r\n", "\n").split("\n");
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i].trim();
                if (line.isEmpty()) {
                    continue;
                }
                Matcher tm = TOTAL_PATTERN.matcher(line);
                if (tm.find()) {
                    totalInstances = parseLong(tm.group(1), sumInst);
                    totalBytes = parseLong(tm.group(2), sumBytes);
                    continue;
                }
                Matcher rm = ROW_PATTERN.matcher(line);
                if (rm.matches()) {
                    int rank = (int) parseLong(rm.group(1), items.size() + 1);
                    long inst = parseLong(rm.group(2), 0L);
                    long bytes = parseLong(rm.group(3), 0L);
                    String prettyClass = prettifyClassName(rm.group(4));
                    sumInst += inst;
                    sumBytes += bytes;
                    if (maxItems <= 0 || items.size() < maxItems) {
                        items.add(new HeapClassItem(rank, prettyClass, inst, bytes));
                    }
                }
            }
        }
        if (totalInstances == 0L) {
            totalInstances = sumInst;
        }
        if (totalBytes == 0L) {
            totalBytes = sumBytes;
        }
        return new HeapHistogramSnapshot(
                sampleTimeMs, targetPid, sourceDescription, totalInstances, totalBytes, items, "");
    }

    /**
     * 计算两次堆对象直方图快照之间的类内存增长 Diff，按字节增量降序排列。
     */
    public static HeapDiffResult diff(HeapHistogramSnapshot before, HeapHistogramSnapshot after) {
        if (before == null || after == null) {
            return new HeapDiffResult(before, after, 0L, 0L, Collections.<HeapClassDiffItem>emptyList());
        }
        Map<String, HeapClassItem> beforeMap = new LinkedHashMap<String, HeapClassItem>();
        for (int i = 0; i < before.getItems().size(); i++) {
            HeapClassItem item = before.getItems().get(i);
            beforeMap.put(item.getClassName(), item);
        }
        Map<String, HeapClassItem> afterMap = new LinkedHashMap<String, HeapClassItem>();
        for (int i = 0; i < after.getItems().size(); i++) {
            HeapClassItem item = after.getItems().get(i);
            afterMap.put(item.getClassName(), item);
        }

        Set<String> allClasses = new LinkedHashSet<String>();
        allClasses.addAll(afterMap.keySet());
        allClasses.addAll(beforeMap.keySet());

        List<HeapClassDiffItem> diffItems = new ArrayList<HeapClassDiffItem>();
        for (String cls : allClasses) {
            HeapClassItem b = beforeMap.get(cls);
            HeapClassItem a = afterMap.get(cls);
            long bInst = b == null ? 0L : b.getInstances();
            long bBytes = b == null ? 0L : b.getBytes();
            long aInst = a == null ? 0L : a.getInstances();
            long aBytes = a == null ? 0L : a.getBytes();
            long dInst = aInst - bInst;
            long dBytes = aBytes - bBytes;
            if (dInst != 0L || dBytes != 0L) {
                diffItems.add(new HeapClassDiffItem(cls, bInst, aInst, dInst, bBytes, aBytes, dBytes));
            }
        }

        Collections.sort(diffItems, new Comparator<HeapClassDiffItem>() {
            @Override
            public int compare(HeapClassDiffItem x, HeapClassDiffItem y) {
                int c = Long.compare(y.getDeltaBytes(), x.getDeltaBytes());
                if (c != 0) {
                    return c;
                }
                return Long.compare(y.getDeltaInstances(), x.getDeltaInstances());
            }
        });

        return new HeapDiffResult(
                before,
                after,
                after.getTotalBytes() - before.getTotalBytes(),
                after.getTotalInstances() - before.getTotalInstances(),
                diffItems);
    }

    /**
     * 将 JVM 内部类型签名（如 [B、[Ljava.lang.String;）转为易读类名。
     */
    public static String prettifyClassName(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        int dims = 0;
        while (dims < raw.length() && raw.charAt(dims) == '[') {
            dims++;
        }
        if (dims == 0) {
            return raw;
        }
        String base = raw.substring(dims);
        String readable;
        if ("B".equals(base)) {
            readable = "byte";
        } else if ("C".equals(base)) {
            readable = "char";
        } else if ("D".equals(base)) {
            readable = "double";
        } else if ("F".equals(base)) {
            readable = "float";
        } else if ("I".equals(base)) {
            readable = "int";
        } else if ("J".equals(base)) {
            readable = "long";
        } else if ("S".equals(base)) {
            readable = "short";
        } else if ("Z".equals(base)) {
            readable = "boolean";
        } else if (base.startsWith("L") && base.endsWith(";")) {
            readable = base.substring(1, base.length() - 1);
        } else {
            readable = base;
        }
        StringBuilder sb = new StringBuilder(readable);
        for (int i = 0; i < dims; i++) {
            sb.append("[]");
        }
        return sb.toString();
    }

    private static long parseLong(String s, long fallback) {
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
