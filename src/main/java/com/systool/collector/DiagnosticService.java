package com.systool.collector;

import com.systool.config.AppConfig;
import com.systool.model.DiagnosticReport;
import com.systool.model.GcAnalysisSummary;
import com.systool.model.GcSamplePoint;
import com.systool.model.HeapDiffResult;
import com.systool.model.HeapHistogramSnapshot;
import com.systool.model.HostCapacityTuningReport;
import com.systool.model.HostResourceSnapshot;
import com.systool.model.HotThreadReport;
import com.systool.model.JavaProcessInfo;
import com.systool.model.LockAnalysisResult;
import com.systool.model.NetworkAnalysisResult;
import com.systool.model.ProcessDeepResource;
import com.systool.model.RiskDiagnosisResult;
import com.systool.model.StackDiffResult;
import com.systool.model.SystemHealthSnapshot;
import com.systool.model.ThreadDumpSnapshot;
import com.systool.model.VmTuningEvaluation;
import com.systool.parser.GcAnalyzer;
import com.systool.parser.LockAnalyzer;
import com.systool.parser.RiskDiagnosisEngine;
import com.systool.parser.StackDiffAnalyzer;
import com.systool.parser.VmTuningAnalyzer;
import com.systool.util.OsDetector;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 综合 VM 巡检与全套报告数据编排服务（供 TUI 一键体检、HTML 导出、无头 CLI 巡检复用）。
 */
public class DiagnosticService {

    private final AppConfig config;
    private final JdkToolLocator toolLocator;
    private final ProcessCollector processCollector;
    private final SystemHealthCollector systemHealthCollector;
    private final ThreadDumpCollector threadDumpCollector;
    private final HotThreadCollector hotThreadCollector;
    private final GcCollector gcCollector;
    private final NetworkCollector networkCollector;
    private final HeapHistogramCollector heapHistogramCollector;
    private final HostResourceCollector hostResourceCollector;

    public DiagnosticService(AppConfig config) {
        this.config = config == null ? AppConfig.defaults() : config;
        this.toolLocator = new JdkToolLocator(this.config.getJdkHome());
        this.processCollector = new ProcessCollector(this.toolLocator);
        this.systemHealthCollector = new SystemHealthCollector();
        this.threadDumpCollector = new ThreadDumpCollector(this.toolLocator);
        this.hotThreadCollector = new HotThreadCollector(this.threadDumpCollector);
        this.gcCollector = new GcCollector(this.toolLocator);
        this.networkCollector = new NetworkCollector();
        this.heapHistogramCollector = new HeapHistogramCollector(this.toolLocator);
        this.hostResourceCollector = new HostResourceCollector();
    }

    public JdkToolLocator getToolLocator() {
        return toolLocator;
    }

    public ProcessCollector getProcessCollector() {
        return processCollector;
    }

    public SystemHealthCollector getSystemHealthCollector() {
        return systemHealthCollector;
    }

    public ThreadDumpCollector getThreadDumpCollector() {
        return threadDumpCollector;
    }

    public HotThreadCollector getHotThreadCollector() {
        return hotThreadCollector;
    }

    public GcCollector getGcCollector() {
        return gcCollector;
    }

    public NetworkCollector getNetworkCollector() {
        return networkCollector;
    }

    public HeapHistogramCollector getHeapHistogramCollector() {
        return heapHistogramCollector;
    }

    public HostResourceCollector getHostResourceCollector() {
        return hostResourceCollector;
    }

    /**
     * 采集宿主机真实系统资源并评估当前所有已部署 Java VM 的启动参数合理性与调整建议。
     */
    public HostCapacityTuningReport runHostCapacityTuning(List<JavaProcessInfo> knownProcesses) {
        HostResourceSnapshot host = hostResourceCollector.collect();
        List<JavaProcessInfo> procs = (knownProcesses != null && !knownProcesses.isEmpty())
                ? knownProcesses
                : processCollector.listJavaProcesses();
        return VmTuningAnalyzer.analyze(
                System.currentTimeMillis(),
                OsDetector.getHostName(),
                OsDetector.describeEnvironment(),
                host,
                procs);
    }

