package com.systool.collector;

import com.systool.model.HotMethodItem;
import com.systool.model.HotThreadItem;
import com.systool.model.HotThreadReport;
import com.systool.model.JavaProcessInfo;
import com.systool.model.ThreadDumpSnapshot;
import com.systool.model.ThreadInfo;
import com.systool.parser.ProcStatParser;
import com.systool.parser.StackDiffAnalyzer;
import com.systool.util.CommandExecutor;
import com.systool.util.CommandResult;
import com.systool.util.OsDetector;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * CPU 热点线程采集器（Linux /proc 精准 ΔCPU + view 只读 OS 级热点 + macOS 双模式）。
 */
public class HotThreadCollector {

    private final ThreadDumpCollector threadDumpCollector;

    public HotThreadCollector(ThreadDumpCollector threadDumpCollector) {
        this.threadDumpCollector = threadDumpCollector;
    }

    public HotThreadReport collect(JavaProcessInfo proc, ThreadDumpSnapshot cachedDump) {
        if (proc == null) {
            return new HotThreadReport(
                    System.currentTimeMillis(), 0L, "无目标进程", false, false,
                    Collections.<HotThreadItem>emptyList(),
                    Collections.<HotMethodItem>emptyList(),
                    Collections.<String>emptyList(),
                    "请先选择目标 Java 进程");
        }
        if (OsDetector.isLinux()) {
            return collectLinux(proc, cachedDump);
        }
        return collectMacOrFallback(proc, cachedDump);
    }

    private HotThreadReport collectLinux(JavaProcessInfo proc, ThreadDumpSnapshot cachedDump) {
        int pid = proc.getPid();
        long windowMs = 1000L;
        long t1Nanos = System.nanoTime();
        Map<Long, ProcStatParser.TaskStatSample> first = readLinuxTaskStats(pid);
        if (!first.isEmpty()) {
            sleepQuietly(windowMs);
            long t2Nanos = System.nanoTime();
            long elapsedNanos = Math.max(1L, t2Nanos - t1Nanos);
            Map<Long, ProcStatParser.TaskStatSample> second = readLinuxTaskStats(pid);

            // 若有权限则抓一次 jstack 关联堆栈；view 只读无权时回退 cachedDump（如有离线导入）或纯 OS 级热点
            ThreadDumpSnapshot dump = null;
            boolean readOnly = OsDetector.isReadOnlyFor(proc.getOwnerUser());
            if (!readOnly) {
                ThreadDumpCollector.DumpCollectResult res = threadDumpCollector.capture(proc);
                if (res.isSuccess()) {
                    dump = res.getSnapshot();
                }
            }
            if (dump == null) {
                dump = cachedDump;
            }

            Map<Long, ThreadInfo> nidMap = buildNidMap(dump);
            long clkTck = OsDetector.getLinuxClkTck();
            List<HotThreadItem> items = new ArrayList<HotThreadItem>();

            for (ProcStatParser.TaskStatSample s2 : second.values()) {
                ProcStatParser.TaskStatSample s1 = first.get(s2.getTid());
                long deltaTicks = s1 == null ? 0L : Math.max(0L, s2.getTotalTicks() - s1.getTotalTicks());
                double cpuPct = ProcStatParser.computeInstantCpuPercent(deltaTicks, elapsedNanos, clkTck);
                double cpuDeltaMs = (deltaTicks * 1000.0) / clkTck;
                ThreadInfo ti = nidMap.get(s2.getTid());
                String tName = ti != null ? ti.getName() : s2.getComm();
                String state = ti != null ? ti.getState().getDisplayName() : String.valueOf(s2.getState());
                String nidHex = "0x" + Long.toHexString(s2.getTid());

                items.add(new HotThreadItem(
                        nidHex, s2.getTid(), tName, state,
                        cpuPct, cpuDeltaMs,
                        deltaTicks > 0 ? 1 : 0, 1, ti));
            }

            Collections.sort(items, new Comparator<HotThreadItem>() {
                @Override
                public int compare(HotThreadItem a, HotThreadItem b) {
                    return Double.compare(b.getCpuPercent(), a.getCpuPercent());
                }
            });

            boolean osOnly = (dump == null);
            List<HotMethodItem> hotMethods = dump == null
                    ? Collections.<HotMethodItem>emptyList()
                    : StackDiffAnalyzer.aggregateHotMethods(Collections.singletonList(dump));

            String srcDesc = osOnly
                    ? "Linux /proc/" + pid + "/task (只读OS级精确CPU)"
                    : "Linux /proc/" + pid + "/task + jstack堆栈关联";
            String note = osOnly
                    ? "当前为 view 只读模式且未导入离线堆栈，已精准展示 OS 线程 CPU 排行与 nid（可通过 [3] JStack 按 i 导入离线堆栈关联Java代码）。"
                    : "";

            return new HotThreadReport(
                    System.currentTimeMillis(), windowMs, srcDesc,
                    true, osOnly, items, hotMethods, Collections.<String>emptyList(), note);
        }

        // 回退 top -H -b -n 2
        CommandResult topRes = CommandExecutor.execute(
                6000L, "top", "-H", "-b", "-n", "2", "-d", "1", "-p", String.valueOf(pid));
        List<String> overview = new ArrayList<String>();
        if (topRes.isSuccess()) {
            String[] lines = topRes.getStdout().split("\n");
            int limit = Math.min(25, lines.length);
            for (int i = 0; i < limit; i++) {
                overview.add(lines[i]);
            }
        }
        return new HotThreadReport(
                System.currentTimeMillis(), 1000L, "top -H 回退概览",
                false, true, Collections.<HotThreadItem>emptyList(),
                Collections.<HotMethodItem>emptyList(), overview,
                topRes.isSuccess() ? "仅获取到 top -H 线程概览" : "线程热点采集失败: " + topRes.getFailureReason());
    }

