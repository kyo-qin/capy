package com.systool.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 锁分析汇总模型（含死锁、真实锁竞争、空闲条件等待与诊断建议）。
 */
public class LockAnalysisResult {

    private final List<DeadlockInfo> deadlocks;
    private final List<LockContentionItem> contentions;
    private final List<LockContentionItem> conditionWaits;
    private final int totalBlockedThreads;
    private final List<String> suggestions;

    public LockAnalysisResult(
            List<DeadlockInfo> deadlocks,
            List<LockContentionItem> contentions,
            List<LockContentionItem> conditionWaits,
            int totalBlockedThreads,
            List<String> suggestions) {
        this.deadlocks = deadlocks == null
                ? Collections.<DeadlockInfo>emptyList()
                : Collections.unmodifiableList(new ArrayList<DeadlockInfo>(deadlocks));
        this.contentions = contentions == null
                ? Collections.<LockContentionItem>emptyList()
                : Collections.unmodifiableList(new ArrayList<LockContentionItem>(contentions));
        this.conditionWaits = conditionWaits == null
                ? Collections.<LockContentionItem>emptyList()
                : Collections.unmodifiableList(new ArrayList<LockContentionItem>(conditionWaits));
        this.totalBlockedThreads = totalBlockedThreads;
        this.suggestions = suggestions == null
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(suggestions));
    }

    public List<DeadlockInfo> getDeadlocks() {
        return deadlocks;
    }

    public List<LockContentionItem> getContentions() {
        return contentions;
    }

    public List<LockContentionItem> getConditionWaits() {
        return conditionWaits;
    }

    public int getTotalBlockedThreads() {
        return totalBlockedThreads;
    }

    public List<String> getSuggestions() {
        return suggestions;
    }
}
