package com.systool.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 选中进程按需拉取的深度资源摘要（工作目录、系统/容器体检、实时堆使用率、监听端口）。
 */
public class ProcessDeepResource {

    private final int pid;
    private final long sampleTimeMs;
    private final String workingDir;
    private final SystemHealthSnapshot systemHealth;
    private final GcSamplePoint heapSnapshot;
    private final String heapSourceNote;
    private final List<String> listeningPorts;
    private final String note;

    public ProcessDeepResource(
            int pid,
            long sampleTimeMs,
            String workingDir,
            SystemHealthSnapshot systemHealth,
            GcSamplePoint heapSnapshot,
            String heapSourceNote,
            List<String> listeningPorts,
            String note) {
        this.pid = pid;
        this.sampleTimeMs = sampleTimeMs;
        this.workingDir = workingDir == null ? "" : workingDir;
        this.systemHealth = systemHealth;
        this.heapSnapshot = heapSnapshot;
        this.heapSourceNote = heapSourceNote == null ? "" : heapSourceNote;
        this.listeningPorts = listeningPorts == null
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(listeningPorts));
        this.note = note == null ? "" : note;
    }

    public int getPid() {
        return pid;
    }

    public long getSampleTimeMs() {
        return sampleTimeMs;
    }

    public String getWorkingDir() {
        return workingDir;
    }

    public SystemHealthSnapshot getSystemHealth() {
        return systemHealth;
    }

    public GcSamplePoint getHeapSnapshot() {
        return heapSnapshot;
    }

    public String getHeapSourceNote() {
        return heapSourceNote;
    }

    public List<String> getListeningPorts() {
        return listeningPorts;
    }

    public String getNote() {
        return note;
    }
}
