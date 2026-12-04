package com.systool.parser;

import com.systool.model.DeadlockInfo;
import com.systool.model.LockReference;
import com.systool.model.ThreadDumpSnapshot;
import com.systool.model.ThreadInfo;
import com.systool.model.ThreadPoolSummary;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * JStack 线程转储解析器（兼容 JDK 8/11/17/21、死锁块、自有同步器与多段转储文件拆分）。
 */
public final class JStackParser {

    private static final Pattern HEADER_PATTERN = Pattern.compile(
            "^\"(.*)\"(?:\\s+(#\\d+))?(?:\\s+(daemon))?(?:\\s+prio=(\\d+))?(?:\\s+os_prio=(-?\\d+))?(?:\\s+(.*))?$");
    private static final Pattern TID_PATTERN = Pattern.compile("\\btid=(0x[0-9a-fA-F]+)");
    private static final Pattern NID_PATTERN = Pattern.compile("\\bnid=(0x[0-9a-fA-F]+)");
    private static final Pattern CPU_PATTERN = Pattern.compile("cpu=([0-9.]+)ms");
    private static final Pattern ELAPSED_PATTERN = Pattern.compile("elapsed=([0-9.]+)s");
    private static final Pattern STATE_PATTERN = Pattern.compile(
            "^java\\.lang\\.Thread\\.State:\\s+(\\S+)(?:\\s*\\((.*)\\))?$");
    private static final Pattern LOCKED_PATTERN = Pattern.compile(
            "^-\\s+locked\\s+<(0x[0-9a-fA-F]+)>\\s+\\(a\\s+([^)]+)\\)");
    private static final Pattern WAITING_TO_LOCK_PATTERN = Pattern.compile(
            "^-\\s+waiting to lock\\s+<(0x[0-9a-fA-F]+)>\\s+\\(a\\s+([^)]+)\\)");
    private static final Pattern WAITING_ON_PATTERN = Pattern.compile(
            "^-\\s+waiting on\\s+<(0x[0-9a-fA-F]+)>\\s+\\(a\\s+([^)]+)\\)");
    private static final Pattern PARKING_PATTERN = Pattern.compile(
            "^-\\s+parking to wait for\\s+<(0x[0-9a-fA-F]+)>\\s+\\(a\\s+([^)]+)\\)");
    private static final Pattern OWNABLE_SYNC_PATTERN = Pattern.compile(
            "^-\\s+<(0x[0-9a-fA-F]+)>\\s+\\(a\\s+([^)]+)\\)");
    private static final Pattern HEX_ADDR_PATTERN = Pattern.compile("<(0x[0-9a-fA-F]+)>");
    private static final Pattern QUOTED_THREAD_PATTERN = Pattern.compile("^\"([^\"]+)\":");

    private JStackParser() {
    }

    /**
     * 解析单份 jstack 输出。
     */
    public static ThreadDumpSnapshot parse(
            String snapshotId,
            long sampleTimeMs,
            int targetPid,
            String sourceDescription,
            boolean offlineLoaded,
            String rawText) {
        String text = rawText == null ? "" : rawText;
        String[] lines = text.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);

        StringBuilder jvmHeader = new StringBuilder();
        List<ThreadInfo> threads = new ArrayList<ThreadInfo>();
        List<DeadlockInfo> deadlocks = new ArrayList<DeadlockInfo>();

        ThreadBuilder current = null;
        boolean inOwnableSync = false;
        boolean inDeadlock = false;
        StringBuilder deadlockBlock = new StringBuilder();
        List<String> deadlockThreads = new ArrayList<String>();
        List<String> deadlockLocks = new ArrayList<String>();
        int deadlockSeq = 0;

