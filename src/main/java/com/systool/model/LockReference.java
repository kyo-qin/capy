package com.systool.model;

/**
 * 线程堆栈中的锁引用明细模型。
 */
public class LockReference {

    public enum Action {
        LOCKED("已持有"),
        WAITING_TO_LOCK("等待加锁"),
        WAITING_ON("条件等待(wait)"),
        PARKING_TO_WAIT("挂起等待(park)"),
        OWNABLE_SYNCHRONIZER("自有同步器(AQS)");

        private final String label;

        Action(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }
    }

    private final Action action;
    private final String lockAddress;
    private final String lockClassName;
    private final int frameIndex;

    public LockReference(Action action, String lockAddress, String lockClassName, int frameIndex) {
        this.action = action;
        this.lockAddress = lockAddress == null ? "" : lockAddress;
        this.lockClassName = lockClassName == null ? "" : lockClassName;
        this.frameIndex = frameIndex;
    }

    public Action getAction() {
        return action;
    }

    public String getLockAddress() {
        return lockAddress;
    }

    public String getLockClassName() {
        return lockClassName;
    }

    public int getFrameIndex() {
        return frameIndex;
    }

    public boolean isHolding() {
        return action == Action.LOCKED || action == Action.OWNABLE_SYNCHRONIZER;
    }

    public boolean isWaitingContention() {
        return action == Action.WAITING_TO_LOCK;
    }

    public boolean isConditionWait() {
        return action == Action.WAITING_ON || action == Action.PARKING_TO_WAIT;
    }
}
