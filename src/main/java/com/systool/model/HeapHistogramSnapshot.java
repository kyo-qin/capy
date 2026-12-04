package com.systool.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 单次堆对象直方图快照模型。
 */
public class HeapHistogramSnapshot {

    private final long sampleTimeMs;
    private final int targetPid;
    private final String sourceDescription;
    private final long totalInstances;
    private final long totalBytes;
    private final List<HeapClassItem> items;
    private final String note;

    public HeapHistogramSnapshot(
            long sampleTimeMs,
            int targetPid,
            String sourceDescription,
            long totalInstances,
            long totalBytes,
            List<HeapClassItem> items,
            String note) {
        this.sampleTimeMs = sampleTimeMs;
        this.targetPid = targetPid;
        this.sourceDescription = sourceDescription == null ? "" : sourceDescription;
        this.totalInstances = totalInstances;
        this.totalBytes = totalBytes;
        this.items = items == null
                ? Collections.<HeapClassItem>emptyList()
                : Collections.unmodifiableList(new ArrayList<HeapClassItem>(items));
        this.note = note == null ? "" : note;
    }

    public long getSampleTimeMs() {
        return sampleTimeMs;
    }

    public int getTargetPid() {
        return targetPid;
    }

    public String getSourceDescription() {
        return sourceDescription;
    }

    public long getTotalInstances() {
        return totalInstances;
    }

    public long getTotalBytes() {
        return totalBytes;
    }

    public List<HeapClassItem> getItems() {
        return items;
    }

    public String getNote() {
        return note;
    }
}
