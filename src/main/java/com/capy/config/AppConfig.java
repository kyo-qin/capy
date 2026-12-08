package com.capy.config;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 全局应用启动配置与运行参数。
 */
public class AppConfig {

    /**
     * 运行模式：交互式 TUI、单应用一键 VM 巡检、整机全 Java 应用一键巡检、宿主机容量与参数调优。
     */
    public enum RunMode {
        TUI,
        INSPECT,
        INSPECT_ALL,
        TUNE,
        OTLP_RECEIVER
    }

    private final RunMode runMode;
    private final Integer initialPid;
    private final String jdkHome;
    private final String exportDir;
    private final boolean maskSensitiveArgs;
    private final boolean fullMode;
    private final List<String> jstackFiles;
    private final Integer manualPort;
    private final long gcIntervalMs;
    private final int diffCount;
    private final long diffIntervalMs;
    private final AiConfig aiConfig;
    private final int otlpPort;
    private final int otlpWebPort;

    public AppConfig(
            RunMode runMode,
            Integer initialPid,
            String jdkHome,
            String exportDir,
            boolean maskSensitiveArgs,
            boolean fullMode,
            List<String> jstackFiles,
            Integer manualPort,
            long gcIntervalMs,
            int diffCount,
            long diffIntervalMs) {
        this(runMode, initialPid, jdkHome, exportDir, maskSensitiveArgs, fullMode,
                jstackFiles, manualPort, gcIntervalMs, diffCount, diffIntervalMs,
                AiConfig.resolve(null, null, null));
    }

    public AppConfig(
            RunMode runMode,
            Integer initialPid,
            String jdkHome,
            String exportDir,
            boolean maskSensitiveArgs,
            boolean fullMode,
            List<String> jstackFiles,
            Integer manualPort,
            long gcIntervalMs,
            int diffCount,
            long diffIntervalMs,
            AiConfig aiConfig) {
        this(runMode, initialPid, jdkHome, exportDir, maskSensitiveArgs, fullMode,
                jstackFiles, manualPort, gcIntervalMs, diffCount, diffIntervalMs, aiConfig, 4318);
    }

    public AppConfig(
            RunMode runMode,
            Integer initialPid,
            String jdkHome,
            String exportDir,
            boolean maskSensitiveArgs,
            boolean fullMode,
            List<String> jstackFiles,
            Integer manualPort,
            long gcIntervalMs,
            int diffCount,
            long diffIntervalMs,
            AiConfig aiConfig,
            int otlpPort) {
        this(runMode, initialPid, jdkHome, exportDir, maskSensitiveArgs, fullMode,
                jstackFiles, manualPort, gcIntervalMs, diffCount, diffIntervalMs, aiConfig, otlpPort, 8088);
    }

    public AppConfig(
            RunMode runMode,
            Integer initialPid,
            String jdkHome,
            String exportDir,
            boolean maskSensitiveArgs,
            boolean fullMode,
            List<String> jstackFiles,
            Integer manualPort,
            long gcIntervalMs,
            int diffCount,
            long diffIntervalMs,
            AiConfig aiConfig,
            int otlpPort,
            int otlpWebPort) {
        this.runMode = runMode == null ? RunMode.TUI : runMode;
        this.initialPid = initialPid;
        this.jdkHome = jdkHome;
        this.exportDir = (exportDir == null || exportDir.trim().isEmpty()) ? "./reports" : exportDir.trim();
        this.maskSensitiveArgs = maskSensitiveArgs;
        this.fullMode = fullMode;
        this.jstackFiles = jstackFiles == null
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(jstackFiles));
        this.manualPort = manualPort;
        this.gcIntervalMs = gcIntervalMs > 200 ? gcIntervalMs : 2000L;
        this.diffCount = diffCount >= 2 ? diffCount : 3;
        this.diffIntervalMs = diffIntervalMs >= 200 ? diffIntervalMs : 2000L;
        this.aiConfig = aiConfig == null ? AiConfig.resolve(null, null, null) : aiConfig;
        this.otlpPort = otlpPort;
        this.otlpWebPort = otlpWebPort;
    }

    public static AppConfig defaults() {
        return new AppConfig(
                RunMode.TUI,
                null,
                null,
                "./reports",
                true,
                false,
                Collections.<String>emptyList(),
                null,
                2000L,
                3,
                2000L);
    }

    public RunMode getRunMode() {
        return runMode;
    }

    public Integer getInitialPid() {
        return initialPid;
    }

    public String getJdkHome() {
        return jdkHome;
    }

    public String getExportDir() {
        return exportDir;
    }

    public boolean isMaskSensitiveArgs() {
        return maskSensitiveArgs;
    }

    public boolean isFullMode() {
        return fullMode;
    }

    public List<String> getJstackFiles() {
        return jstackFiles;
    }

    public Integer getManualPort() {
        return manualPort;
    }

    public long getGcIntervalMs() {
        return gcIntervalMs;
    }

    public int getDiffCount() {
        return diffCount;
    }

    public long getDiffIntervalMs() {
        return diffIntervalMs;
    }

    public AiConfig getAiConfig() {
        return aiConfig;
    }

    public int getOtlpPort() {
        return otlpPort;
    }

    public int getOtlpWebPort() {
        return otlpWebPort;
    }
}
