package com.systool.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 两次堆对象直方图增长对比总结果模型。
 */
public class HeapDiffResult {

    private final HeapHistogramSnapshot before;
    private final HeapHistogramSnapshot after;
    private final long totalDeltaBytes;
    private final long totalDeltaInstances;
    private final List<HeapClassDiffItem> items;

    public HeapDiffResult(
            HeapHistogramSnapshot before,
            HeapHistogramSnapshot after,
            long totalDeltaBytes,
            long totalDeltaInstances,
            List<HeapClassDiffItem> items) {
        this.before = before;
        this.after = after;
        this.totalDeltaBytes = totalDeltaBytes;
        this.totalDeltaInstances = totalDeltaInstances;
        this.items = items == null
                ? Collections.<HeapClassDiffItem>emptyList()
                : Collections.unmodifiableList(new ArrayList<HeapClassDiffItem>(items));
    }

    public HeapHistogramSnapshot getBefore() {
        return before;
    }

    public HeapHistogramSnapshot getAfter() {
        return after;
    }

    public long getTotalDeltaBytes() {
        return totalDeltaBytes;
    }

    public long getTotalDeltaInstances() {
        return totalDeltaInstances;
    }

    public List<HeapClassDiffItem> getItems() {
        return items;
    }
}
