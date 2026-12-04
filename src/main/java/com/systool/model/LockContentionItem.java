package com.systool.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 单个锁竞争项模型（持有者与等待者列表）。
 */
public class LockContentionItem {

    private final String lockAddress;
    private final String lockClassName;
    private final ThreadInfo ownerThread;
    private final List<ThreadInfo> waitingThreads;
    private final boolean deadlockInvolved;
    private final boolean conditionWaitOnly;

    public LockContentionItem(
            String lockAddress,
            String lockClassName,
            ThreadInfo ownerThread,
            List<ThreadInfo> waitingThreads,
            boolean deadlockInvolved,
            boolean conditionWaitOnly) {
        this.lockAddress = lockAddress == null ? "" : lockAddress;
        this.lockClassName = lockClassName == null ? "" : lockClassName;
        this.ownerThread = ownerThread;
        this.waitingThreads = waitingThreads == null
                ? Collections.<ThreadInfo>emptyList()
                : Collections.unmodifiableList(new ArrayList<ThreadInfo>(waitingThreads));
        this.deadlockInvolved = deadlockInvolved;
        this.conditionWaitOnly = conditionWaitOnly;
    }

    public String getLockAddress() {
        return lockAddress;
    }

    public String getLockClassName() {
        return lockClassName;
    }

    public ThreadInfo getOwnerThread() {
        return ownerThread;
    }

    public List<ThreadInfo> getWaitingThreads() {
        return waitingThreads;
    }

    public int getWaitingCount() {
        return waitingThreads.size();
    }

    public boolean isDeadlockInvolved() {
        return deadlockInvolved;
    }

    public boolean isConditionWaitOnly() {
        return conditionWaitOnly;
    }
}
