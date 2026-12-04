package com.systool.report;

import com.systool.model.DiagnosticReport;
import com.systool.model.GcAnalysisSummary;
import com.systool.model.GcSamplePoint;
import com.systool.model.HostCapacityTuningReport;
import com.systool.model.HostResourceSnapshot;
import com.systool.model.JavaProcessInfo;
import com.systool.model.NetworkAnalysisResult;
import com.systool.model.RiskDiagnosisResult;
import com.systool.model.RiskItem;
import com.systool.model.ThreadDumpSnapshot;
import com.systool.model.VmParamAdviceItem;
import com.systool.model.VmTuningEvaluation;
import com.systool.parser.VmTuningAnalyzer;
import com.systool.util.FormatUtils;

import java.io.File;
import java.io.PrintStream;
import java.util.List;

/**
 * 终端屏幕 VM 巡检输出器（用于 --inspect / --inspect-all 在屏幕清晰打印风险点与巡检摘要）。
 */
public final class ConsoleInspectionPrinter {

    private ConsoleInspectionPrinter() {
    }

    public static void printSingleReport(PrintStream out, DiagnosticReport report, File htmlFile) {
        JavaProcessInfo proc = report.getProcessInfo();
        RiskDiagnosisResult risk = report.getRiskDiagnosis();

        out.println("================================================================================");
        out.println("SysTool VM 巡检报告 | " + FormatUtils.formatTimestamp(report.getGeneratedAtMs()));
        out.println("--------------------------------------------------------------------------------");
        out.println("运行环境 : " + report.getEnvironmentInfo() + " | 主机: " + report.getHostName());
        out.println("权限模式 : " + (report.isReadOnlyMode() ? "view 只读降级模式" : "完整诊断模式")
                + " | 参数脱敏: " + (report.isMaskSensitiveArgs() ? "开启" : "关闭"));
        if (proc != null) {
            out.println("目标应用 : " + proc.getAppName() + " (PID=" + proc.getPid()
                    + ", 属主=" + (proc.getOwnerUser().isEmpty() ? "-" : proc.getOwnerUser()) + ")");
            out.println("资源概览 : 实时CPU=" + FormatUtils.formatPercent(proc.getCpuPercent())
                    + " | 均CPU=" + FormatUtils.formatPercent(proc.getAvgCpuPercent())
                    + " | RSS=" + FormatUtils.formatKb(proc.getRssKb())
                    + " | 线程数=" + (proc.getThreadCount() >= 0 ? proc.getThreadCount() : "-")
                    + " | 堆配置=" + proc.getHeapSummary()
                    + " | GC=" + proc.getGcCollector());
        }

        if (risk != null) {
            out.println("巡检评估 : " + risk.getHealthScore() + " 分 [" + risk.getHealthLevelLabel() + "]"
                    + " (严重=" + risk.getCriticalCount()
                    + ", 警告=" + risk.getWarningCount()
                    + ", 提示=" + risk.getInfoCount()
                    + ", 受限跳过=" + risk.getSkippedCount() + ")");
            out.println("已检维度 : " + join(risk.getCheckedDimensions()));
            out.println("--------------------------------------------------------------------------------");
            if (risk.getItems().isEmpty()) {
                out.println("[OK] 所有已检维度均未发现风险项。");
            } else {
                out.println("发现风险与巡检明细 (" + risk.getItems().size() + " 条):");
                for (int i = 0; i < risk.getItems().size(); i++) {
                    RiskItem item = risk.getItems().get(i);
                    out.println("  " + (i + 1) + ". [" + item.getSeverity().getLabel() + "]["
                            + item.getCategory() + "] " + item.getTitle());
                    out.println("     证据: " + item.getEvidence());
                    out.println("     建议: " + item.getSuggestion());
                }
            }
        }

        out.println("--------------------------------------------------------------------------------");
        ThreadDumpSnapshot dump = report.getThreadDump();
        if (dump != null) {
            out.println("JStack   : 总线程=" + dump.getTotalThreads()
                    + " (RUNNABLE=" + dump.getRunnableCount()
                    + ", BLOCKED=" + dump.getBlockedCount()
                    + ", WAITING=" + dump.getWaitingCount()
                    + ", TIMED_W=" + dump.getTimedWaitingCount()
                    + ", 死锁=" + dump.getDeadlocks().size() + ")");
        }
        List<GcSamplePoint> gcPoints = report.getGcSamples();
        GcAnalysisSummary gcSum = report.getGcSummary();
        if (gcPoints != null && !gcPoints.isEmpty()) {
            GcSamplePoint latest = gcPoints.get(gcPoints.size() - 1);
            out.println("GC 状态  : Old/Heap=" + FormatUtils.formatPercent(latest.getOldPct())
                    + " | Metaspace=" + FormatUtils.formatPercent(latest.getMetaspacePct())
                    + " | YGC=" + latest.getYgcCount()
                    + " | FGC=" + latest.getFgcCount()
                    + (gcSum != null ? " [" + gcSum.getSourceDescription() + "]" : ""));
        }
        NetworkAnalysisResult net = report.getNetworkResult();
        if (net != null) {
            out.println("网络聚合 : 总连接=" + net.getTotalRawCount()
                    + " | 监听端口=" + net.getListenPortCount()
                    + " | ESTABLISHED=" + net.getCountByState("ESTABLISHED")
                    + " | CLOSE_WAIT=" + net.getCountByState("CLOSE_WAIT")
                    + " [" + net.getSourceDescription() + "]");
        }
        HostCapacityTuningReport hostTuning = report.getHostTuningReport();
        VmTuningEvaluation vmEval = report.getCurrentVmTuning();
        if (hostTuning != null) {
            HostResourceSnapshot host = hostTuning.getHostResource();
            out.println("整机容量 : 有效内存=" + (host == null ? "-" : FormatUtils.formatKb(host.getEffectiveMemLimitKb()))
                    + " | CPU=" + (host == null ? 0 : host.getEffectiveCpuCores()) + "核"
                    + " | 本机VM数量=" + hostTuning.getVmCount()
                    + " | 整机承诺内存占比=" + FormatUtils.formatPercent(hostTuning.getMemoryOversubscribePct()));
        }
        if (vmEval != null) {
            out.println("推荐参数 : " + vmEval.getRecommendedJvmArgs());
        }
        if (htmlFile != null) {
            out.println("HTML报告 : " + htmlFile.getAbsolutePath());
        }
        out.println("================================================================================");
    }