    private HotThreadReport collectMacOrFallback(JavaProcessInfo proc, ThreadDumpSnapshot cachedDump) {
        List<String> osOverview = readMacOsThreadOverview(proc.getPid());
        ThreadDumpCollector.DumpCollectResult r1 = threadDumpCollector.capture(proc);
        if (!r1.isSuccess()) {
            if (cachedDump != null && !cachedDump.getThreads().isEmpty()) {
                return buildActiveHeuristicReport(
                        Collections.singletonList(cachedDump), osOverview, 0L,
                        "离线堆栈活跃度分析", "在线 jstack 不可用，基于已加载堆栈分析");
            }
            return new HotThreadReport(
                    System.currentTimeMillis(), 0L, "系统线程概览",
                    false, true, Collections.<HotThreadItem>emptyList(),
                    Collections.<HotMethodItem>emptyList(), osOverview,
                    r1.getErrorMessage());
        }

        ThreadDumpSnapshot s1 = r1.getSnapshot();
        if (hasCpuTimeField(s1)) {
            long windowMs = 1000L;
            sleepQuietly(windowMs);
            ThreadDumpCollector.DumpCollectResult r2 = threadDumpCollector.capture(proc);
            if (r2.isSuccess()) {
                return buildExactJstackCpuReport(s1, r2.getSnapshot(), windowMs, osOverview);
            }
        }

        // JDK 8 macOS：进行 3 轮快速采样，估算非空闲 RUNNABLE 活跃度
        List<ThreadDumpSnapshot> rounds = new ArrayList<ThreadDumpSnapshot>();
        rounds.add(s1);
        long start = System.currentTimeMillis();
        for (int i = 0; i < 2; i++) {
            sleepQuietly(400L);
            ThreadDumpCollector.DumpCollectResult next = threadDumpCollector.capture(proc);
            if (next.isSuccess()) {
                rounds.add(next.getSnapshot());
            }
        }
        long elapsed = System.currentTimeMillis() - start;
        return buildActiveHeuristicReport(
                rounds, osOverview, elapsed,
                "macOS JDK8 多轮活跃堆栈估算 (" + rounds.size() + "轮) + ps -M",
                "JDK 8 jstack 不含 cpu=ms 字段，已通过多轮剔除空闲阻塞后的活跃堆栈频率排行");
    }

    private HotThreadReport buildExactJstackCpuReport(
            ThreadDumpSnapshot s1,
            ThreadDumpSnapshot s2,
            long windowMs,
            List<String> osOverview) {
        Map<String, ThreadInfo> firstMap = new LinkedHashMap<String, ThreadInfo>();
        for (int i = 0; i < s1.getThreads().size(); i++) {
            ThreadInfo t = s1.getThreads().get(i);
            firstMap.put(t.getIdentityKey(), t);
        }

        List<HotThreadItem> items = new ArrayList<HotThreadItem>();
        for (int i = 0; i < s2.getThreads().size(); i++) {
            ThreadInfo t2 = s2.getThreads().get(i);
            ThreadInfo t1 = firstMap.get(t2.getIdentityKey());
            double deltaMs = (t1 != null && t1.getCpuMs() >= 0 && t2.getCpuMs() >= 0)
                    ? Math.max(0.0, t2.getCpuMs() - t1.getCpuMs())
                    : 0.0;
            double cpuPct = windowMs > 0 ? (deltaMs * 100.0) / windowMs : 0.0;
            items.add(new HotThreadItem(
                    t2.getNidHex(), t2.getNidDec(), t2.getName(),
                    t2.getState().getDisplayName(), cpuPct, deltaMs,
                    deltaMs > 0 ? 1 : 0, 1, t2));
        }

        Collections.sort(items, new Comparator<HotThreadItem>() {
            @Override
            public int compare(HotThreadItem a, HotThreadItem b) {
                return Double.compare(b.getCpuPercent(), a.getCpuPercent());
            }
        });

        List<HotMethodItem> methods = StackDiffAnalyzer.aggregateHotMethods(Collections.singletonList(s2));
        return new HotThreadReport(
                System.currentTimeMillis(), windowMs, "jstack cpu=ms 双点差值精确计算",
                true, false, items, methods, osOverview, "");
    }

