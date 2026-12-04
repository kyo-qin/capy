package com.systool.model;

/**
 * 两次堆对象直方图增长对比条目模型。
 */
public class HeapClassDiffItem {

    private final String className;
    private final long beforeInstances;
    private final long afterInstances;
    private final long deltaInstances;
    private final long beforeBytes;
    private final long afterBytes;
    private final long deltaBytes;

    public HeapClassDiffItem(
            String className,
            long beforeInstances,
            long afterInstances,
            long deltaInstances,
            long beforeBytes,
            long afterBytes,
            long deltaBytes) {
        this.className = className == null ? "" : className;
        this.beforeInstances = beforeInstances;
        this.afterInstances = afterInstances;
        this.deltaInstances = deltaInstances;
        this.beforeBytes = beforeBytes;
        this.afterBytes = afterBytes;
        this.deltaBytes = deltaBytes;
    }

    public String getClassName() {
        return className;
    }

    public long getBeforeInstances() {
        return beforeInstances;
    }

    public long getAfterInstances() {
        return afterInstances;
    }

    public long getDeltaInstances() {
        return deltaInstances;
    }

    public long getBeforeBytes() {
        return beforeBytes;
    }

    public long getAfterBytes() {
        return afterBytes;
    }

    public long getDeltaBytes() {
        return deltaBytes;
    }
}
