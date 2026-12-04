package com.systool.parser;

import com.systool.model.HotMethodItem;
import com.systool.model.StackDiffResult;
import com.systool.model.ThreadDiffItem;
import com.systool.model.ThreadDumpSnapshot;
import com.systool.model.ThreadInfo;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 多次堆栈对比与跨帧热点方法分析引擎。
 */
public final class StackDiffAnalyzer {

    private static final Set<String> IDLE_TOP_KEYWORDS = new HashSet<String>(Arrays.asList(
            "sun.misc.Unsafe.park",
            "jdk.internal.misc.Unsafe.park",
            "java.lang.Object.wait",
            "java.lang.Thread.sleep",
            "sun.nio.ch.EPollArrayWrapper.epollWait",
            "sun.nio.ch.EPoll.wait",
            "sun.nio.ch.KQueueArrayWrapper.kevent0",
            "sun.nio.ch.KQueue.poll",
            "sun.nio.ch.ServerSocketChannelImpl.accept0",
            "java.net.PlainSocketImpl.socketAccept",
            "java.net.SocketInputStream.socketRead0",
            "sun.nio.ch.SocketDispatcher.read0",
            "java.lang.ref.Reference.waitForReferencePendingList",
            "java.io.FileInputStream.readBytes"
    ));

    private StackDiffAnalyzer() {
    }

    public static StackDiffResult analyze(List<ThreadDumpSnapshot> snapshots) {
        if (snapshots == null || snapshots.isEmpty()) {
            return new StackDiffResult(
                    Collections.<ThreadDumpSnapshot>emptyList(),
                    Collections.<ThreadDiffItem>emptyList(),
                    Collections.<HotMethodItem>emptyList(),
                    0, 0, 0, 0, 0,
                    Collections.<String>emptyList());
        }

        int n = snapshots.size();
        Map<String, ThreadInfo[]> timelineMap = new LinkedHashMap<String, ThreadInfo[]>();
        Map<String, String> nameMap = new LinkedHashMap<String, String>();

        for (int sIdx = 0; sIdx < n; sIdx++) {
            List<ThreadInfo> threads = snapshots.get(sIdx).getThreads();
            for (int tIdx = 0; tIdx < threads.size(); tIdx++) {
                ThreadInfo ti = threads.get(tIdx);
                String key = ti.getIdentityKey();
                ThreadInfo[] arr = timelineMap.get(key);
                if (arr == null) {
                    arr = new ThreadInfo[n];
                    timelineMap.put(key, arr);
                }
                arr[sIdx] = ti;
                if (!ti.getName().isEmpty()) {
                    nameMap.put(key, ti.getName());
                }
            }
        }

        List<ThreadDiffItem> items = new ArrayList<ThreadDiffItem>();
        int stuckRunnable = 0;
        int stuckBlocked = 0;
        int stateChanged = 0;
        int newThreads = 0;
        int exitedThreads = 0;

        for (Map.Entry<String, ThreadInfo[]> entry : timelineMap.entrySet()) {
            String key = entry.getKey();
            ThreadInfo[] arr = entry.getValue();
            List<ThreadInfo> frameList = Arrays.asList(arr);
            String stateSeq = buildStateSequence(arr);
            String name = nameMap.get(key);

            boolean presentFirst = arr[0] != null;
            boolean presentLast = arr[n - 1] != null;
            ThreadDiffItem.ChangeCategory category;
            String summary;

            if (!presentFirst && presentLast) {
                category = ThreadDiffItem.ChangeCategory.NEW_THREAD;
                newThreads++;
                summary = "在后续采样中新增出现 (" + stateSeq + ")";
            } else if (presentFirst && !presentLast) {
                category = ThreadDiffItem.ChangeCategory.EXITED_THREAD;
                exitedThreads++;
                summary = "在后续采样中已退出 (" + stateSeq + ")";
            } else if (isAllBlocked(arr)) {
                category = ThreadDiffItem.ChangeCategory.STUCK_BLOCKED;
                stuckBlocked++;
                summary = "连续 " + n + " 帧均处于 BLOCKED 状态，疑似长期锁等待";
            } else if (isStuckSameRunnableStack(arr)) {
                category = ThreadDiffItem.ChangeCategory.STUCK_RUNNABLE;
                stuckRunnable++;
                ThreadInfo last = arr[n - 1];
                summary = "连续 " + n + " 帧处于 RUNNABLE 且栈顶相同: " + last.getTopFrame();
            } else if (hasStateChanged(arr)) {
                category = ThreadDiffItem.ChangeCategory.STATE_CHANGED;
                stateChanged++;
                summary = "线程状态发生迁移: " + stateSeq;
            } else {
                category = ThreadDiffItem.ChangeCategory.STABLE;
                summary = "线程状态保持稳定 (" + stateSeq + ")";
            }

            items.add(new ThreadDiffItem(key, name, category, stateSeq, frameList, summary));
        }

        Collections.sort(items, new Comparator<ThreadDiffItem>() {
            @Override
            public int compare(ThreadDiffItem a, ThreadDiffItem b) {
                int p = Integer.compare(priority(a.getCategory()), priority(b.getCategory()));
                if (p != 0) {
                    return p;
                }
                return a.getThreadName().compareTo(b.getThreadName());
            }
        });

        List<HotMethodItem> hotMethods = aggregateHotMethods(snapshots);
        List<String> suggestions = new ArrayList<String>();
        if (stuckBlocked > 0) {
            suggestions.add("发现 " + stuckBlocked + " 个持续 BLOCKED 线程，建议结合「锁分析」排查持有者。");
        }
        if (stuckRunnable > 0) {
            suggestions.add("发现 " + stuckRunnable + " 个连续 RUNNABLE 且堆栈未变的线程，排查是否存在死循环或慢下游调用。");
        }
        if (stuckBlocked == 0 && stuckRunnable == 0) {
            suggestions.add("在 " + n + " 次对比采样中未发现持续阻塞或同栈疑似卡死线程。");
        }

        return new StackDiffResult(
                snapshots, items, hotMethods,
                stuckRunnable, stuckBlocked, stateChanged, newThreads, exitedThreads, suggestions);
    }

