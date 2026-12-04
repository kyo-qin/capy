package com.systool.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 本地 Java 进程基础信息与资源占用模型。
 */
public class JavaProcessInfo {

    private final int pid;
    private final int ppid;
    private final String ownerUser;
    private final String appName;
    private final String mainClass;
    private final String executablePath;
    private final String workingDir;
    private final String commandLine;
    private final String xms;
    private final String xmx;
    private final String gcCollector;
    private final String gcLogPath;
    private final Integer hintedPort;
    private final List<String> jvmFlags;
    private final double cpuPercent;
    private final double avgCpuPercent;
    private final double memPercent;
    private final long rssKb;
    private final int threadCount;
    private final String elapsedTime;
    private final String resourceNote;

    public JavaProcessInfo(
            int pid,
            int ppid,
            String ownerUser,
            String appName,
            String mainClass,
            String executablePath,
            String workingDir,
            String commandLine,
            String xms,
            String xmx,
            String gcCollector,
            String gcLogPath,
            Integer hintedPort,
            List<String> jvmFlags,
            double cpuPercent,
            double memPercent,
            long rssKb,
            int threadCount,
            String elapsedTime,
            String resourceNote) {
        this(pid, ppid, ownerUser, appName, mainClass, executablePath, workingDir,
                commandLine, xms, xmx, gcCollector, gcLogPath, hintedPort, jvmFlags,
                cpuPercent, cpuPercent, memPercent, rssKb, threadCount, elapsedTime, resourceNote);
    }

    public JavaProcessInfo(
            int pid,
            int ppid,
            String ownerUser,
            String appName,
            String mainClass,
            String executablePath,
            String workingDir,
            String commandLine,
            String xms,
            String xmx,
            String gcCollector,
            String gcLogPath,
            Integer hintedPort,
            List<String> jvmFlags,
            double cpuPercent,
            double avgCpuPercent,
            double memPercent,
            long rssKb,
            int threadCount,
            String elapsedTime,
            String resourceNote) {
        this.pid = pid;
        this.ppid = ppid;
        this.ownerUser = ownerUser == null ? "" : ownerUser;
        this.appName = appName == null ? "" : appName;
        this.mainClass = mainClass == null ? "" : mainClass;
        this.executablePath = executablePath == null ? "" : executablePath;
        this.workingDir = workingDir == null ? "" : workingDir;
        this.commandLine = commandLine == null ? "" : commandLine;
        this.xms = xms == null ? "" : xms;
        this.xmx = xmx == null ? "" : xmx;
        this.gcCollector = gcCollector == null ? "" : gcCollector;
        this.gcLogPath = gcLogPath == null ? "" : gcLogPath;
        this.hintedPort = hintedPort;
        this.jvmFlags = jvmFlags == null
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(jvmFlags));
        this.cpuPercent = cpuPercent;
        this.avgCpuPercent = avgCpuPercent;
        this.memPercent = memPercent;
        this.rssKb = rssKb;
        this.threadCount = threadCount;
        this.elapsedTime = elapsedTime == null ? "-" : elapsedTime;
        this.resourceNote = resourceNote == null ? "" : resourceNote;
    }

    public int getPid() {
        return pid;
    }

    public int getPpid() {
        return ppid;
    }

    public String getOwnerUser() {
        return ownerUser;
    }

    public String getAppName() {
        return appName;
    }

    public String getMainClass() {
        return mainClass;
    }

    public String getExecutablePath() {
        return executablePath;
    }

    public String getWorkingDir() {
        return workingDir;
    }

    public String getCommandLine() {
        return commandLine;
    }

    public String getXms() {
        return xms;
    }

    public String getXmx() {
        return xmx;
    }

    public String getGcCollector() {
        return gcCollector;
    }

    public String getGcLogPath() {
        return gcLogPath;
    }

    public Integer getHintedPort() {
        return hintedPort;
    }

    public List<String> getJvmFlags() {
        return jvmFlags;
    }

    public double getCpuPercent() {
        return cpuPercent;
    }

    public double getAvgCpuPercent() {
        return avgCpuPercent;
    }

    public double getMemPercent() {
        return memPercent;
    }

    public long getRssKb() {
        return rssKb;
    }

    public int getThreadCount() {
        return threadCount;
    }

    public String getElapsedTime() {
        return elapsedTime;
    }

    public String getResourceNote() {
        return resourceNote;
    }

    public String getHeapSummary() {
        if (xms.isEmpty() && xmx.isEmpty()) {
            return "未显式指定堆大小";
        }
        return (xms.isEmpty() ? "?" : xms) + " / " + (xmx.isEmpty() ? "?" : xmx);
    }
}