    public static void printHostTuningReport(
            PrintStream out,
            HostCapacityTuningReport report,
            File htmlFile) {
        HostResourceSnapshot host = report.getHostResource();
        out.println("================================================================================");
        out.println("SysTool 宿主机资源与多 VM 启动参数合理性调优报告 | " + FormatUtils.formatTimestamp(report.getGeneratedAtMs()));
        out.println("--------------------------------------------------------------------------------");
        out.println("运行环境 : " + report.getEnvironmentInfo() + " | 主机: " + report.getHostName());
        if (host != null) {
            out.println("宿主机资源: 物理/有效内存=" + FormatUtils.formatKb(host.getEffectiveMemLimitKb())
                    + " | 当前可用=" + FormatUtils.formatKb(host.getAvailableMemKb())
                    + " | Swap=" + FormatUtils.formatKb(host.getUsedSwapKb()) + "/" + FormatUtils.formatKb(host.getTotalSwapKb())
                    + " | CPU=" + host.getEffectiveCpuCores() + "核"
                    + " | Load1m=" + FormatUtils.formatDouble(host.getLoadAverage1m(), 2));
        }
        out.println("整机预算 : 已部署Java VM=" + report.getVmCount() + "个"
                + " | JVM安全总预算=" + FormatUtils.formatKb(report.getJvmMemoryBudgetKb())
                + " | 实际RSS合计=" + FormatUtils.formatKb(report.getTotalActualRssKb()));
        out.println("超卖评估 : 有效Xmx合计=" + FormatUtils.formatKb(report.getTotalEffectiveXmxKb())
                + " + 估算堆外=" + FormatUtils.formatKb(report.getTotalEstimatedOffHeapKb())
                + " = " + FormatUtils.formatKb(report.getTotalCommittedMemKb())
                + " (占有效内存 " + FormatUtils.formatPercent(report.getMemoryOversubscribePct()) + ")");

        if (!report.getHostLevelAdvices().isEmpty()) {
            out.println("--------------------------------------------------------------------------------");
            out.println("整机级容量风险与建议:");
            for (int i = 0; i < report.getHostLevelAdvices().size(); i++) {
                VmParamAdviceItem a = report.getHostLevelAdvices().get(i);
                out.println("  [" + a.getSeverity().getLabel() + "][" + a.getCategory() + "] " + a.getReason());
                out.println("     当前: " + a.getCurrentSetting() + "  ->  建议: " + a.getRecommendedSetting());
            }
        }

        out.println("--------------------------------------------------------------------------------");
        out.printf("%-8s %-20s %-14s %-10s %-10s %-12s %s%n",
                "PID", "应用名", "当前堆/GC", "Meta上限", "实际RSS", "评估结论", "推荐堆/Meta/GC");
        for (int i = 0; i < report.getVmEvaluations().size(); i++) {
            VmTuningEvaluation ev = report.getVmEvaluations().get(i);
            JavaProcessInfo p = ev.getProcess();
            out.printf("%-8d %-20s %-14s %-10s %-10s %-12s %s%n",
                    p.getPid(),
                    truncate(p.getAppName(), 18),
                    truncate(p.getHeapSummary() + "|" + ev.getGcCollector(), 13),
                    ev.getMaxMetaspaceKb() > 0 ? FormatUtils.formatKb(ev.getMaxMetaspaceKb()) : "未限",
                    FormatUtils.formatKb(p.getRssKb()),
                    ev.getHealthLabel(),
                    "-Xmx" + VmTuningAnalyzer.formatJvmFlagSize(ev.getRecommendedXmxKb())
                            + " Meta:" + VmTuningAnalyzer.formatJvmFlagSize(ev.getRecommendedMaxMetaKb())
                            + " " + ev.getRecommendedGc());
        }

        for (int i = 0; i < report.getVmEvaluations().size(); i++) {
            VmTuningEvaluation ev = report.getVmEvaluations().get(i);
            JavaProcessInfo p = ev.getProcess();
            out.println("--------------------------------------------------------------------------------");
            out.println("VM #" + (i + 1) + " [" + p.getAppName() + " PID=" + p.getPid() + "] 评估: " + ev.getHealthLabel());
            if (ev.getAdvices().isEmpty()) {
                out.println("  [合理] 启动参数结合宿主机资源与混部数量评估通过。");
            } else {
                for (int j = 0; j < ev.getAdvices().size(); j++) {
                    VmParamAdviceItem a = ev.getAdvices().get(j);
                    out.println("  - [" + a.getSeverity().getLabel() + "][" + a.getCategory() + "] " + a.getReason());
                    out.println("    当前: " + a.getCurrentSetting() + "  ->  建议: " + a.getRecommendedSetting());
                }
            }
            out.println("  推荐启动参数: " + ev.getRecommendedJvmArgs());
        }

        if (htmlFile != null) {
            out.println("--------------------------------------------------------------------------------");
            out.println("HTML调优报告: " + htmlFile.getAbsolutePath());
        }
        out.println("================================================================================");
    }

