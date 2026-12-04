package com.systool.parser;

import com.systool.model.ThreadInfo;
import com.systool.model.ThreadPoolSummary;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 线程池健康画像分析器（根据线程名规律归一化聚合）。
 */
public final class ThreadPoolAnalyzer {

    private static final Pattern NUMBER_TOKEN = Pattern.compile("\\d+");
    private static final Pattern HEX_LONG_TOKEN = Pattern.compile("0x[0-9a-fA-F]{4,}");

    private ThreadPoolAnalyzer() {
    }

    public static List<ThreadPoolSummary> analyze(List<ThreadInfo> threads) {
        if (threads == null || threads.isEmpty()) {
            return Collections.emptyList();
        }
        Map<String, PoolAccumulator> groups = new LinkedHashMap<String, PoolAccumulator>();
        for (int i = 0; i < threads.size(); i++) {
            ThreadInfo t = threads.get(i);
            String pattern = normalizePoolName(t.getName());
            PoolAccumulator acc = groups.get(pattern);
            if (acc == null) {
                acc = new PoolAccumulator(pattern);
                groups.put(pattern, acc);
            }
            acc.add(t);
        }

        List<ThreadPoolSummary> result = new ArrayList<ThreadPoolSummary>(groups.size());
        for (PoolAccumulator acc : groups.values()) {
            result.add(acc.toSummary());
        }

        Collections.sort(result, new Comparator<ThreadPoolSummary>() {
            @Override
            public int compare(ThreadPoolSummary a, ThreadPoolSummary b) {
                int byCount = Integer.compare(b.getTotalCount(), a.getTotalCount());
                if (byCount != 0) {
                    return byCount;
                }
                return Double.compare(b.getBusyPercent(), a.getBusyPercent());
            }
        });
        return result;
    }

    /**
     * 将线程名中的编号与端口后序号归一化为线程池模式名，例如 http-nio-8080-exec-12 -> http-nio-*-exec-*。
     */
    public static String normalizePoolName(String threadName) {
        if (threadName == null || threadName.trim().isEmpty()) {
            return "(未命名线程)";
        }
        String name = threadName.trim();
        name = HEX_LONG_TOKEN.matcher(name).replaceAll("*");
        // 对纯数字段进行归一化，但尽量保留常见如 pool-1-thread-2 中的前缀语义
        String replaced = NUMBER_TOKEN.matcher(name).replaceAll("*");
        // 合并连续星号
        while (replaced.contains("**")) {
            replaced = replaced.replace("**", "*");
        }
        return replaced;
    }

    private static final class PoolAccumulator {
        private final String pattern;
        private int total;
        private int runnable;
        private int blocked;
        private int waiting;
        private int timedWaiting;
        private String sampleTopFrame = "";

        private PoolAccumulator(String pattern) {
            this.pattern = pattern;
        }

        private void add(ThreadInfo t) {
            total++;
            ThreadInfo.ThreadState st = t.getState();
            if (st == ThreadInfo.ThreadState.RUNNABLE) {
                runnable++;
            } else if (st == ThreadInfo.ThreadState.BLOCKED) {
                blocked++;
            } else if (st == ThreadInfo.ThreadState.WAITING) {
                waiting++;
            } else if (st == ThreadInfo.ThreadState.TIMED_WAITING) {
                timedWaiting++;
            }
            if (sampleTopFrame.isEmpty() && !t.getStackFrames().isEmpty()) {
                sampleTopFrame = t.getStackFrames().get(0);
            } else if (st == ThreadInfo.ThreadState.RUNNABLE && !t.getStackFrames().isEmpty()) {
                sampleTopFrame = t.getStackFrames().get(0);
            }
        }

        private ThreadPoolSummary toSummary() {
            double busy = total == 0 ? 0.0 : ((runnable + blocked) * 100.0) / total;
            return new ThreadPoolSummary(
                    pattern, total, runnable, blocked, waiting, timedWaiting, busy, sampleTopFrame);
        }
    }
}
