package com.capy.ai;

import com.capy.model.DeadlockInfo;
import com.capy.model.DiagnosticReport;
import com.capy.model.GcAnalysisSummary;
import com.capy.model.GcSamplePoint;
import com.capy.model.HostCapacityTuningReport;
import com.capy.model.HostResourceSnapshot;
import com.capy.model.HotMethodItem;
import com.capy.model.HotThreadItem;
import com.capy.model.HotThreadReport;
import com.capy.model.JavaProcessInfo;
import com.capy.model.LockAnalysisResult;
import com.capy.model.LockContentionItem;
import com.capy.model.NetworkAnalysisResult;
import com.capy.model.NetworkEndpointAggregate;
import com.capy.model.NetworkListenAggregate;
import com.capy.model.NetworkStateAggregate;
import com.capy.model.ProcessDeepResource;
import com.capy.model.RiskDiagnosisResult;
import com.capy.model.RiskItem;
import com.capy.model.StackDiffResult;
import com.capy.model.SystemHealthSnapshot;
import com.capy.model.ThreadDiffItem;
import com.capy.model.ThreadDumpSnapshot;
import com.capy.model.ThreadInfo;
import com.capy.model.ThreadPoolSummary;
import com.capy.model.VmParamAdviceItem;
import com.capy.model.VmTuningEvaluation;
import com.capy.util.FormatUtils;
import com.capy.util.OsDetector;
import com.capy.util.SensitiveArgMasker;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * AI 诊断上下文构造器：汇总除堆直方图之外的所有已采集运行态诊断数据并生成结构化 Prompt。
 */
public final class AiDiagnosticContextBuilder {

    private static final int MAX_USER_PROMPT_CHARS = 14000;

    /**
     * Prompt 构建结果专有 DTO。
     */
    public static final class BuiltPrompt {
        private final String promptText;
        private final List<String> collectedDimensions;
        private final int charCount;

        public BuiltPrompt(String promptText, List<String> collectedDimensions) {
            this.promptText = promptText == null ? "" : promptText;
            this.collectedDimensions = collectedDimensions == null
                    ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(collectedDimensions));
            this.charCount = this.promptText.length();
        }

        public String getPromptText() {
            return promptText;
        }

        public List<String> getCollectedDimensions() {
            return collectedDimensions;
        }