    /**
     * 执行一键 VM 巡检并生成完整诊断报告（支持完整模式、root切属主、view只读降级，且可复用 TUI 已有采样）。
     */
    public DiagnosticReport runInspection(
            JavaProcessInfo proc,
            boolean freshFullMode,
            boolean maskSensitiveArgs,
            Integer manualPort,
            ThreadDumpSnapshot existingDump,
            HotThreadReport existingHot,
            List<ThreadDumpSnapshot> existingDiffPool,
            List<GcSamplePoint> existingGcSamples,
            String existingGcSource,
            NetworkAnalysisResult existingNetwork,
            HeapHistogramSnapshot existingHeapSnap,
            HeapDiffResult existingHeapDiff) {

        long startMs = System.currentTimeMillis();
        boolean readOnly = OsDetector.isReadOnlyFor(proc.getOwnerUser());
        List<String> notes = new ArrayList<String>();
        if (readOnly) {
            notes.add("当前用户 (" + OsDetector.getCurrentUser() + ") 与进程属主 ("
                    + proc.getOwnerUser() + ") 不一致且非 root，已启用 view 只读降级模式。");
        }

        // 1. OS / 容器与深度资源
        ProcessDeepResource deepRes = processCollector.collectDeepResource(
                proc, gcCollector, networkCollector, manualPort);
        SystemHealthSnapshot sysHealth = deepRes != null
                ? deepRes.getSystemHealth()
                : systemHealthCollector.collect(proc);

        // 2. 线程堆栈与多帧对比池（优先复用或读取 --jstack-file 离线文件）
        ThreadDumpSnapshot dump = freshFullMode ? null : existingDump;
        List<ThreadDumpSnapshot> diffPool = new ArrayList<ThreadDumpSnapshot>();
        if (!freshFullMode && existingDiffPool != null) {
            diffPool.addAll(existingDiffPool);
        }

        if (!config.getJstackFiles().isEmpty() && dump == null && diffPool.isEmpty()) {
            try {
                List<ThreadDumpSnapshot> offline = threadDumpCollector.loadFromFiles(
                        proc.getPid(), config.getJstackFiles());
                if (!offline.isEmpty()) {
                    diffPool.addAll(offline);
                    dump = offline.get(offline.size() - 1);
                }
            } catch (IOException e) {
                notes.add("加载离线 JStack 文件失败: " + e.getMessage());
            }
        }

        if (!readOnly && (dump == null || freshFullMode)) {
            ThreadDumpCollector.DumpCollectResult cap = threadDumpCollector.capture(proc);
            if (cap.isSuccess()) {
                dump = cap.getSnapshot();
            } else if (!cap.getErrorMessage().isEmpty()) {
                notes.add(cap.getErrorMessage());
            }
        }

        if (freshFullMode && !readOnly && diffPool.size() < 2) {
            if (dump != null && diffPool.isEmpty()) {
                diffPool.add(dump);
            }
            int needed = Math.max(0, config.getDiffCount() - diffPool.size());
            for (int i = 0; i < needed; i++) {
                try {
                    Thread.sleep(Math.min(1000L, config.getDiffIntervalMs()));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                ThreadDumpCollector.DumpCollectResult next = threadDumpCollector.capture(proc);
                if (next.isSuccess()) {
                    diffPool.add(next.getSnapshot());
                    dump = next.getSnapshot();
                }
            }
        }

        LockAnalysisResult lockRes = dump == null ? null : LockAnalyzer.analyze(dump);
        StackDiffResult diffRes = diffPool.size() >= 2 ? StackDiffAnalyzer.analyze(diffPool) : null;

        // 3. CPU 热点线程
        HotThreadReport hotReport = (freshFullMode || existingHot == null)
                ? hotThreadCollector.collect(proc, dump)
                : existingHot;

        // 4. GC 采样与趋势（优先保留 TUI 已录制的连续序列，否则单次采集/只读日志降级）
        List<GcSamplePoint> gcPoints = new ArrayList<GcSamplePoint>();
        String gcSrc = existingGcSource == null ? "" : existingGcSource;
        if (!freshFullMode && existingGcSamples != null && !existingGcSamples.isEmpty()) {
            gcPoints.addAll(existingGcSamples);
        } else {
            GcCollector.GcCollectResult gcRes = gcCollector.collectSingle(proc);
            if (gcRes.isSuccess()) {
                gcPoints.addAll(gcRes.getLogSeries());
                gcSrc = gcRes.getSourceNote();
                if (freshFullMode && !readOnly && gcPoints.size() == 1 && "jstat".equals(gcPoints.get(0).getSourceType())) {
                    // 完整体检时多采 1 个点以便生成吞吐量估算
                    try {
                        Thread.sleep(800L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    GcCollector.GcCollectResult gc2 = gcCollector.collectSingle(proc);
                    if (gc2.isSuccess() && gc2.getSamplePoint() != null) {
                        gcPoints.add(gc2.getSamplePoint());
                    }
                }
            } else if (!gcRes.getErrorMessage().isEmpty()) {
                notes.add(gcRes.getErrorMessage());
            }
        }
        GcAnalysisSummary gcSummary = gcPoints.isEmpty() ? null : GcAnalyzer.summarize(gcPoints, gcSrc);

        // 5. 网络连接聚合
        NetworkAnalysisResult netRes = (freshFullMode || existingNetwork == null)
                ? networkCollector.collect(proc, manualPort != null ? manualPort : config.getManualPort())
                : existingNetwork;

        // 6. 宿主机资源与多 VM 容量/启动参数合理性评估（只读可用）
        HostCapacityTuningReport hostTuning = runHostCapacityTuning(null);
        VmTuningEvaluation curVmTuning = hostTuning.findByPid(proc.getPid());
        if (curVmTuning == null) {
            HostCapacityTuningReport singleFallback = VmTuningAnalyzer.analyze(
                    System.currentTimeMillis(),
                    OsDetector.getHostName(),
                    OsDetector.describeEnvironment(),
                    hostTuning.getHostResource(),
                    Collections.singletonList(proc));
            curVmTuning = singleFallback.findByPid(proc.getPid());
        }

        long endMs = System.currentTimeMillis();
        RiskDiagnosisResult riskRes = RiskDiagnosisEngine.evaluate(
                startMs, endMs, readOnly, proc, sysHealth,
                dump, lockRes, hotReport, diffRes, gcPoints, gcSummary, netRes,
                hostTuning, curVmTuning);

        return new DiagnosticReport(
                endMs,
                OsDetector.getHostName(),
                OsDetector.describeEnvironment(),
                toolLocator.describeToolchain(proc),
                readOnly,
                maskSensitiveArgs,
                proc,
                deepRes,
                riskRes,
                dump,
                hotReport,
                lockRes,
                diffRes,
                gcPoints,
                gcSummary,
                netRes,
                existingHeapSnap,
                existingHeapDiff,
                hostTuning,
                curVmTuning,
                notes);
    }
}