        for (int i = 0; i < lines.length; i++) {
            String rawLine = lines[i];
            String trimmed = rawLine.trim();

            if (trimmed.startsWith("Found one Java-level deadlock:")) {
                if (current != null) {
                    threads.add(current.build());
                    current = null;
                }
                inOwnableSync = false;
                inDeadlock = true;
                deadlockBlock.setLength(0);
                deadlockThreads = new ArrayList<String>();
                deadlockLocks = new ArrayList<String>();
                deadlockBlock.append(rawLine).append('\n');
                continue;
            }

            if (inDeadlock) {
                deadlockBlock.append(rawLine).append('\n');
                Matcher tm = QUOTED_THREAD_PATTERN.matcher(trimmed);
                if (tm.find()) {
                    String tName = tm.group(1);
                    if (!deadlockThreads.contains(tName)) {
                        deadlockThreads.add(tName);
                    }
                }
                Matcher lm = HEX_ADDR_PATTERN.matcher(trimmed);
                while (lm.find()) {
                    String addr = lm.group(1);
                    if (!deadlockLocks.contains(addr)) {
                        deadlockLocks.add(addr);
                    }
                }
                if (trimmed.startsWith("Found ") && trimmed.contains("deadlock")) {
                    deadlockSeq++;
                    deadlocks.add(new DeadlockInfo(
                            deadlockSeq, deadlockThreads, deadlockLocks, deadlockBlock.toString().trim()));
                    inDeadlock = false;
                }
                continue;
            }

            if (rawLine.startsWith("\"")) {
                if (current != null) {
                    threads.add(current.build());
                }
                current = parseThreadHeader(rawLine);
                inOwnableSync = false;
                continue;
            }

            if (current == null) {
                if (!trimmed.isEmpty() && jvmHeader.length() < 512) {
                    if (jvmHeader.length() > 0) {
                        jvmHeader.append(" | ");
                    }
                    jvmHeader.append(trimmed);
                }
                continue;
            }

            if (trimmed.isEmpty()) {
                continue;
            }

            if (trimmed.startsWith("Locked ownable synchronizers:")) {
                inOwnableSync = true;
                continue;
            }

            if (inOwnableSync) {
                if (trimmed.equals("- None")) {
                    inOwnableSync = false;
                    continue;
                }
                Matcher om = OWNABLE_SYNC_PATTERN.matcher(trimmed);
                if (om.find()) {
                    current.locks.add(new LockReference(
                            LockReference.Action.OWNABLE_SYNCHRONIZER,
                            om.group(1),
                            om.group(2),
                            -1));
                    continue;
                }
            }

            Matcher sm = STATE_PATTERN.matcher(trimmed);
            if (sm.find()) {
                current.state = ThreadInfo.ThreadState.fromText(sm.group(1));
                current.stateDetail = sm.group(2) == null ? "" : sm.group(2);
                continue;
            }

            if (trimmed.startsWith("at ")) {
                current.frames.add(trimmed.substring(3).trim());
                continue;
            }

            int frameIdx = Math.max(0, current.frames.size() - 1);
            Matcher mLocked = LOCKED_PATTERN.matcher(trimmed);
            if (mLocked.find()) {
                current.locks.add(new LockReference(
                        LockReference.Action.LOCKED, mLocked.group(1), mLocked.group(2), frameIdx));
                continue;
            }
            Matcher mWaitLock = WAITING_TO_LOCK_PATTERN.matcher(trimmed);
            if (mWaitLock.find()) {
                current.locks.add(new LockReference(
                        LockReference.Action.WAITING_TO_LOCK, mWaitLock.group(1), mWaitLock.group(2), frameIdx));
                continue;
            }
            Matcher mWaitOn = WAITING_ON_PATTERN.matcher(trimmed);
            if (mWaitOn.find()) {
                current.locks.add(new LockReference(
                        LockReference.Action.WAITING_ON, mWaitOn.group(1), mWaitOn.group(2), frameIdx));
                continue;
            }
            Matcher mPark = PARKING_PATTERN.matcher(trimmed);
            if (mPark.find()) {
                current.locks.add(new LockReference(
                        LockReference.Action.PARKING_TO_WAIT, mPark.group(1), mPark.group(2), frameIdx));
            }
        }

        if (current != null) {
            threads.add(current.build());
        }
        if (inDeadlock && deadlockBlock.length() > 0) {
            deadlockSeq++;
            deadlocks.add(new DeadlockInfo(
                    deadlockSeq, deadlockThreads, deadlockLocks, deadlockBlock.toString().trim()));
        }

        int runnable = 0;
        int blocked = 0;
        int waiting = 0;
        int timedWaiting = 0;
        int other = 0;
        for (int i = 0; i < threads.size(); i++) {
            ThreadInfo.ThreadState st = threads.get(i).getState();
            if (st == ThreadInfo.ThreadState.RUNNABLE) {
                runnable++;
            } else if (st == ThreadInfo.ThreadState.BLOCKED) {
                blocked++;
            } else if (st == ThreadInfo.ThreadState.WAITING) {
                waiting++;
            } else if (st == ThreadInfo.ThreadState.TIMED_WAITING) {
                timedWaiting++;
            } else {
                other++;
            }
        }