    /**
     * 汇总多份快照中活跃（非空闲阻塞）线程的栈顶方法热点排行。
     */
    public static List<HotMethodItem> aggregateHotMethods(List<ThreadDumpSnapshot> snapshots) {
        if (snapshots == null || snapshots.isEmpty()) {
            return Collections.emptyList();
        }
        Map<String, MethodHitAccumulator> map = new LinkedHashMap<String, MethodHitAccumulator>();
        int totalActiveHits = 0;

        for (int i = 0; i < snapshots.size(); i++) {
            List<ThreadInfo> threads = snapshots.get(i).getThreads();
            for (int j = 0; j < threads.size(); j++) {
                ThreadInfo ti = threads.get(j);
                if (!isActiveRunnable(ti)) {
                    continue;
                }
                String top = ti.getTopFrame();
                totalActiveHits++;
                MethodHitAccumulator acc = map.get(top);
                if (acc == null) {
                    acc = new MethodHitAccumulator(top);
                    map.put(top, acc);
                }
                acc.hits++;
                acc.threadIds.add(ti.getIdentityKey());
            }
        }

        List<HotMethodItem> list = new ArrayList<HotMethodItem>(map.size());
        for (MethodHitAccumulator acc : map.values()) {
            double pct = totalActiveHits == 0 ? 0.0 : (acc.hits * 100.0) / totalActiveHits;
            list.add(new HotMethodItem(acc.method, acc.hits, pct, acc.threadIds.size()));
        }
        Collections.sort(list, new Comparator<HotMethodItem>() {
            @Override
            public int compare(HotMethodItem a, HotMethodItem b) {
                return Integer.compare(b.getHitCount(), a.getHitCount());
            }
        });
        return list;
    }

    public static boolean isIdleNativeTopFrame(String frame) {
        if (frame == null || frame.isEmpty()) {
            return true;
        }
        for (String kw : IDLE_TOP_KEYWORDS) {
            if (frame.startsWith(kw) || frame.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isActiveRunnable(ThreadInfo ti) {
        if (ti == null || ti.getState() != ThreadInfo.ThreadState.RUNNABLE) {
            return false;
        }
        if (ti.getStackFrames().isEmpty()) {
            return false;
        }
        return !isIdleNativeTopFrame(ti.getStackFrames().get(0));
    }

    private static int priority(ThreadDiffItem.ChangeCategory cat) {
        switch (cat) {
            case STUCK_BLOCKED:
                return 0;
            case STUCK_RUNNABLE:
                return 1;
            case STATE_CHANGED:
                return 2;
            case NEW_THREAD:
                return 3;
            case EXITED_THREAD:
                return 4;
            default:
                return 5;
        }
    }

    private static String buildStateSequence(ThreadInfo[] arr) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length; i++) {
            if (i > 0) {
                sb.append(" -> ");
            }
            sb.append(arr[i] == null ? "无" : shortState(arr[i].getState()));
        }
        return sb.toString();
    }

    private static String shortState(ThreadInfo.ThreadState st) {
        switch (st) {
            case RUNNABLE:
                return "R";
            case BLOCKED:
                return "B";
            case WAITING:
                return "W";
            case TIMED_WAITING:
                return "TW";
            case NEW:
                return "N";
            case TERMINATED:
                return "T";
            default:
                return "?";
        }
    }

    private static boolean isAllBlocked(ThreadInfo[] arr) {
        if (arr.length < 2) {
            return false;
        }
        for (int i = 0; i < arr.length; i++) {
            if (arr[i] == null || arr[i].getState() != ThreadInfo.ThreadState.BLOCKED) {
                return false;
            }
        }
        return true;
    }

    private static boolean isStuckSameRunnableStack(ThreadInfo[] arr) {
        if (arr.length < 2) {
            return false;
        }
        ThreadInfo first = arr[0];
        if (!isActiveRunnable(first)) {
            return false;
        }
        List<String> baseFrames = topFrames(first, 5);
        for (int i = 1; i < arr.length; i++) {
            ThreadInfo cur = arr[i];
            if (!isActiveRunnable(cur)) {
                return false;
            }
            if (!baseFrames.equals(topFrames(cur, 5))) {
                return false;
            }
        }
        return true;
    }

    private static List<String> topFrames(ThreadInfo ti, int limit) {
        List<String> frames = ti.getStackFrames();
        int end = Math.min(limit, frames.size());
        return frames.subList(0, end);
    }

    private static boolean hasStateChanged(ThreadInfo[] arr) {
        ThreadInfo.ThreadState base = null;
        for (int i = 0; i < arr.length; i++) {
            if (arr[i] == null) {
                continue;
            }
            if (base == null) {
                base = arr[i].getState();
            } else if (base != arr[i].getState()) {
                return true;
            }
        }
        return false;
    }

    private static final class MethodHitAccumulator {
        private final String method;
        private int hits;
        private final Set<String> threadIds = new HashSet<String>();

        private MethodHitAccumulator(String method) {
            this.method = method;
        }
    }
}
