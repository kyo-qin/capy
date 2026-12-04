package com.systool.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * CPU 热点线程分析报告模型（支持完整堆栈关联与 view 只读 OS 级热点降级）。
 */
public class HotThreadReport {

    private final long sampleTimeMs;
    private final long sampleWindowMs;
    private final String sourceDescription;
    private final boolean exactCpuAvailable;
    private final boolean osOnlyMode;
    private final List<HotThreadItem> hotThreads;
    private final List<HotMethodItem> hotMethods;
    private final List<String> osThreadOverview;
    private final String note;

    public HotThreadReport(
            long sampleTimeMs,
            long sampleWindowMs,
            String sourceDescription,
            boolean exactCpuAvailable,
            boolean osOnlyMode,
            List<HotThreadItem> hotThreads,
            List<HotMethodItem> hotMethods,
            List<String> osThreadOverview,
            String note) {
        this.sampleTimeMs = sampleTimeMs;
        this.sampleWindowMs = sampleWindowMs;
        this.sourceDescription = sourceDescription == null ? "" : sourceDescription;
        this.exactCpuAvailable = exactCpuAvailable;
        this.osOnlyMode = osOnlyMode;
        this.hotThreads = hotThreads == null
                ? Collections.<HotThreadItem>emptyList()
                : Collections.unmodifiableList(new ArrayList<HotThreadItem>(hotThreads));
        this.hotMethods = hotMethods == null
                ? Collections.<HotMethodItem>emptyList()
                : Collections.unmodifiableList(new ArrayList<HotMethodItem>(hotMethods));
        this.osThreadOverview = osThreadOverview == null
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(osThreadOverview));
        this.note = note == null ? "" : note;
    }

    public long getSampleTimeMs() {
        return sampleTimeMs;
    }

    public long getSampleWindowMs() {
        return sampleWindowMs;
    }

    public String getSourceDescription() {
        return sourceDescription;
    }

    public boolean isExactCpuAvailable() {
        return exactCpuAvailable;
    }

    public boolean isOsOnlyMode() {
        return osOnlyMode;
    }

    public List<HotThreadItem> getHotThreads() {
        return hotThreads;
    }

    public List<HotMethodItem> getHotMethods() {
        return hotMethods;
    }

    public List<String> getOsThreadOverview() {
        return osThreadOverview;
    }

    public String getNote() {
        return note;
    }
}