        List<ThreadPoolSummary> pools = ThreadPoolAnalyzer.analyze(threads);
        return new ThreadDumpSnapshot(
                snapshotId,
                sampleTimeMs,
                targetPid,
                jvmHeader.toString(),
                sourceDescription,
                offlineLoaded,
                threads,
                pools,
                deadlocks,
                runnable,
                blocked,
                waiting,
                timedWaiting,
                other,
                text);
    }

    /**
     * 将一个包含多段 "Full thread dump" 的离线日志文件拆分为多份快照，方便 view 只读用户做多次对比。
     */
    public static List<ThreadDumpSnapshot> parseMultiSnapshots(
            int targetPid,
            String sourcePrefix,
            long baseTimestampMs,
            String rawContent) {
        List<ThreadDumpSnapshot> snapshots = new ArrayList<ThreadDumpSnapshot>();
        if (rawContent == null || rawContent.trim().isEmpty()) {
            return snapshots;
        }
        String normalized = rawContent.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = normalized.split("\n", -1);

        List<StringBuilder> blocks = new ArrayList<StringBuilder>();
        StringBuilder currentBlock = new StringBuilder();
        boolean seenHeaderInBlock = false;
        String prevLine = "";

        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (line.contains("Full thread dump")) {
                if (seenHeaderInBlock && currentBlock.length() > 0) {
                    // 把上一行的日期时间戳带到新块开头（如果存在）
                    blocks.add(currentBlock);
                    currentBlock = new StringBuilder();
                    if (prevLine.matches("^\\d{4}-\\d{2}-\\d{2}.*")) {
                        currentBlock.append(prevLine).append('\n');
                    }
                }
                seenHeaderInBlock = true;
            }
            currentBlock.append(line).append('\n');
            prevLine = line;
        }
        if (currentBlock.length() > 0) {
            blocks.add(currentBlock);
        }

        for (int i = 0; i < blocks.size(); i++) {
            String blockText = blocks.get(i).toString();
            ThreadDumpSnapshot snap = parse(
                    "offline-" + (i + 1),
                    baseTimestampMs + i * 1000L,
                    targetPid,
                    sourcePrefix + " [段#" + (i + 1) + "]",
                    true,
                    blockText);
            if (!snap.getThreads().isEmpty()) {
                snapshots.add(snap);
            }
        }
        return snapshots;
    }

    private static ThreadBuilder parseThreadHeader(String line) {
        ThreadBuilder builder = new ThreadBuilder();
        Matcher m = HEADER_PATTERN.matcher(line);
        if (m.matches()) {
            builder.name = m.group(1);
            builder.threadNum = safeGroup(m.group(2));
            builder.daemon = m.group(3) != null;
            builder.prio = parseIntOrDefault(m.group(4), 0);
            builder.osPrio = parseIntOrDefault(m.group(5), 0);
            String tail = safeGroup(m.group(6)).toLowerCase();
            if (tail.contains("runnable")) {
                builder.state = ThreadInfo.ThreadState.RUNNABLE;
            } else if (tail.contains("waiting for monitor entry") || tail.contains("blocked")) {
                builder.state = ThreadInfo.ThreadState.BLOCKED;
            } else if (tail.contains("waiting on condition") || tail.contains("in object.wait")) {
                builder.state = ThreadInfo.ThreadState.WAITING;
            }
        } else {
            int firstQuote = line.indexOf('"');
            int secondQuote = line.indexOf('"', firstQuote + 1);
            builder.name = (firstQuote >= 0 && secondQuote > firstQuote)
                    ? line.substring(firstQuote + 1, secondQuote)
                    : line;
        }

        Matcher tidM = TID_PATTERN.matcher(line);
        if (tidM.find()) {
            builder.tidHex = tidM.group(1).toLowerCase();
        }
        Matcher nidM = NID_PATTERN.matcher(line);
        if (nidM.find()) {
            builder.nidHex = nidM.group(1).toLowerCase();
            try {
                String hex = builder.nidHex.startsWith("0x")
                        ? builder.nidHex.substring(2)
                        : builder.nidHex;
                builder.nidDec = Long.parseLong(hex, 16);
            } catch (NumberFormatException ignored) {
                builder.nidDec = -1L;
            }
        }

        Matcher cpuM = CPU_PATTERN.matcher(line);
        if (cpuM.find()) {
            builder.cpuMs = parseDoubleOrDefault(cpuM.group(1), -1.0);
        }
        Matcher elM = ELAPSED_PATTERN.matcher(line);
        if (elM.find()) {
            builder.elapsedSec = parseDoubleOrDefault(elM.group(1), -1.0);
        }
        return builder;
    }

    private static String safeGroup(String val) {
        return val == null ? "" : val.trim();
    }

    private static int parseIntOrDefault(String val, int fallback) {
        if (val == null || val.trim().isEmpty()) {
            return fallback;
        }
        try {
            return Integer.parseInt(val.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static double parseDoubleOrDefault(String val, double fallback) {
        if (val == null || val.trim().isEmpty()) {
            return fallback;
        }
        try {
            return Double.parseDouble(val.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static final class ThreadBuilder {
        private String name = "";
        private String threadNum = "";
        private boolean daemon = false;
        private int prio = 0;
        private int osPrio = 0;
        private double cpuMs = -1.0;
        private double elapsedSec = -1.0;
        private String tidHex = "";
        private String nidHex = "";
        private long nidDec = -1L;
        private ThreadInfo.ThreadState state = ThreadInfo.ThreadState.UNKNOWN;
        private String stateDetail = "";
        private final List<String> frames = new ArrayList<String>();
        private final List<LockReference> locks = new ArrayList<LockReference>();

        private ThreadInfo build() {
            return new ThreadInfo(
                    name, threadNum, daemon, prio, osPrio, cpuMs, elapsedSec,
                    tidHex, nidHex, nidDec, state, stateDetail, frames, locks);
        }
    }
}
