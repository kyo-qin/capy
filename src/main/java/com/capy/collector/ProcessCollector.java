package com.capy.collector;

import com.capy.model.GcSamplePoint;
import com.capy.model.JavaProcessInfo;
import com.capy.model.NetworkAnalysisResult;
import com.capy.model.NetworkListenAggregate;
import com.capy.model.ProcessDeepResource;
import com.capy.model.SystemHealthSnapshot;
import com.capy.parser.ProcStatParser;
import com.capy.util.CommandExecutor;
import com.capy.util.CommandResult;
import com.capy.util.OsDetector;

import java.io.File;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 本地 Java 进程发现与资源采集器（不强依赖 jps，支持选中应用按需加载深度资源）。
 */
public class ProcessCollector {

    private static final Pattern XMS_PATTERN = Pattern.compile("(?:^|\\s)-Xms(\\S+)");
    private static final Pattern XMX_PATTERN = Pattern.compile("(?:^|\\s)-Xmx(\\S+)");
    private static final Pattern XLOGGC_PATTERN = Pattern.compile("(?:^|\\s)-Xloggc:(\\S+)");
    private static final Pattern XLOG_UNIFIED_PATTERN = Pattern.compile("(?:^|\\s)-Xlog:gc[^\\s]*:file=([^:\\s]+)");
    private static final Pattern PORT_PROP_PATTERN = Pattern.compile("(?:server\\.port|dubbo\\.protocol\\.port|management\\.server\\.port)=(\\d+)");
    private static final Pattern PORT_CLI_PATTERN = Pattern.compile("--server\\.port=(\\d+)");

    private final JdkToolLocator toolLocator;
    private final SystemHealthCollector systemHealthCollector;
    private final int selfPid;
    private final Map<Integer, Long> lastLinuxProcTicks = new LinkedHashMap<Integer, Long>();
    private long lastLinuxSampleNanos = 0L;

    public ProcessCollector(JdkToolLocator toolLocator) {
        this.toolLocator = toolLocator;
        this.systemHealthCollector = new SystemHealthCollector();
        this.selfPid = detectSelfPid();
    }

