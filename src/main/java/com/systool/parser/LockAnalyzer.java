package com.systool.parser;

import com.systool.model.DeadlockInfo;
import com.systool.model.LockAnalysisResult;
import com.systool.model.LockContentionItem;
import com.systool.model.LockReference;
import com.systool.model.ThreadDumpSnapshot;
import com.systool.model.ThreadInfo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 锁竞争与死锁分析引擎。
 */
public final class LockAnalyzer {

    private LockAnalyzer() {
    }

    public static LockAnalysisResult analyze(ThreadDumpSnapshot snapshot) {
        if (snapshot == null) {
            return new LockAnalysisResult(
                    Collections.<DeadlockInfo>emptyList(),
                    Collections.<LockContentionItem>emptyList(),
                    Collections.<LockContentionItem>emptyList(),
                    0,
                    Collections.<String>emptyList());
        }

        Set<String> deadlockLockAddrs = new HashSet<String>();
        List<DeadlockInfo> deadlocks = snapshot.getDeadlocks();
        for (int i = 0; i < deadlocks.size(); i++) {
            deadlockLockAddrs.addAll(deadlocks.get(i).getLockAddresses());
        }

        Map<String, LockBucket> buckets = new LinkedHashMap<String, LockBucket>();
        List<ThreadInfo> threads = snapshot.getThreads();
        int totalBlocked = 0;
        for (int i = 0; i < threads.size(); i++) {
            ThreadInfo t = threads.get(i);
            if (t.getState() == ThreadInfo.ThreadState.BLOCKED) {
                totalBlocked++;
            }
            List<LockReference> refs = t.getLockReferences();
            for (int j = 0; j < refs.size(); j++) {
                LockReference ref = refs.get(j);
                String addr = ref.getLockAddress();
                if (addr.isEmpty()) {
                    continue;
                }
                LockBucket bucket = buckets.get(addr);
                if (bucket == null) {
                    bucket = new LockBucket(addr, ref.getLockClassName());
                    buckets.put(addr, bucket);
                }
                if (bucket.lockClassName.isEmpty() && !ref.getLockClassName().isEmpty()) {
                    bucket.lockClassName = ref.getLockClassName();
                }
                if (ref.isHolding()) {
                    bucket.owner = t;
                } else if (ref.isWaitingContention()) {
                    bucket.addWaiter(t, false);
                } else if (ref.isConditionWait()) {
                    bucket.addWaiter(t, true);
                }
            }
        }

        List<LockContentionItem> contentions = new ArrayList<LockContentionItem>();
        List<LockContentionItem> conditionWaits = new ArrayList<LockContentionItem>();

        for (LockBucket b : buckets.values()) {
            boolean inDeadlock = deadlockLockAddrs.contains(b.lockAddress);
            if (!b.contentionWaiters.isEmpty() || inDeadlock) {
                List<ThreadInfo> waiters = b.contentionWaiters.isEmpty()
                        ? b.conditionWaiters
                        : b.contentionWaiters;
                contentions.add(new LockContentionItem(
                        b.lockAddress,
                        b.lockClassName,
                        b.owner,
                        waiters,
                        inDeadlock,
                        false));
            } else if (!b.conditionWaiters.isEmpty()) {
                conditionWaits.add(new LockContentionItem(
                        b.lockAddress,
                        b.lockClassName,
                        b.owner,
                        b.conditionWaiters,
                        false,
                        true));
            }
        }

        Comparator<LockContentionItem> itemComparator = new Comparator<LockContentionItem>() {
            @Override
            public int compare(LockContentionItem a, LockContentionItem b) {
                if (a.isDeadlockInvolved() != b.isDeadlockInvolved()) {
                    return a.isDeadlockInvolved() ? -1 : 1;
                }
                int byWaiters = Integer.compare(b.getWaitingCount(), a.getWaitingCount());
                if (byWaiters != 0) {
                    return byWaiters;
                }
                return a.getLockAddress().compareTo(b.getLockAddress());
            }
        };
        Collections.sort(contentions, itemComparator);
        Collections.sort(conditionWaits, itemComparator);

        List<String> suggestions = new ArrayList<String>();
        if (!deadlocks.isEmpty()) {
            suggestions.add("检测到 " + deadlocks.size() + " 组 JVM 级死锁！请立即检查死锁线程的加锁顺序。");
        }
        if (!contentions.isEmpty()) {
            LockContentionItem top = contentions.get(0);
            String ownerName = top.getOwnerThread() == null ? "未知持有者" : top.getOwnerThread().getName();
            suggestions.add("热点锁 " + top.getLockAddress() + " (" + top.getLockClassName()
                    + ") 正在阻塞 " + top.getWaitingCount() + " 个线程，当前持有者: " + ownerName);
        } else if (deadlocks.isEmpty()) {
            suggestions.add("当前未发现明显的 synchronized/ReentrantLock 锁竞争阻塞。");
        }

        return new LockAnalysisResult(deadlocks, contentions, conditionWaits, totalBlocked, suggestions);
    }

    private static final class LockBucket {
        private final String lockAddress;
        private String lockClassName;
        private ThreadInfo owner;
        private final List<ThreadInfo> contentionWaiters = new ArrayList<ThreadInfo>();
        private final List<ThreadInfo> conditionWaiters = new ArrayList<ThreadInfo>();
        private final Set<String> seenContentionKeys = new HashSet<String>();
        private final Set<String> seenConditionKeys = new HashSet<String>();

        private LockBucket(String lockAddress, String lockClassName) {
            this.lockAddress = lockAddress;
            this.lockClassName = lockClassName == null ? "" : lockClassName;
        }

        private void addWaiter(ThreadInfo t, boolean conditionOnly) {
            String key = t.getIdentityKey() + "|" + t.getName();
            if (conditionOnly) {
                if (seenConditionKeys.add(key)) {
                    conditionWaiters.add(t);
                }
            } else {
                if (seenContentionKeys.add(key)) {
                    contentionWaiters.add(t);
                }
            }
        }
    }
}
