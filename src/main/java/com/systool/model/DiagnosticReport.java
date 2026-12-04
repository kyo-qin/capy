package com.systool.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 单文件离线 HTML 巡检/诊断报告聚合根模型。
 */
public class DiagnosticReport {

    private final long generatedAtMs;
    private final String hostName;
    private final String environmentInfo;
    private final String jdkLocatorSummary;
    private final boolean readOnlyMode;
    private final boolean maskSensitiveArgs;
    private final JavaProcessInfo processInfo;
    private final ProcessDeepResource deepResource;
    private final RiskDiagnosisResult riskDiagnosis;
    private final ThreadDumpSnapshot threadDump;
    private final HotThreadReport hotThreadReport;
    private final LockAnalysisResult lockAnalysis;
    private final StackDiffResult stackDiffResult;
    private final List<GcSamplePoint> gcSamples;
    private final GcAnalysisSummary gcSummary;
    private final NetworkAnalysisResult networkResult;
    private final HeapHistogramSnapshot heapSnapshot;
    private final HeapDiffResult heapDiffResult;
    private final HostCapacityTuningReport hostTuningReport;
    private final VmTuningEvaluation currentVmTuning;
    private final List<String> notes;

    public DiagnosticReport(
            long generatedAtMs,
            String hostName,
            String environmentInfo,
            String jdkLocatorSummary,
            boolean readOnlyMode,
            boolean maskSensitiveArgs,
            JavaProcessInfo processInfo,
            ProcessDeepResource deepResource,
            RiskDiagnosisResult riskDiagnosis,
            ThreadDumpSnapshot threadDump,
            HotThreadReport hotThreadReport,
            LockAnalysisResult lockAnalysis,
            StackDiffResult stackDiffResult,
            List<GcSamplePoint> gcSamples,
            GcAnalysisSummary gcSummary,
            NetworkAnalysisResult networkResult,
            HeapHistogramSnapshot heapSnapshot,
            HeapDiffResult heapDiffResult,
            HostCapacityTuningReport hostTuningReport,
            VmTuningEvaluation currentVmTuning,
            List<String> notes) {
        this.generatedAtMs = generatedAtMs;
        this.hostName = hostName == null ? "" : hostName;
        this.environmentInfo = environmentInfo == null ? "" : environmentInfo;
        this.jdkLocatorSummary = jdkLocatorSummary == null ? "" : jdkLocatorSummary;
        this.readOnlyMode = readOnlyMode;
        this.maskSensitiveArgs = maskSensitiveArgs;
        this.processInfo = processInfo;
        this.deepResource = deepResource;
        this.riskDiagnosis = riskDiagnosis;
        this.threadDump = threadDump;
        this.hotThreadReport = hotThreadReport;
        this.lockAnalysis = lockAnalysis;
        this.stackDiffResult = stackDiffResult;
        this.gcSamples = gcSamples == null
                ? Collections.<GcSamplePoint>emptyList()
                : Collections.unmodifiableList(new ArrayList<GcSamplePoint>(gcSamples));
        this.gcSummary = gcSummary;
        this.networkResult = networkResult;
        this.heapSnapshot = heapSnapshot;
        this.heapDiffResult = heapDiffResult;
        this.hostTuningReport = hostTuningReport;
        this.currentVmTuning = currentVmTuning;
        this.notes = notes == null
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(notes));
    }

    public long getGeneratedAtMs() {
        return generatedAtMs;
    }

    public String getHostName() {
        return hostName;
    }

    public String getEnvironmentInfo() {
        return environmentInfo;
    }

    public String getJdkLocatorSummary() {
        return jdkLocatorSummary;
    }

    public boolean isReadOnlyMode() {
        return readOnlyMode;
    }

    public boolean isMaskSensitiveArgs() {
        return maskSensitiveArgs;
    }

    public JavaProcessInfo getProcessInfo() {
        return processInfo;
    }

    public ProcessDeepResource getDeepResource() {
        return deepResource;
    }

    public RiskDiagnosisResult getRiskDiagnosis() {
        return riskDiagnosis;
    }

    public ThreadDumpSnapshot getThreadDump() {
        return threadDump;
    }

    public HotThreadReport getHotThreadReport() {
        return hotThreadReport;
    }

    public LockAnalysisResult getLockAnalysis() {
        return lockAnalysis;
    }

    public StackDiffResult getStackDiffResult() {
        return stackDiffResult;
    }

    public List<GcSamplePoint> getGcSamples() {
        return gcSamples;
    }

    public GcAnalysisSummary getGcSummary() {
        return gcSummary;
    }

    public NetworkAnalysisResult getNetworkResult() {
        return networkResult;
    }

    public HeapHistogramSnapshot getHeapSnapshot() {
        return heapSnapshot;
    }

    public HeapDiffResult getHeapDiffResult() {
        return heapDiffResult;
    }

    public HostCapacityTuningReport getHostTuningReport() {
        return hostTuningReport;
    }

    public VmTuningEvaluation getCurrentVmTuning() {
        return currentVmTuning;
    }

    public List<String> getNotes() {
        return notes;
    }
}
