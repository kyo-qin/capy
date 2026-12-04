package com.systool.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 整机宿主机资源与全部已部署 VM 启动参数容量评估总报告模型。
 */
public class HostCapacityTuningReport {

    private final long generatedAtMs;
    private final String hostName;
    private final String environmentInfo;
    private final HostResourceSnapshot hostResource;
    private final int vmCount;
    private final long jvmMemoryBudgetKb;
    private final long totalActualRssKb;
    private final long totalEffectiveXmxKb;
    private final long totalEstimatedOffHeapKb;
    private final long totalCommittedMemKb;
    private final double memoryOversubscribePct;
    private final List<VmParamAdviceItem> hostLevelAdvices;
    private final List<VmTuningEvaluation> vmEvaluations;

    public HostCapacityTuningReport(
            long generatedAtMs,
            String hostName,
            String environmentInfo,
            HostResourceSnapshot hostResource,
            int vmCount,
            long jvmMemoryBudgetKb,
            long totalActualRssKb,
            long totalEffectiveXmxKb,
            long totalEstimatedOffHeapKb,
            long totalCommittedMemKb,
            double memoryOversubscribePct,
            List<VmParamAdviceItem> hostLevelAdvices,
            List<VmTuningEvaluation> vmEvaluations) {
        this.generatedAtMs = generatedAtMs;
        this.hostName = hostName == null ? "" : hostName;
        this.environmentInfo = environmentInfo == null ? "" : environmentInfo;
        this.hostResource = hostResource;
        this.vmCount = vmCount;
        this.jvmMemoryBudgetKb = jvmMemoryBudgetKb;
        this.totalActualRssKb = totalActualRssKb;
        this.totalEffectiveXmxKb = totalEffectiveXmxKb;
        this.totalEstimatedOffHeapKb = totalEstimatedOffHeapKb;
        this.totalCommittedMemKb = totalCommittedMemKb;
        this.memoryOversubscribePct = memoryOversubscribePct;
        this.hostLevelAdvices = hostLevelAdvices == null
                ? Collections.<VmParamAdviceItem>emptyList()
                : Collections.unmodifiableList(new ArrayList<VmParamAdviceItem>(hostLevelAdvices));
        this.vmEvaluations = vmEvaluations == null
                ? Collections.<VmTuningEvaluation>emptyList()
                : Collections.unmodifiableList(new ArrayList<VmTuningEvaluation>(vmEvaluations));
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

    public HostResourceSnapshot getHostResource() {
        return hostResource;
    }

    public int getVmCount() {
        return vmCount;
    }

    public long getJvmMemoryBudgetKb() {
        return jvmMemoryBudgetKb;
    }

    public long getTotalActualRssKb() {
        return totalActualRssKb;
    }

    public long getTotalEffectiveXmxKb() {
        return totalEffectiveXmxKb;
    }

    public long getTotalEstimatedOffHeapKb() {
        return totalEstimatedOffHeapKb;
    }

    public long getTotalCommittedMemKb() {
        return totalCommittedMemKb;
    }

    public double getMemoryOversubscribePct() {
        return memoryOversubscribePct;
    }

    public List<VmParamAdviceItem> getHostLevelAdvices() {
        return hostLevelAdvices;
    }

    public List<VmTuningEvaluation> getVmEvaluations() {
        return vmEvaluations;
    }

    public VmTuningEvaluation findByPid(int pid) {
        for (int i = 0; i < vmEvaluations.size(); i++) {
            VmTuningEvaluation eval = vmEvaluations.get(i);
            if (eval.getProcess() != null && eval.getProcess().getPid() == pid) {
                return eval;
            }
        }
        return null;
    }
}