    private HotThreadReport buildActiveHeuristicReport(
            List<ThreadDumpSnapshot> rounds,
            List<String> osOverview,
            long windowMs,
            String srcDesc,
            String note) {
        int totalRounds = rounds.size();
        Map<String, Integer> activeHits = new LinkedHashMap<String, Integer>();
        Map<String, ThreadInfo> latestMap = new LinkedHashMap<String, ThreadInfo>();

        for (int r = 0; r < rounds.size(); r++) {
            List<ThreadInfo> threads = rounds.get(r).getThreads();
            for (int i = 0; i < threads.size(); i++) {
                ThreadInfo ti = threads.get(i);
                String key = ti.getIdentityKey();
                latestMap.put(key, ti);
                if (StackDiffAnalyzer.isActiveRunnable(ti)) {
                    activeHits.put(key, (activeHits.containsKey(key) ? activeHits.get(key) : 0) + 1);
                } else if (!activeHits.containsKey(key)) {
                    activeHits.put(key, 0);
                }
            }
        }

        List<HotThreadItem> items = new ArrayList<HotThreadItem>();
        for (Map.Entry<String, ThreadInfo> e : latestMap.entrySet()) {
            ThreadInfo ti = e.getValue();
            int hits = activeHits.containsKey(e.getKey()) ? activeHits.get(e.getKey()) : 0;
            double scorePct = totalRounds > 0 ? (hits * 100.0) / totalRounds : 0.0;
            items.add(new HotThreadItem(
                    ti.getNidHex(), ti.getNidDec(), ti.getName(),
                    ti.getState().getDisplayName(), scorePct, -1.0,
                    hits, totalRounds, ti));
        }

        Collections.sort(items, new Comparator<HotThreadItem>() {
            @Override
            public int compare(HotThreadItem a, HotThreadItem b) {
                int c = Integer.compare(b.getActiveSampleHits(), a.getActiveSampleHits());
                if (c != 0) {
                    return c;
                }
                boolean aRun = "RUNNABLE".equals(a.getState());
                boolean bRun = "RUNNABLE".equals(b.getState());
                if (aRun != bRun) {
                    return aRun ? -1 : 1;
                }
                return a.getThreadName().compareTo(b.getThreadName());
            }
        });

        List<HotMethodItem> methods = StackDiffAnalyzer.aggregateHotMethods(rounds);
        return new HotThreadReport(
                System.currentTimeMillis(), windowMs, srcDesc,
                false, false, items, methods, osOverview, note);
    }

    private Map<Long, ProcStatParser.TaskStatSample> readLinuxTaskStats(int pid) {
        Map<Long, ProcStatParser.TaskStatSample> map = new LinkedHashMap<Long, ProcStatParser.TaskStatSample>();
        File taskDir = new File("/proc/" + pid + "/task");
        if (!taskDir.isDirectory() || !taskDir.canRead()) {
            return map;
        }
        File[] tids = taskDir.listFiles();
        if (tids == null) {
            return map;
        }
        for (int i = 0; i < tids.length; i++) {
            File statFile = new File(tids[i], "stat");
            if (!statFile.isFile() || !statFile.canRead()) {
                continue;
            }
            try {
                byte[] bytes = Files.readAllBytes(statFile.toPath());
                ProcStatParser.TaskStatSample sample = ProcStatParser.parseProcTaskStat(
                        new String(bytes, StandardCharsets.UTF_8));
                if (sample != null) {
                    map.put(sample.getTid(), sample);
                }
            } catch (Exception ignored) {
            }
        }
        return map;
    }

    private List<String> readMacOsThreadOverview(int pid) {
        List<String> lines = new ArrayList<String>();
        if (!OsDetector.isMacOs()) {
            return lines;
        }
        CommandResult res = CommandExecutor.execute(2500L, "ps", "-M", "-p", String.valueOf(pid));
        if (res.isSuccess()) {
            String[] raw = res.getStdout().split("\n");
            int limit = Math.min(18, raw.length);
            for (int i = 0; i < limit; i++) {
                lines.add(raw[i]);
            }
        }
        return lines;
    }

    private static boolean hasCpuTimeField(ThreadDumpSnapshot snap) {
        List<ThreadInfo> threads = snap.getThreads();
        for (int i = 0; i < threads.size(); i++) {
            if (threads.get(i).getCpuMs() >= 0) {
                return true;
            }
        }
        return false;
    }

    private static Map<Long, ThreadInfo> buildNidMap(ThreadDumpSnapshot dump) {
        Map<Long, ThreadInfo> map = new LinkedHashMap<Long, ThreadInfo>();
        if (dump == null) {
            return map;
        }
        List<ThreadInfo> list = dump.getThreads();
        for (int i = 0; i < list.size(); i++) {
            ThreadInfo ti = list.get(i);
            if (ti.getNidDec() > 0) {
                map.put(ti.getNidDec(), ti);
            }
        }
        return map;
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
