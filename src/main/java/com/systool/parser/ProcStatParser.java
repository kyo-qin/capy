package com.systool.parser;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Linux /proc 与跨平台 ps/top 输出解析器。
 */
public final class ProcStatParser {

    private ProcStatParser() {
    }

    /**
     * 解析后的 Linux /proc/<pid>/task/<tid>/stat 核心数据。
     */
    public static final class TaskStatSample {
        private final long tid;
        private final String comm;
        private final char state;
        private final long utimeTicks;
        private final long stimeTicks;

        public TaskStatSample(long tid, String comm, char state, long utimeTicks, long stimeTicks) {
            this.tid = tid;
            this.comm = comm == null ? "" : comm;
            this.state = state;
            this.utimeTicks = utimeTicks;
            this.stimeTicks = stimeTicks;
        }

        public long getTid() {
            return tid;
        }

        public String getComm() {
            return comm;
        }

        public char getState() {
            return state;
        }

        public long getUtimeTicks() {
            return utimeTicks;
        }

        public long getStimeTicks() {
            return stimeTicks;
        }

        public long getTotalTicks() {
            return utimeTicks + stimeTicks;
        }
    }

    /**
     * 解析后的单行 ps -eo 进程资源行。
     */
    public static final class PsProcessRow {
        private final int pid;
        private final int ppid;
        private final String user;
        private final double cpuPercent;
        private final double memPercent;
        private final long rssKb;
        private final String elapsedTime;
        private final String commandLine;

        public PsProcessRow(
                int pid,
                int ppid,
                String user,
                double cpuPercent,
                double memPercent,
                long rssKb,
                String elapsedTime,
                String commandLine) {
            this.pid = pid;
            this.ppid = ppid;
            this.user = user == null ? "" : user;
            this.cpuPercent = cpuPercent;
            this.memPercent = memPercent;
            this.rssKb = rssKb;
            this.elapsedTime = elapsedTime == null ? "-" : elapsedTime;
            this.commandLine = commandLine == null ? "" : commandLine;
        }

        public int getPid() {
            return pid;
        }

        public int getPpid() {
            return ppid;
        }

        public String getUser() {
            return user;
        }

        public double getCpuPercent() {
            return cpuPercent;
        }

        public double getMemPercent() {
            return memPercent;
        }

        public long getRssKb() {
            return rssKb;
        }

        public String getElapsedTime() {
            return elapsedTime;
        }

        public String getCommandLine() {
            return commandLine;
        }
    }

    /**
     * 解析 /proc/<pid>/task/<tid>/stat（严格从最后一个 ')' 切片，避免线程名含空格或括号导致字段错位）。
     */
    public static TaskStatSample parseProcTaskStat(String content) {
        if (content == null || content.trim().isEmpty()) {
            return null;
        }
        int openParen = content.indexOf('(');
        int closeParen = content.lastIndexOf(')');
        if (openParen < 0 || closeParen <= openParen) {
            return null;
        }
        long tid;
        try {
            tid = Long.parseLong(content.substring(0, openParen).trim());
        } catch (NumberFormatException e) {
            return null;
        }
        String comm = content.substring(openParen + 1, closeParen);
        String tail = content.substring(closeParen + 1).trim();
        String[] fields = tail.split("\\s+");
        // ')' 后的第 0 个字段是原 stat 第 3 字段 state，utime 在第 14 字段（即索引 11），stime 在索引 12
        if (fields.length <= 12) {
            return null;
        }
        char state = fields[0].isEmpty() ? '?' : fields[0].charAt(0);
        try {
            long utime = Long.parseLong(fields[11]);
            long stime = Long.parseLong(fields[12]);
            return new TaskStatSample(tid, comm, state, utime, stime);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 解析 ps -eo pid,ppid,user,%cpu,%mem,rss,etime,args 输出。
     */
    public static List<PsProcessRow> parsePsOutput(String output) {
        List<PsProcessRow> rows = new ArrayList<PsProcessRow>();
        if (output == null || output.trim().isEmpty()) {
            return rows;
        }
        String[] lines = output.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        for (int i = 0; i < lines.length; i++) {
            String trimmed = lines[i].trim();
            if (trimmed.isEmpty() || trimmed.startsWith("PID ") || trimmed.startsWith("pid ")) {
                continue;
            }
            // 前 7 个空白分隔字段分别是 pid ppid user %cpu %mem rss etime，第 8 个是完整 args
            String[] parts = trimmed.split("\\s+", 8);
            if (parts.length < 8) {
                continue;
            }
            try {
                int pid = Integer.parseInt(parts[0]);
                int ppid = Integer.parseInt(parts[1]);
                String user = parts[2];
                double cpu = parseDouble(parts[3], 0.0);
                double mem = parseDouble(parts[4], 0.0);
                long rss = Long.parseLong(parts[5]);
                String etime = parts[6];
                String cmd = parts[7];
                rows.add(new PsProcessRow(pid, ppid, user, cpu, mem, rss, etime, cmd));
            } catch (NumberFormatException ignored) {
            }
        }
        return rows;
    }

    /**
     * 解析 /proc/<pid>/status 中的关键 KB 数值字段（如 VmRSS、VmSwap、VmPeak、Threads）。
     */
    public static Map<String, Long> parseProcStatusNumbers(String content) {
        Map<String, Long> map = new LinkedHashMap<String, Long>();
        if (content == null || content.isEmpty()) {
            return map;
        }
        String[] lines = content.replace("\r\n", "\n").split("\n");
        for (int i = 0; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String key = lines[i].substring(0, colon).trim();
            String val = lines[i].substring(colon + 1).trim();
            String[] tokens = val.split("\\s+");
            if (tokens.length >= 1) {
                try {
                    map.put(key, Long.parseLong(tokens[0]));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return map;
    }

    /**
     * 从 /proc/<pid>/limits 提取 "Max open files" 的软上限与硬上限（-1 表示 unlimited）。
     */
    public static long[] parseMaxOpenFilesLimit(String content) {
        if (content == null || content.isEmpty()) {
            return new long[]{-2L, -2L};
        }
        String[] lines = content.replace("\r\n", "\n").split("\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.startsWith("Max open files")) {
                String rest = line.substring("Max open files".length()).trim();
                String[] parts = rest.split("\\s+");
                if (parts.length >= 2) {
                    long soft = "unlimited".equalsIgnoreCase(parts[0]) ? -1L : parseLong(parts[0], -2L);
                    long hard = "unlimited".equalsIgnoreCase(parts[1]) ? -1L : parseLong(parts[1], -2L);
                    return new long[]{soft, hard};
                }
            }
        }
        return new long[]{-2L, -2L};
    }

    /**
     * 基于两次 /proc stat ticks 差值、纳秒墙钟间隔与内核 CLK_TCK 计算与 top 一致的瞬时 CPU%。
     */
    public static double computeInstantCpuPercent(long deltaTicks, long elapsedNanos, long clkTck) {
        if (deltaTicks <= 0 || elapsedNanos <= 0 || clkTck <= 0) {
            return 0.0;
        }
        double cpuSeconds = (double) deltaTicks / (double) clkTck;
        double wallSeconds = (double) elapsedNanos / 1_000_000_000.0;
        return (cpuSeconds / wallSeconds) * 100.0;
    }

    private static double parseDouble(String s, double fallback) {
        try {
            return Double.parseDouble(s.replace(',', '.'));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static long parseLong(String s, long fallback) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