    /**
     * 轻量扫描本机全部 Java 进程（合并 ps 与 jps -lv，过滤 jps 与 Capy 自身）。
     */
    public List<JavaProcessInfo> listJavaProcesses() {
        Map<Integer, ProcStatParser.PsProcessRow> psMap = new LinkedHashMap<Integer, ProcStatParser.PsProcessRow>();
        String psNote = "";

        CommandResult psRes = CommandExecutor.execute(
                5000L, "ps", "-eo", "pid,ppid,user,%cpu,%mem,rss,etime,args");
        if (psRes.isSuccess()) {
            List<ProcStatParser.PsProcessRow> rows = ProcStatParser.parsePsOutput(psRes.getStdout());
            for (int i = 0; i < rows.size(); i++) {
                ProcStatParser.PsProcessRow row = rows.get(i);
                psMap.put(row.getPid(), row);
            }
        } else {
            psNote = "ps资源采集受限(" + psRes.getFailureReason() + ")";
        }

        // jps -lv 补充（如存在）
        Map<Integer, String> jpsMap = new LinkedHashMap<Integer, String>();
        JdkToolLocator.ToolLocateResult jpsTool = toolLocator.locate("jps", null);
        if (jpsTool.isFound()) {
            CommandResult jpsRes = CommandExecutor.execute(5000L, jpsTool.getExecutablePath(), "-lv");
            if (jpsRes.isSuccess()) {
                parseJpsLines(jpsRes.getStdout(), jpsMap);
            }
        }

        Map<Integer, JavaProcessInfo> merged = new LinkedHashMap<Integer, JavaProcessInfo>();
        List<Integer> linuxCandidatePids = new ArrayList<Integer>();

        // 1. 从 ps 中筛选 Java 进程
        for (ProcStatParser.PsProcessRow row : psMap.values()) {
            int pid = row.getPid();
            if (pid == selfPid) {
                continue;
            }
            if (!isJavaProcessCommand(row.getCommandLine()) && !jpsMap.containsKey(pid)) {
                continue;
            }
            if (isExcludedToolProcess(row.getCommandLine(), jpsMap.get(pid))) {
                continue;
            }
            linuxCandidatePids.add(pid);
            merged.put(pid, buildProcessInfo(
                    pid, row.getPpid(), row.getUser(), row.getCommandLine(),
                    jpsMap.get(pid), row.getCpuPercent(), row.getMemPercent(),
                    row.getRssKb(), row.getElapsedTime(), psNote));
        }

        // 2. 补充 jps 有但 ps 未命中的进程
        for (Map.Entry<Integer, String> entry : jpsMap.entrySet()) {
            int pid = entry.getKey();
            if (pid == selfPid || merged.containsKey(pid)) {
                continue;
            }
            String jpsRest = entry.getValue();
            if (isExcludedToolProcess(jpsRest, jpsRest)) {
                continue;
            }
            linuxCandidatePids.add(pid);
            String procCmd = readLinuxProcCmdline(pid);
            String finalCmd = procCmd.isEmpty() ? jpsRest : procCmd;
            String owner = readLinuxProcOwnerFallback(pid);
            merged.put(pid, buildProcessInfo(
                    pid, -1, owner, finalCmd, jpsRest,
                    -1.0, -1.0, readLinuxProcRssKb(pid), "-", psNote));
        }

        // Linux 上将 ps 的进程生命周期平均 %cpu 替换为与 top 一致的瞬时 CPU%
        if (OsDetector.isLinux() && !linuxCandidatePids.isEmpty()) {
            applyLinuxInstantCpu(merged, linuxCandidatePids);
        }

        List<JavaProcessInfo> list = new ArrayList<JavaProcessInfo>(merged.values());
        Collections.sort(list, new Comparator<JavaProcessInfo>() {
            @Override
            public int compare(JavaProcessInfo a, JavaProcessInfo b) {
                return Double.compare(b.getCpuPercent(), a.getCpuPercent());
            }
        });
        return list;
    }