        public int getCharCount() {
            return charCount;
        }
    }

    private AiDiagnosticContextBuilder() {
    }

    public static String buildSystemPrompt() {
        return buildDiagnosisSystemPrompt(AiToolMode.DISABLED);
    }

    /**
     * 诊断模式系统提示词（首轮默认仅基于快照作答，追问时按需附带本机工具能力说明）。
     */
    public static String buildDiagnosisSystemPrompt(AiToolMode toolMode) {
        String base = "你是一位资深的 Java / JVM 性能调优与线上故障排查专家。"
                + "请基于工具采集到的目标 JVM 运行态信息，使用简体中文输出结构清晰、适合纯文本终端阅读的诊断报告。\n"
                + "输出要求：\n"
                + "1. 先给出【核心结论与健康评估】，明确当前是否存在紧急故障或瓶颈。\n"
                + "2. 再输出【关键问题与根因分析】，必须结合数据中的具体线程名、方法栈、锁地址、GC 指标、网络端口或 JVM 参数作为证据。\n"
                + "3. 给出【分级优化建议 (P0/P1/P2)】，尽量给出可直接落地的命令、参数或代码排查点。\n"
                + "4. 给出【后续排查指引】；注意本次上下文已按策略排除堆直方图（避免触发额外开销或冗余数据），如怀疑内存泄漏可提示用户在 [9]堆直方图 手动采样验证。\n"
                + "5. 控制篇幅精炼准确，避免空泛套话；对于受限未采集到的维度，请据实说明，不要臆测数据。";
        if (toolMode == null || !toolMode.isToolsEnabled()) {
            return base;
        }
        StringBuilder sb = new StringBuilder(base.length() + 420);
        sb.append(base).append("\n\n");
        appendToolCapabilitySection(sb, toolMode);
        return sb.toString();
    }

    /**
     * 自由多轮对话模式的系统提示词（默认启用只读诊断工具与受控运维审批能力）。
     */
    public static String buildFreeChatSystemPrompt() {
        return buildFreeChatSystemPrompt(AiToolMode.READ_AND_APPROVE_OPS);
    }

    /**
     * 自由多轮对话模式的系统提示词（按需声明可用的本地系统工具）。
     */
    public static String buildFreeChatSystemPrompt(boolean toolsEnabled) {
        return buildFreeChatSystemPrompt(toolsEnabled ? AiToolMode.READ_AND_APPROVE_OPS : AiToolMode.DISABLED);
    }

    /**
     * 自由多轮对话模式的系统提示词（按工具权限档位声明可用工具与审批规则）。
     */
    public static String buildFreeChatSystemPrompt(AiToolMode toolMode) {
        AiToolMode effective = toolMode == null ? AiToolMode.READ_AND_APPROVE_OPS : toolMode;
        StringBuilder sb = new StringBuilder(640);
        sb.append("你是一位资深的 Java / JVM、Linux/macOS 运维与分布式系统排查专家。")
                .append("用户正在纯文本黑屏终端中通过 Capy 工具与你进行多轮技术对话。\n")
                .append("回答要求：\n")
                .append("1. 全程使用简体中文，结论先行、条理清晰、避免冗长寒暄，适合纯文本终端阅读。\n")
                .append("2. 涉及命令、JVM 参数或排查步骤时，直接给出可复制执行的命令与关键指标判断标准。\n")
                .append("3. 对不确定的环境差异请明确提示前提条件，严禁编造不存在的参数或工具输出。\n");
        if (effective.isToolsEnabled()) {
            appendToolCapabilitySection(sb, effective);
        }
        return sb.toString();
    }

    private static void appendToolCapabilitySection(StringBuilder sb, AiToolMode mode) {
        sb.append("\n当前运行环境：").append(OsDetector.describeEnvironment()).append('\n');
        sb.append("已为你开启只读本机工具能力（所有命令均受白名单保护，严禁通过 Shell 管道/重定向执行）：\n")
                .append("- list_java_processes: 列出本机全部 Java 进程 PID 与资源概览\n")
                .append("- get_host_resources: 查看宿主机有效内存、Swap、CPU 核数与负载\n")
                .append("- inspect_jvm_process: 对指定 PID 执行非堆综合排查（线程/锁/GC/网络/参数）\n")
                .append("- run_readonly_cmd: 直接执行单条白名单只读命令（禁止管道、重定向与写参数；macOS 下 top 需带 -l 1，Linux 下 top 需带 -b -n 1）\n");
        if (mode.isOpsApprovalEnabled()) {
            sb.append("同时已开启【受控运维审批】能力，必要时可调用 run_ops_cmd 执行中高危运维或 JVM 深度操作：\n")
                    .append("- run_ops_cmd: 覆盖 JVM 深度诊断(jmap/jcmd/jinfo调参/jstack -F)、进程与服务治理(kill/pkill/systemctl/service/launchctl/docker)、磁盘清理归档(truncate/rm/mv/cp/tar/gzip/zip)、网络探测抓包(curl/wget/tcpdump -c)、系统与权限变更(sysctl -w/chmod/chown/mkdir/touch)。\n")
                    .append("使用规范：优先使用只读工具查证事实；确需变更或深度操作时再调用 run_ops_cmd，并必须在 reason 中清晰写明操作目的与潜在影响。每次执行都会暂停等待用户人工确认；若用户拒绝，请立刻尊重决定，不要重复发起同一指令，改给替代方案或手动步骤。");
        } else {
            sb.append("当用户询问本机系统状态、进程、端口、磁盘、负载或某个 Java 应用情况时，请主动先调用只读工具查证真实数据再作答；若工具被安全策略拒绝，请如实说明不要编造结果。");
        }
    }

    /**
     * 汇总除堆直方图（HeapSnapshot / HeapDiffResult）外的所有诊断信息。
     */
    public static BuiltPrompt buildUserPrompt(DiagnosticReport report) {
        if (report == null) {
            return new BuiltPrompt("未获取到目标 JVM 诊断报告数据。", Collections.<String>emptyList());
        }

        List<String> dims = new ArrayList<String>();
        StringBuilder sb = new StringBuilder(4096);

        sb.append("请诊断以下 Java 应用的运行状态（说明：本次按策略已排除堆直方图与堆 Diff 数据，仅使用其余诊断维度）：\n\n");

        appendProcessAndEnvironment(sb, report, dims);
        appendRiskDiagnosis(sb, report.getRiskDiagnosis(), dims);
        appendJstackAndThreadPools(sb, report.getThreadDump(), dims);
        appendLockAnalysis(sb, report.getLockAnalysis(), dims);
        appendHotThreads(sb, report.getHotThreadReport(), dims);
        appendStackDiff(sb, report.getStackDiffResult(), dims);
        appendGcSection(sb, report.getGcSamples(), report.getGcSummary(), dims);
        appendNetworkSection(sb, report.getNetworkResult(), dims);
        appendHostAndVmTuning(sb, report.getHostTuningReport(), report.getCurrentVmTuning(), dims);

        if (!report.getNotes().isEmpty()) {
            sb.append("## 采集说明与受限备注\n");
            for (int i = 0; i < report.getNotes().size(); i++) {
                sb.append("- ").append(report.getNotes().get(i)).append('\n');
            }
            sb.append('\n');
        }

        String resultText = sb.toString();
        if (resultText.length() > MAX_USER_PROMPT_CHARS) {
            resultText = resultText.substring(0, MAX_USER_PROMPT_CHARS)
                    + "\n\n[注: 上下文已按 " + MAX_USER_PROMPT_CHARS + " 字符上限安全截断]";
        }
        return new BuiltPrompt(resultText, dims);
    }

    private static void appendProcessAndEnvironment(
            StringBuilder sb, DiagnosticReport report, List<String> dims) {
        dims.add("进程与系统资源");
        JavaProcessInfo proc = report.getProcessInfo();
        sb.append("## 1. 目标应用与运行环境\n");
        sb.append("- 主机: ").append(safe(report.getHostName()))
                .append(" | 环境: ").append(safe(report.getEnvironmentInfo()))
                .append(" | 权限模式: ").append(report.isReadOnlyMode() ? "view 只读降级模式" : "完整模式")
                .append('\n');
        sb.append("- 诊断工具链: ").append(safe(report.getJdkLocatorSummary())).append('\n');
        if (proc != null) {
            sb.append("- 应用: ").append(proc.getAppName())
                    .append(" (PID=").append(proc.getPid())
                    .append(", 属主=").append(proc.getOwnerUser().isEmpty() ? "-" : proc.getOwnerUser())
                    .append(", 运行=").append(proc.getElapsedTime()).append(")\n");
            sb.append("- CPU/内存: 实时CPU=").append(FormatUtils.formatPercent(proc.getCpuPercent()))
                    .append(", 均CPU=").append(FormatUtils.formatPercent(proc.getAvgCpuPercent()))
                    .append(", RSS=").append(FormatUtils.formatKb(proc.getRssKb()))
                    .append(", 线程数=").append(proc.getThreadCount() >= 0 ? proc.getThreadCount() : "-")
                    .append('\n');
            sb.append("- JVM 堆与 GC: ").append(proc.getHeapSummary())
                    .append(" | GC=").append(proc.getGcCollector());
            if (!proc.getGcLogPath().isEmpty()) {
                sb.append(" | GC日志=").append(proc.getGcLogPath());
            }
            sb.append('\n');
            sb.append("- 主类/JAR: ").append(proc.getMainClass()).append('\n');
            String cmd = SensitiveArgMasker.maskCommandLine(proc.getCommandLine(), report.isMaskSensitiveArgs());
            if (!cmd.isEmpty()) {
                sb.append("- 启动命令(已脱敏): ").append(truncate(cmd, 800)).append('\n');
            }
        }

        ProcessDeepResource deep = report.getDeepResource();
        if (deep != null) {
            if (!deep.getWorkingDir().isEmpty()) {
                sb.append("- 工作目录: ").append(deep.getWorkingDir()).append('\n');
            }
            if (!deep.getListeningPorts().isEmpty()) {
                sb.append("- 监听端口: ").append(deep.getListeningPorts()).append('\n');
            }
            SystemHealthSnapshot sys = deep.getSystemHealth();
            if (sys != null) {
                sb.append("- 系统健康: Swap=").append(FormatUtils.formatKb(sys.getVmSwapKb()))
                        .append(", FD=").append(sys.getFdUsedCount() >= 0 ? sys.getFdUsedCount() : "受限")
                        .append("/").append(sys.getFdSoftLimit() == -1L ? "unlimited" : sys.getFdSoftLimit())
                        .append(", cgroup内存限额=").append(sys.getCgroupMemoryLimitKb() > 0
                                ? FormatUtils.formatKb(sys.getCgroupMemoryLimitKb()) : "未限制")
                        .append(", HeapDumpOnOOM=").append(sys.isHasHeapDumpOnOom())
                        .append('\n');
                if (!sys.getJvmConfigIssues().isEmpty()) {
                    sb.append("- JVM 配置提醒: ").append(sys.getJvmConfigIssues()).append('\n');
                }
            }
        }
        sb.append('\n');
    }

    private static void appendRiskDiagnosis(
            StringBuilder sb, RiskDiagnosisResult risk, List<String> dims) {
        if (risk == null) {
            return;
        }
        dims.add("风险体检");
        sb.append("## 2. 一键风险体检摘要\n");
        sb.append("- 健康评分: ").append(risk.getHealthScore()).append(" 分 [")
                .append(risk.getHealthLevelLabel()).append("]")
                .append(" (严重=").append(risk.getCriticalCount())
                .append(", 警告=").append(risk.getWarningCount())
                .append(", 提示=").append(risk.getInfoCount())
                .append(", 受限跳过=").append(risk.getSkippedCount()).append(")\n");
        if (!risk.getCheckedDimensions().isEmpty()) {
            sb.append("- 已检维度: ").append(risk.getCheckedDimensions()).append('\n');
        }
        List<RiskItem> items = risk.getItems();
        int limit = Math.min(items.size(), 15);
        for (int i = 0; i < limit; i++) {
            RiskItem item = items.get(i);
            sb.append("  ").append(i + 1).append(". [").append(item.getSeverity().getLabel())
                    .append("][").append(item.getCategory()).append("] ").append(item.getTitle())
                    .append(" | 证据: ").append(item.getEvidence())
                    .append(" | 建议: ").append(item.getSuggestion()).append('\n');
        }
        sb.append('\n');
    }

    private static void appendJstackAndThreadPools(
            StringBuilder sb, ThreadDumpSnapshot dump, List<String> dims) {
        if (dump != null) {
            dims.add("JStack与线程池");
            sb.append("## 3. 线程快照与线程池概况\n");
            sb.append("- 采样来源: ").append(dump.getSourceDescription())
                    .append(" | 总线程=").append(dump.getTotalThreads())
                    .append(" (RUNNABLE=").append(dump.getRunnableCount())
                    .append(", BLOCKED=").append(dump.getBlockedCount())
                    .append(", WAITING=").append(dump.getWaitingCount())
                    .append(", TIMED_WAITING=").append(dump.getTimedWaitingCount())
                    .append(", 死锁组=").append(dump.getDeadlocks().size()).append(")\n");

            List<DeadlockInfo> deadlocks = dump.getDeadlocks();
            for (int i = 0; i < deadlocks.size(); i++) {
                DeadlockInfo dl = deadlocks.get(i);
                sb.append("  [死锁 #").append(dl.getIndex()).append("] 涉及线程: ")
                        .append(dl.getThreadNames()).append(" | 锁: ").append(dl.getLockAddresses()).append('\n');
            }

            List<ThreadPoolSummary> pools = dump.getThreadPools();
            if (!pools.isEmpty()) {
                sb.append("- JStack 线程池分组 (Top ").append(Math.min(pools.size(), 10)).append("):\n");
                for (int i = 0; i < pools.size() && i < 10; i++) {
                    ThreadPoolSummary pool = pools.get(i);
                    sb.append("  * ").append(pool.getPoolPattern())
                            .append(": 总数=").append(pool.getTotalCount())
                            .append(", RUNNABLE=").append(pool.getRunnableCount())
                            .append(", BLOCKED=").append(pool.getBlockedCount())
                            .append(", WAITING=").append(pool.getWaitingCount())
                            .append(", TIMED_W=").append(pool.getTimedWaitingCount())
                            .append(", 繁忙度=").append(FormatUtils.formatPercent(pool.getBusyPercent()));
                    if (!pool.getSampleTopFrame().isEmpty()) {
                        sb.append(", 代表栈=").append(pool.getSampleTopFrame());
                    }
                    sb.append('\n');
                }
            }
            sb.append('\n');
        }
    }

    private static void appendLockAnalysis(
            StringBuilder sb, LockAnalysisResult lock, List<String> dims) {
        if (lock == null) {
            return;
        }
        dims.add("锁竞争分析");
        sb.append("## 4. 锁竞争与死锁分析\n");
        sb.append("- 死锁数=").append(lock.getDeadlocks().size())
                .append(", 真实锁竞争项=").append(lock.getContentions().size())
                .append(", 阻塞线程总数=").append(lock.getTotalBlockedThreads())
                .append(", 空闲条件等待组=").append(lock.getConditionWaits().size()).append('\n');

        List<LockContentionItem> contentions = lock.getContentions();
        for (int i = 0; i < contentions.size() && i < 8; i++) {
            LockContentionItem item = contentions.get(i);
            sb.append("  ").append(i + 1).append(". 锁=").append(item.getLockClassName())
                    .append("@").append(item.getLockAddress())
                    .append(" | 等待线程数=").append(item.getWaitingCount())
                    .append(item.isDeadlockInvolved() ? " [涉及死锁]" : "")
                    .append('\n');
            if (item.getOwnerThread() != null) {
                ThreadInfo owner = item.getOwnerThread();
                sb.append("     持有者: \"").append(owner.getName()).append("\" [").append(owner.getState()).append("]");
                appendTopFrames(sb, owner.getStackFrames(), 4);
                sb.append('\n');
            }
            if (!item.getWaitingThreads().isEmpty()) {
                ThreadInfo waiter = item.getWaitingThreads().get(0);
                sb.append("     代表等待线程: \"").append(waiter.getName()).append("\" [").append(waiter.getState()).append("]");
                appendTopFrames(sb, waiter.getStackFrames(), 3);
                sb.append('\n');
            }
        }
        if (!lock.getSuggestions().isEmpty()) {
            sb.append("- 锁分析初步建议: ").append(lock.getSuggestions()).append('\n');
        }
        sb.append('\n');
    }

    private static void appendHotThreads(
            StringBuilder sb, HotThreadReport hot, List<String> dims) {
        if (hot == null) {
            return;
        }
        dims.add("CPU热点");
        sb.append("## 5. CPU 热点线程与热点方法\n");
        sb.append("- 采样来源: ").append(hot.getSourceDescription())
                .append(" | 窗口=").append(hot.getSampleWindowMs()).append("ms")
                .append(hot.isOsOnlyMode() ? " [OS降级模式]" : "").append('\n');
        if (!hot.getNote().isEmpty()) {
            sb.append("- 说明: ").append(hot.getNote()).append('\n');
        }

        List<HotThreadItem> threads = hot.getHotThreads();
        for (int i = 0; i < threads.size() && i < 8; i++) {
            HotThreadItem item = threads.get(i);
            sb.append("  ").append(i + 1).append(". \"").append(item.getThreadName()).append("\"")
                    .append(" nid=").append(item.getNidHex())
                    .append(" CPU=").append(FormatUtils.formatPercent(item.getCpuPercent()))
                    .append(" delta=").append(item.getCpuDeltaMs()).append("ms")
                    .append(" 状态=").append(item.getState());
            if (item.getThreadInfo() != null) {
                appendTopFrames(sb, item.getThreadInfo().getStackFrames(), 6);
            }
            sb.append('\n');
        }

        List<HotMethodItem> methods = hot.getHotMethods();
        if (!methods.isEmpty()) {
            sb.append("- 热点方法 Top ").append(Math.min(methods.size(), 8)).append(":\n");
            for (int i = 0; i < methods.size() && i < 8; i++) {
                HotMethodItem m = methods.get(i);
                sb.append("  * ").append(m.getMethodSignature())
                        .append(" (命中=").append(m.getHitCount())
                        .append(", 占比=").append(FormatUtils.formatPercent(m.getPercentage()))
                        .append(", 线程数=").append(m.getThreadCount()).append(")\n");
            }
        }
        if (threads.isEmpty() && !hot.getOsThreadOverview().isEmpty()) {
            sb.append("- OS 线程概览:\n");
            for (int i = 0; i < hot.getOsThreadOverview().size() && i < 8; i++) {
                sb.append("  * ").append(hot.getOsThreadOverview().get(i)).append('\n');
            }
        }
        sb.append('\n');
    }

    private static void appendStackDiff(
            StringBuilder sb, StackDiffResult diff, List<String> dims) {
        if (diff == null) {
            return;
        }
        dims.add("多帧堆栈对比");
        sb.append("## 6. 多帧堆栈对比\n");
        sb.append("- 对比帧数=").append(diff.getSnapshots().size())
                .append(", 持续RUNNABLE卡死=").append(diff.getStuckRunnableCount())
                .append(", 持续BLOCKED=").append(diff.getStuckBlockedCount())
                .append(", 状态切换=").append(diff.getStateChangedCount())
                .append(", 新增线程=").append(diff.getNewThreadCount())
                .append(", 退出线程=").append(diff.getExitedThreadCount()).append('\n');

        List<ThreadDiffItem> items = diff.getItems();
        int printed = 0;
        for (int i = 0; i < items.size() && printed < 8; i++) {
            ThreadDiffItem item = items.get(i);
            if (item.getCategory() == ThreadDiffItem.ChangeCategory.STUCK_RUNNABLE
                    || item.getCategory() == ThreadDiffItem.ChangeCategory.STUCK_BLOCKED
                    || item.getCategory() == ThreadDiffItem.ChangeCategory.STATE_CHANGED) {
                sb.append("  * [").append(item.getCategory().getLabel()).append("] \"")
                        .append(item.getThreadName()).append("\" ")
                        .append(item.getSummary())
                        .append(" | 最新栈=").append(item.getLatestFrame()).append('\n');
                printed++;
            }
        }
        if (!diff.getSuggestions().isEmpty()) {
            sb.append("- 对比建议: ").append(diff.getSuggestions()).append('\n');
        }
        sb.append('\n');
    }

    private static void appendGcSection(
            StringBuilder sb, List<GcSamplePoint> gcPoints, GcAnalysisSummary gcSummary, List<String> dims) {
        if ((gcPoints == null || gcPoints.isEmpty()) && gcSummary == null) {
            return;
        }
        dims.add("GC采样");
        sb.append("## 7. GC 采样与停顿特征\n");
        if (gcSummary != null) {
            sb.append("- 来源: ").append(gcSummary.getSourceDescription())
                    .append(" | 样本数=").append(gcSummary.getSampleCount())
                    .append(" | 估算吞吐=").append(FormatUtils.formatPercent(gcSummary.getThroughputPercent()))
                    .append(" | 平均YGC=").append(FormatUtils.formatDouble(gcSummary.getAvgYgcMs(), 1)).append("ms")
                    .append(" | 平均FGC=").append(FormatUtils.formatDouble(gcSummary.getAvgFgcMs(), 1)).append("ms")
                    .append(" | 最大停顿=").append(FormatUtils.formatDouble(gcSummary.getMaxPauseMs(), 1)).append("ms")
                    .append(" | 老年代单调上涨=").append(gcSummary.isOldMonotonicRising()).append('\n');
            if (!gcSummary.getAlerts().isEmpty()) {
                sb.append("- GC 告警: ").append(gcSummary.getAlerts()).append('\n');
            }
        }
        if (gcPoints != null && !gcPoints.isEmpty()) {
            GcSamplePoint latest = gcPoints.get(gcPoints.size() - 1);
            sb.append("- 最新采样点: Eden=").append(FormatUtils.formatPercent(latest.getEdenPct()))
                    .append(", Old=").append(FormatUtils.formatPercent(latest.getOldPct()))
                    .append(", Metaspace=").append(FormatUtils.formatPercent(latest.getMetaspacePct()))
                    .append(", YGC=").append(latest.getYgcCount())
                    .append(", YGCT=").append(FormatUtils.formatDouble(latest.getYgcTimeSec(), 3)).append("s")
                    .append(", FGC=").append(latest.getFgcCount())
                    .append(", FGCT=").append(FormatUtils.formatDouble(latest.getFgcTimeSec(), 3)).append("s\n");
        }
        sb.append('\n');
    }

    private static void appendNetworkSection(
            StringBuilder sb, NetworkAnalysisResult net, List<String> dims) {
        if (net == null) {
            return;
        }
        dims.add("网络聚合");
        sb.append("## 8. 网络连接聚合\n");
        sb.append("- 来源: ").append(net.getSourceDescription())
                .append(net.isDegradedMode() ? " [受限降级]" : "")
                .append(" | 总连接=").append(net.getTotalRawCount())
                .append(" | 监听端口数=").append(net.getListenPortCount()).append('\n');

        if (!net.getStateAggregates().isEmpty()) {
            sb.append("- 连接状态分布: ");
            for (int i = 0; i < net.getStateAggregates().size(); i++) {
                NetworkStateAggregate st = net.getStateAggregates().get(i);
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append(st.getState()).append("=").append(st.getCount())
                        .append("(").append(FormatUtils.formatPercent(st.getPercentage())).append(")");
            }
            sb.append('\n');
        }

        List<NetworkEndpointAggregate> endpoints = net.getEndpointAggregates();
        if (!endpoints.isEmpty()) {
            sb.append("- Top 下游端点:\n");
            for (int i = 0; i < endpoints.size() && i < 8; i++) {
                NetworkEndpointAggregate ep = endpoints.get(i);
                sb.append("  * ").append(ep.getEndpoint())
                        .append(" [").append(ep.getProtocol()).append("]")
                        .append(" total=").append(ep.getTotalCount())
                        .append(", ESTAB=").append(ep.getEstablishedCount())
                        .append(", CLOSE_WAIT=").append(ep.getCloseWaitCount())
                        .append(", TIME_WAIT=").append(ep.getTimeWaitCount()).append('\n');
            }
        }

        List<NetworkListenAggregate> listens = net.getListenAggregates();
        if (!listens.isEmpty()) {
            sb.append("- 本地监听端口:\n");
            for (int i = 0; i < listens.size() && i < 8; i++) {
                NetworkListenAggregate la = listens.get(i);
                sb.append("  * ").append(la.getLocalAddress()).append(':').append(la.getLocalPort())
                        .append(" (入站=").append(la.getInboundTotalCount())
                        .append(", ESTAB=").append(la.getInboundEstablishedCount())
                        .append(", CLOSE_WAIT=").append(la.getInboundCloseWaitCount()).append(")\n");
            }
        }
        if (!net.getAlerts().isEmpty()) {
            sb.append("- 网络告警: ").append(net.getAlerts()).append('\n');
        }
        sb.append('\n');
    }

    private static void appendHostAndVmTuning(
            StringBuilder sb, HostCapacityTuningReport hostTuning, VmTuningEvaluation vmEval, List<String> dims) {
        if (hostTuning == null && vmEval == null) {
            return;
        }
        dims.add("容量与参数调优");
        sb.append("## 9. 宿主机容量与 VM 参数评估\n");
        if (hostTuning != null) {
            HostResourceSnapshot host = hostTuning.getHostResource();
            if (host != null) {
                sb.append("- 宿主机资源: 有效内存=").append(FormatUtils.formatKb(host.getEffectiveMemLimitKb()))
                        .append(", 可用=").append(FormatUtils.formatKb(host.getAvailableMemKb()))
                        .append(", CPU=").append(host.getEffectiveCpuCores()).append("核")
                        .append(", Load1m=").append(FormatUtils.formatDouble(host.getLoadAverage1m(), 2)).append('\n');
            }
            sb.append("- 整机负载: 本机Java VM数=").append(hostTuning.getVmCount())
                    .append(", 实际RSS合计=").append(FormatUtils.formatKb(hostTuning.getTotalActualRssKb()))
                    .append(", 承诺内存占比=").append(FormatUtils.formatPercent(hostTuning.getMemoryOversubscribePct()))
                    .append('\n');
            if (!hostTuning.getHostLevelAdvices().isEmpty()) {
                for (int i = 0; i < hostTuning.getHostLevelAdvices().size() && i < 4; i++) {
                    VmParamAdviceItem item = hostTuning.getHostLevelAdvices().get(i);
                    sb.append("  * [整机][").append(item.getCategory()).append("] ")
                            .append(item.getReason()).append(" (当前=").append(item.getCurrentSetting())
                            .append(" -> 建议=").append(item.getRecommendedSetting()).append(")\n");
                }
            }
        }
        if (vmEval != null) {
            sb.append("- 当前 VM 评估结论: ").append(vmEval.getHealthLabel())
                    .append(" | 推荐参数: ").append(vmEval.getRecommendedJvmArgs()).append('\n');
            for (int i = 0; i < vmEval.getAdvices().size() && i < 6; i++) {
                VmParamAdviceItem item = vmEval.getAdvices().get(i);
                sb.append("  * [").append(item.getSeverity().getLabel()).append("][")
                        .append(item.getCategory()).append("] ").append(item.getReason())
                        .append(" (当前=").append(item.getCurrentSetting())
                        .append(" -> 建议=").append(item.getRecommendedSetting()).append(")\n");
            }
        }
        sb.append('\n');
    }

    private static void appendTopFrames(StringBuilder sb, List<String> frames, int maxFrames) {
        if (frames == null || frames.isEmpty()) {
            return;
        }
        sb.append(" -> 栈顶:");
        for (int i = 0; i < frames.size() && i < maxFrames; i++) {
            sb.append(" | ").append(frames.get(i));
        }
    }

    private static String safe(String s) {
        return s == null || s.isEmpty() ? "-" : s;
    }

    private static String truncate(String s, int maxLen) {
        if (s == null || s.length() <= maxLen) {
            return s == null ? "" : s;
        }
        return s.substring(0, maxLen) + "...(已截断)";
    }
}