    public static void printInspectAllSummary(
            PrintStream out,
            List<DiagnosticReport> reports,
            List<File> htmlFiles) {
        out.println();
        out.println("==================== 整机 Java 应用 VM 一键巡检汇总 (" + reports.size() + " 个应用) ====================");
        if (!reports.isEmpty() && reports.get(0).getHostTuningReport() != null) {
            HostCapacityTuningReport ht = reports.get(0).getHostTuningReport();
            HostResourceSnapshot host = ht.getHostResource();
            out.println("宿主机容量: 有效内存=" + (host == null ? "-" : FormatUtils.formatKb(host.getEffectiveMemLimitKb()))
                    + " | CPU=" + (host == null ? 0 : host.getEffectiveCpuCores()) + "核"
                    + " | 总VM数=" + ht.getVmCount()
                    + " | 承诺内存=" + FormatUtils.formatKb(ht.getTotalCommittedMemKb())
                    + " (" + FormatUtils.formatPercent(ht.getMemoryOversubscribePct()) + ")");
        }
        out.printf("%-8s %-24s %-8s %-6s %-6s %-6s %-6s %s%n",
                "PID", "应用名称", "评分", "严重", "警告", "跳过", "权限", "HTML报告路径");
        for (int i = 0; i < reports.size(); i++) {
            DiagnosticReport r = reports.get(i);
            JavaProcessInfo p = r.getProcessInfo();
            RiskDiagnosisResult risk = r.getRiskDiagnosis();
            File f = i < htmlFiles.size() ? htmlFiles.get(i) : null;
            out.printf("%-8d %-24s %-8s %-6d %-6d %-6d %-6s %s%n",
                    p == null ? 0 : p.getPid(),
                    truncate(p == null ? "-" : p.getAppName(), 22),
                    risk == null ? "-" : (risk.getHealthScore() + "分"),
                    risk == null ? 0 : risk.getCriticalCount(),
                    risk == null ? 0 : risk.getWarningCount(),
                    risk == null ? 0 : risk.getSkippedCount(),
                    r.isReadOnlyMode() ? "只读" : "完整",
                    f == null ? "-" : f.getAbsolutePath());
        }
        out.println("================================================================================");
    }

    private static String join(List<String> list) {
        if (list == null || list.isEmpty()) {
            return "-";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) {
                sb.append("、");
            }
            sb.append(list.get(i));
        }
        return sb.toString();
    }

    private static String truncate(String s, int maxLen) {
        if (s == null) {
            return "";
        }
        return s.length() <= maxLen ? s : s.substring(0, maxLen - 1) + "~";
    }
}
