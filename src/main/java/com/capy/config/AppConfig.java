package com.capy.config;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 全局应用启动配置与运行参数。
 */
public class AppConfig {

    /**
     * 默认 OTLP Trace 采样率（10%）。
     */
    public static final double DEFAULT_OTLP_SAMPLE_RATE = 0.1;

    /**
     * 默认 OTLP Trace 压缩存储上限（256 MiB）。
     */
    public static final long DEFAULT_OTLP_MAX_CAPTURE_BYTES = 256L * 1024 * 1024;

    /**
     * 默认遥测 Web 监听地址（允许服务器 IP 跨机访问）。
     */
    public static final String DEFAULT_OTLP_WEB_HOST = "127.0.0.1";

    /**
     * 运行模式：交互式 TUI、单应用一键 VM 巡检、整机全 Java 应用一键巡检、宿主机容量与参数调优。
     */
    public enum RunMode {
        TUI,
        INSPECT,
        INSPECT_ALL,
        TUNE,
        OTLP_RECEIVER,
        OTLP_ANALYZE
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
    private final String otlpWebHost;
    private final double otlpSampleRate;
    private final long otlpMaxCaptureBytes;
    private final List<String> appPackages;
    private final List<String> codePaths;
    private final String otlpAnalyzeDir;
    private final boolean otlpAiEnabled;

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
        this(runMode, initialPid, jdkHome, exportDir, maskSensitiveArgs, fullMode,
                jstackFiles, manualPort, gcIntervalMs, diffCount, diffIntervalMs, aiConfig, otlpPort, otlpWebPort,
                DEFAULT_OTLP_SAMPLE_RATE, DEFAULT_OTLP_MAX_CAPTURE_BYTES);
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
            int otlpWebPort,
            double otlpSampleRate,
            long otlpMaxCaptureBytes) {
        this(runMode, initialPid, jdkHome, exportDir, maskSensitiveArgs, fullMode,
                jstackFiles, manualPort, gcIntervalMs, diffCount, diffIntervalMs, aiConfig, otlpPort, otlpWebPort,
                DEFAULT_OTLP_WEB_HOST, otlpSampleRate, otlpMaxCaptureBytes);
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
            int otlpWebPort,
            String otlpWebHost,
            double otlpSampleRate,
            long otlpMaxCaptureBytes) {
        this(runMode, initialPid, jdkHome, exportDir, maskSensitiveArgs, fullMode,
                jstackFiles, manualPort, gcIntervalMs, diffCount, diffIntervalMs, aiConfig, otlpPort, otlpWebPort,
                otlpWebHost, otlpSampleRate, otlpMaxCaptureBytes, Collections.<String>emptyList());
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
            int otlpWebPort,
            String otlpWebHost,
            double otlpSampleRate,
            long otlpMaxCaptureBytes,
            List<String> appPackages) {
        this(runMode, initialPid, jdkHome, exportDir, maskSensitiveArgs, fullMode,
                jstackFiles, manualPort, gcIntervalMs, diffCount, diffIntervalMs, aiConfig, otlpPort, otlpWebPort,
                otlpWebHost, otlpSampleRate, otlpMaxCaptureBytes, appPackages, Collections.<String>emptyList(), null, false);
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
            int otlpWebPort,
            String otlpWebHost,
            double otlpSampleRate,
            long otlpMaxCaptureBytes,
            List<String> appPackages,
            List<String> codePaths,
            String otlpAnalyzeDir) {
        this(runMode, initialPid, jdkHome, exportDir, maskSensitiveArgs, fullMode,
                jstackFiles, manualPort, gcIntervalMs, diffCount, diffIntervalMs, aiConfig, otlpPort, otlpWebPort,
                otlpWebHost, otlpSampleRate, otlpMaxCaptureBytes, appPackages, codePaths, otlpAnalyzeDir, false);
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
            int otlpWebPort,
            String otlpWebHost,
            double otlpSampleRate,
            long otlpMaxCaptureBytes,
            List<String> appPackages,
            List<String> codePaths,
            String otlpAnalyzeDir,
            boolean otlpAiEnabled) {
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
        this.otlpWebHost = (otlpWebHost == null || otlpWebHost.trim().isEmpty())
                ? DEFAULT_OTLP_WEB_HOST : otlpWebHost.trim();
        this.otlpSampleRate = (Double.isFinite(otlpSampleRate) && otlpSampleRate > 0.0 && otlpSampleRate <= 1.0)
                ? otlpSampleRate : DEFAULT_OTLP_SAMPLE_RATE;
        this.otlpMaxCaptureBytes = otlpMaxCaptureBytes > 0L
                ? otlpMaxCaptureBytes : DEFAULT_OTLP_MAX_CAPTURE_BYTES;
        this.appPackages = normalizePackages(appPackages);
        this.codePaths = normalizeCodePaths(codePaths);
        this.otlpAnalyzeDir = otlpAnalyzeDir == null ? "" : otlpAnalyzeDir.trim();
        this.otlpAiEnabled = otlpAiEnabled;
    }

    private static List<String> normalizeCodePaths(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> cleaned = new ArrayList<String>(raw.size());
        for (String item : raw) {
            if (item == null) {
                continue;
            }
            String p = item.trim();
            if (!p.isEmpty() && !cleaned.contains(p)) {
                cleaned.add(p);
            }
        }
        return cleaned.isEmpty() ? Collections.<String>emptyList() : Collections.unmodifiableList(cleaned);
    }

    private static List<String> normalizePackages(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> cleaned = new ArrayList<String>(raw.size());
        for (String item : raw) {
            if (item == null) {
                continue;
            }
            String pkg = item.trim();
            while (pkg.endsWith(".")) {
                pkg = pkg.substring(0, pkg.length() - 1).trim();
            }
            if (!pkg.isEmpty() && !cleaned.contains(pkg)) {
                cleaned.add(pkg);
            }
        }
        return cleaned.isEmpty() ? Collections.<String>emptyList() : Collections.unmodifiableList(cleaned);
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

    public String getOtlpWebHost() {
        return otlpWebHost;
    }

    public double getOtlpSampleRate() {
        return otlpSampleRate;
    }

    public long getOtlpMaxCaptureBytes() {
        return otlpMaxCaptureBytes;
    }

    public List<String> getAppPackages() {
        return appPackages;
    }

    public List<String> getCodePaths() {
        return codePaths;
    }

    public boolean isOtlpAiEnabled() {
        return otlpAiEnabled;
    }

    public String getOtlpAnalyzeDir() {
        return otlpAnalyzeDir;
    }
}