    private synchronized void applyLinuxInstantCpu(
            Map<Integer, JavaProcessInfo> merged,
            List<Integer> pids) {
        long nowNanos = System.nanoTime();
        Map<Integer, Long> firstTicks = readLinuxProcTotalTicks(pids);
        if (firstTicks.isEmpty()) {
            return;
        }

        Map<Integer, Double> instantCpuMap = new LinkedHashMap<Integer, Double>();
        long cacheElapsed = nowNanos - lastLinuxSampleNanos;
        boolean canUseCache = lastLinuxSampleNanos > 0L
                && cacheElapsed >= 300_000_000L
                && cacheElapsed <= 30_000_000_000L;

        List<Integer> missingPids = new ArrayList<Integer>();
        long clkTck = OsDetector.getLinuxClkTck();
        for (int i = 0; i < pids.size(); i++) {
            int pid = pids.get(i);
            Long cur = firstTicks.get(pid);
            if (cur == null) {
                continue;
            }
            Long prev = canUseCache ? lastLinuxProcTicks.get(pid) : null;
            if (prev != null) {
                long delta = Math.max(0L, cur - prev);
                instantCpuMap.put(pid, ProcStatParser.computeInstantCpuPercent(delta, cacheElapsed, clkTck));
            } else {
                missingPids.add(pid);
            }
        }

        Map<Integer, Long> latestTicks = firstTicks;
        long latestNanos = nowNanos;
        if (!missingPids.isEmpty()) {
            try {
                Thread.sleep(300L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            long secondNanos = System.nanoTime();
            long shortElapsed = secondNanos - nowNanos;
            Map<Integer, Long> secondTicks = readLinuxProcTotalTicks(missingPids);
            for (int i = 0; i < missingPids.size(); i++) {
                int pid = missingPids.get(i);
                Long t1 = firstTicks.get(pid);
                Long t2 = secondTicks.get(pid);
                if (t1 != null && t2 != null && shortElapsed > 0) {
                    long delta = Math.max(0L, t2 - t1);
                    instantCpuMap.put(pid, ProcStatParser.computeInstantCpuPercent(delta, shortElapsed, clkTck));
                    latestTicks.put(pid, t2);
                }
            }
            latestNanos = secondNanos;
        }

        lastLinuxProcTicks.clear();
        lastLinuxProcTicks.putAll(latestTicks);
        lastLinuxSampleNanos = latestNanos;

        for (Map.Entry<Integer, Double> entry : instantCpuMap.entrySet()) {
            JavaProcessInfo old = merged.get(entry.getKey());
            if (old == null) {
                continue;
            }
            double avgCpu = old.getAvgCpuPercent();
            if (avgCpu < 0) {
                avgCpu = readLinuxLifecycleAvgCpu(old.getPid(), latestTicks.get(old.getPid()), clkTck);
            }
            merged.put(entry.getKey(), new JavaProcessInfo(
                    old.getPid(), old.getPpid(), old.getOwnerUser(), old.getAppName(),
                    old.getMainClass(), old.getExecutablePath(), old.getWorkingDir(),
                    old.getCommandLine(), old.getXms(), old.getXmx(),
                    old.getGcCollector(), old.getGcLogPath(), old.getHintedPort(),
                    old.getJvmFlags(), entry.getValue(), avgCpu, old.getMemPercent(),
                    old.getRssKb(), old.getThreadCount(), old.getElapsedTime(), old.getResourceNote()));
        }
    }

    private static double readLinuxLifecycleAvgCpu(int pid, Long totalTicks, long clkTck) {
        if (totalTicks == null || totalTicks < 0 || clkTck <= 0) {
            return -1.0;
        }
        try {
            String uptimeRaw = new String(Files.readAllBytes(Paths.get("/proc/uptime")), StandardCharsets.UTF_8).trim();
            double uptimeSec = Double.parseDouble(uptimeRaw.split("\\s+")[0]);
            String statRaw = new String(Files.readAllBytes(Paths.get("/proc/" + pid + "/stat")), StandardCharsets.UTF_8);
            int closeParen = statRaw.lastIndexOf(')');
            if (closeParen < 0) {
                return -1.0;
            }
            String[] fields = statRaw.substring(closeParen + 1).trim().split("\\s+");
            // ')' 之后第 19 字段为原 stat 第 22 字段 starttime (ticks)
            if (fields.length <= 19) {
                return -1.0;
            }
            long startTicks = Long.parseLong(fields[19]);
            double procElapsedSec = uptimeSec - ((double) startTicks / (double) clkTck);
            if (procElapsedSec <= 0.1) {
                return -1.0;
            }
            return (((double) totalTicks / (double) clkTck) / procElapsedSec) * 100.0;
        } catch (Exception e) {
            return -1.0;
        }
    }

    private static Map<Integer, Long> readLinuxProcTotalTicks(List<Integer> pids) {
        Map<Integer, Long> map = new LinkedHashMap<Integer, Long>();
        for (int i = 0; i < pids.size(); i++) {
            int pid = pids.get(i);
            try {
                File f = new File("/proc/" + pid + "/stat");
                if (!f.isFile() || !f.canRead()) {
                    continue;
                }
                byte[] bytes = Files.readAllBytes(f.toPath());
                ProcStatParser.TaskStatSample sample = ProcStatParser.parseProcTaskStat(
                        new String(bytes, StandardCharsets.UTF_8));
                if (sample != null) {
                    map.put(pid, sample.getTotalTicks());
                }
            } catch (Exception ignored) {
            }
        }
        return map;
    }

    /**
     * 按需为当前选中/锁定的单个目标进程采集深度资源（工作目录、系统健康、实时堆快照、监听端口）。
     */
    public ProcessDeepResource collectDeepResource(
            JavaProcessInfo proc,
            GcCollector gcCollector,
            NetworkCollector networkCollector,
            Integer manualPort) {
        if (proc == null) {
            return null;
        }
        String cwd = resolveWorkingDir(proc.getPid());
        SystemHealthSnapshot sysHealth = systemHealthCollector.collect(proc);

        GcCollector.GcCollectResult gcRes = gcCollector.collectSingle(proc);
        GcSamplePoint heapSnap = gcRes.getSamplePoint();
        String heapNote = gcRes.getSourceNote();

        List<String> listenPorts = new ArrayList<String>();
        NetworkAnalysisResult netRes = networkCollector.collect(proc, manualPort);
        if (netRes != null) {
            List<NetworkListenAggregate> listens = netRes.getListenAggregates();
            for (int i = 0; i < listens.size(); i++) {
                NetworkListenAggregate la = listens.get(i);
                listenPorts.add(la.getProtocol() + " " + la.getLocalAddress()
                        + " (连入:" + la.getInboundTotalCount() + ")");
            }
        }
        String note = OsDetector.isReadOnlyFor(proc.getOwnerUser())
                ? "当前处于 view 只读降级模式，已自动启用只读系统体检与日志降级。"
                : "";
        return new ProcessDeepResource(
                proc.getPid(),
                System.currentTimeMillis(),
                cwd,
                sysHealth,
                heapSnap,
                heapNote,
                listenPorts,
                note);
    }

    private JavaProcessInfo buildProcessInfo(
            int pid,
            int ppid,
            String owner,
            String cmdLine,
            String jpsLine,
            double cpuPct,
            double memPct,
            long rssKb,
            String elapsed,
            String resourceNote) {
        String exePath = resolveExecutablePath(pid, cmdLine);
        String mainClass = extractMainClass(cmdLine, jpsLine);
        String appName = deriveAppName(mainClass, cmdLine);
        String xms = extractGroup(XMS_PATTERN, cmdLine);
        String xmx = extractGroup(XMX_PATTERN, cmdLine);
        String gc = extractGcCollector(cmdLine);
        String gcLog = extractGcLogPath(cmdLine);
        Integer hintedPort = extractHintedPort(cmdLine);
        List<String> flags = extractJvmFlags(cmdLine);
        int threads = countThreads(pid);

        return new JavaProcessInfo(
                pid, ppid, owner, appName, mainClass, exePath, "",
                cmdLine, xms, xmx, gc, gcLog, hintedPort, flags,
                cpuPct, memPct, rssKb, threads, elapsed, resourceNote);
    }

    public static boolean isJavaProcessCommand(String cmdLine) {
        if (cmdLine == null || cmdLine.trim().isEmpty()) {
            return false;
        }
        String firstToken = cmdLine.trim().split("\\s+")[0];
        return firstToken.endsWith("/java") || "java".equals(firstToken);
    }

    private static boolean isExcludedToolProcess(String cmdLine, String jpsLine) {
        String combined = ((cmdLine == null ? "" : cmdLine) + " " + (jpsLine == null ? "" : jpsLine));
        return combined.contains("sun.tools.jps.Jps")
                || combined.contains("com.capy.Main")
                || combined.contains("capy.jar")
                || combined.contains("com.systool.Main")
                || combined.contains("systool.jar");
    }

    private static void parseJpsLines(String stdout, Map<Integer, String> out) {
        if (stdout == null || stdout.isEmpty()) {
            return;
        }
        String[] lines = stdout.replace("\r\n", "\n").split("\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] parts = line.split("\\s+", 2);
            try {
                int pid = Integer.parseInt(parts[0]);
                out.put(pid, parts.length > 1 ? parts[1] : "");
            } catch (NumberFormatException ignored) {
            }
        }
    }

    private String resolveExecutablePath(int pid, String cmdLine) {
        if (OsDetector.isLinux()) {
            try {
                File exe = new File("/proc/" + pid + "/exe");
                if (exe.exists()) {
                    return exe.getCanonicalPath();
                }
            } catch (IOException ignored) {
            } catch (SecurityException ignored) {
            }
        }
        if (cmdLine != null && !cmdLine.trim().isEmpty()) {
            String first = cmdLine.trim().split("\\s+")[0];
            if (first.contains("/java") && new File(first).exists()) {
                return first;
            }
        }
        return "";
    }

    private String resolveWorkingDir(int pid) {
        if (OsDetector.isLinux()) {
            try {
                File cwd = new File("/proc/" + pid + "/cwd");
                if (cwd.exists()) {
                    return cwd.getCanonicalPath();
                }
            } catch (IOException ignored) {
            } catch (SecurityException ignored) {
            }
        } else if (OsDetector.isMacOs()) {
            CommandResult res = CommandExecutor.execute(2500L, "lsof", "-a", "-p", String.valueOf(pid), "-d", "cwd", "-Fn");
            if (res.isSuccess()) {
                String[] lines = res.getStdout().split("\n");
                for (int i = 0; i < lines.length; i++) {
                    if (lines[i].startsWith("n") && lines[i].length() > 1) {
                        return lines[i].substring(1).trim();
                    }
                }
            }
        }
        return "(只读受限或不可访问)";
    }

    private int countThreads(int pid) {
        if (OsDetector.isLinux()) {
            File taskDir = new File("/proc/" + pid + "/task");
            if (taskDir.isDirectory() && taskDir.canRead()) {
                String[] list = taskDir.list();
                if (list != null) {
                    return list.length;
                }
            }
        } else if (OsDetector.isMacOs()) {
            CommandResult res = CommandExecutor.execute(2000L, "ps", "-M", "-p", String.valueOf(pid));
            if (res.isSuccess()) {
                String[] lines = res.getStdout().trim().split("\n");
                if (lines.length > 1) {
                    return lines.length - 1;
                }
            }
        }
        return -1;
    }

    private static String extractMainClass(String cmdLine, String jpsLine) {
        if (jpsLine != null && !jpsLine.trim().isEmpty()) {
            String first = jpsLine.trim().split("\\s+")[0];
            if (!first.startsWith("-")) {
                return first;
            }
        }
        if (cmdLine == null || cmdLine.trim().isEmpty()) {
            return "JavaProcess";
        }
        String[] tokens = cmdLine.trim().split("\\s+");
        boolean expectArg = false;
        for (int i = 1; i < tokens.length; i++) {
            String tok = tokens[i];
            if (expectArg) {
                expectArg = false;
                if (tok.endsWith(".jar") || tok.endsWith(".war")) {
                    return tok;
                }
                continue;
            }
            if ("-jar".equals(tok) || "-cp".equals(tok) || "-classpath".equals(tok)
                    || "-m".equals(tok) || "--module".equals(tok)) {
                expectArg = true;
                continue;
            }
            if (tok.startsWith("-")) {
                continue;
            }
            return tok;
        }
        return "JavaProcess";
    }

    private static String deriveAppName(String mainClass, String cmdLine) {
        if (cmdLine != null) {
            Matcher m = Pattern.compile("-D(?:app\\.name|spring\\.application\\.name|project\\.name)=(\\S+)").matcher(cmdLine);
            if (m.find()) {
                return m.group(1);
            }
        }
        if (mainClass == null || mainClass.isEmpty()) {
            return "java-app";
        }
        if (mainClass.endsWith(".jar") || mainClass.endsWith(".war")) {
            int slash = mainClass.lastIndexOf('/');
            return slash >= 0 ? mainClass.substring(slash + 1) : mainClass;
        }
        int dot = mainClass.lastIndexOf('.');
        return dot >= 0 && dot + 1 < mainClass.length() ? mainClass.substring(dot + 1) : mainClass;
    }

    private static String extractGcCollector(String cmd) {
        if (cmd == null) {
            return "";
        }
        if (cmd.contains("UseG1GC")) {
            return "G1GC";
        }
        if (cmd.contains("UseZGC")) {
            return "ZGC";
        }
        if (cmd.contains("UseShenandoahGC")) {
            return "ShenandoahGC";
        }
        if (cmd.contains("UseConcMarkSweepGC")) {
            return "CMS";
        }
        if (cmd.contains("UseParallelGC") || cmd.contains("UseParallelOldGC")) {
            return "ParallelGC";
        }
        if (cmd.contains("UseSerialGC")) {
            return "SerialGC";
        }
        return "默认GC";
    }

    private static String extractGcLogPath(String cmd) {
        if (cmd == null || cmd.isEmpty()) {
            return "";
        }
        Matcher m8 = XLOGGC_PATTERN.matcher(cmd);
        if (m8.find()) {
            return cleanQuotes(m8.group(1));
        }
        Matcher m9 = XLOG_UNIFIED_PATTERN.matcher(cmd);
        if (m9.find()) {
            return cleanQuotes(m9.group(1));
        }
        return "";
    }

    private static Integer extractHintedPort(String cmd) {
        if (cmd == null || cmd.isEmpty()) {
            return null;
        }
        Matcher m1 = PORT_PROP_PATTERN.matcher(cmd);
        if (m1.find()) {
            return parseIntObj(m1.group(1));
        }
        Matcher m2 = PORT_CLI_PATTERN.matcher(cmd);
        if (m2.find()) {
            return parseIntObj(m2.group(1));
        }
        return null;
    }

    private static List<String> extractJvmFlags(String cmd) {
        List<String> flags = new ArrayList<String>();
        if (cmd == null || cmd.trim().isEmpty()) {
            return flags;
        }
        String[] tokens = cmd.trim().split("\\s+");
        for (int i = 1; i < tokens.length; i++) {
            String tok = tokens[i];
            if (tok.startsWith("-X") || tok.startsWith("-D") || tok.startsWith("--add-")) {
                flags.add(tok);
            }
        }
        return flags;
    }

    private static String extractGroup(Pattern p, String text) {
        if (text == null) {
            return "";
        }
        Matcher m = p.matcher(text);
        return m.find() ? m.group(1) : "";
    }

    private static String cleanQuotes(String s) {
        if (s == null) {
            return "";
        }
        String t = s.trim();
        if (t.length() >= 2 && ((t.startsWith("\"") && t.endsWith("\""))
                || (t.startsWith("'") && t.endsWith("'")))) {
            return t.substring(1, t.length() - 1);
        }
        return t;
    }

    private static Integer parseIntObj(String s) {
        try {
            return Integer.valueOf(Integer.parseInt(s));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int detectSelfPid() {
        try {
            String name = ManagementFactory.getRuntimeMXBean().getName();
            int at = name.indexOf('@');
            if (at > 0) {
                return Integer.parseInt(name.substring(0, at));
            }
        } catch (Exception ignored) {
        }
        return -1;
    }

    private static String readLinuxProcCmdline(int pid) {
        if (!OsDetector.isLinux()) {
            return "";
        }
        try {
            byte[] bytes = Files.readAllBytes(Paths.get("/proc/" + pid + "/cmdline"));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < bytes.length; i++) {
                sb.append(bytes[i] == 0 ? ' ' : (char) (bytes[i] & 0xFF));
            }
            return sb.toString().trim();
        } catch (Exception e) {
            return "";
        }
    }

    private static long readLinuxProcRssKb(int pid) {
        if (!OsDetector.isLinux()) {
            return -1L;
        }
        try {
            byte[] bytes = Files.readAllBytes(Paths.get("/proc/" + pid + "/status"));
            Map<String, Long> nums = ProcStatParser.parseProcStatusNumbers(
                    new String(bytes, StandardCharsets.UTF_8));
            return nums.containsKey("VmRSS") ? nums.get("VmRSS") : -1L;
        } catch (Exception e) {
            return -1L;
        }
    }

    private static String readLinuxProcOwnerFallback(int pid) {
        if (!OsDetector.isLinux()) {
            return "";
        }
        try {
            return Files.getOwner(Paths.get("/proc/" + pid)).getName();
        } catch (Exception e) {
            return "";
        }
    }
}
