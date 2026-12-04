package com.systool.model;

/**
 * 堆直方图单个类占用明细模型。
 */
public class HeapClassItem {

    private final int rank;
    private final String className;
    private final long instances;
    private final long bytes;

    public HeapClassItem(int rank, String className, long instances, long bytes) {
        this.rank = rank;
        this.className = className == null ? "" : className;
        this.instances = instances;
        this.bytes = bytes;
    }

    public int getRank() {
        return rank;
    }

    public String getClassName() {
        return className;
    }

    public long getInstances() {
        return instances;
    }

    public long getBytes() {
        return bytes;
    }
}
