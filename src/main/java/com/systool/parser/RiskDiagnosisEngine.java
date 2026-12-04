package com.systool.parser;

import com.systool.model.GcAnalysisSummary;
import com.systool.model.GcSamplePoint;
import com.systool.model.HostCapacityTuningReport;
import com.systool.model.HotThreadItem;
import com.systool.model.HotThreadReport;
import com.systool.model.JavaProcessInfo;
import com.systool.model.LockAnalysisResult;
import com.systool.model.LockContentionItem;
import com.systool.model.NetworkAnalysisResult;
import com.systool.model.RiskDiagnosisResult;
import com.systool.model.RiskItem;
import com.systool.model.StackDiffResult;
import com.systool.model.SystemHealthSnapshot;
import com.systool.model.ThreadDumpSnapshot;
import com.systool.model.ThreadPoolSummary;
import com.systool.model.VmParamAdviceItem;
import com.systool.model.VmTuningEvaluation;
import com.systool.util.FormatUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 一键 VM 巡检与风险点综合诊断引擎（纯函数分析，完整模式与 view 只读降级模式均可用）。
 */
public final class RiskDiagnosisEngine {

    private RiskDiagnosisEngine() {
    }

    public static RiskDiagnosisResult evaluate(
            long startTimeMs,
            long endTimeMs,
            boolean readOnlyMode,
            JavaProcessInfo proc,
            SystemHealthSnapshot sysHealth,
            ThreadDumpSnapshot threadDump,
            LockAnalysisResult lockAnalysis,
            HotThreadReport hotThreads,
            StackDiffResult stackDiff,
            List<GcSamplePoint> gcSamples,
            GcAnalysisSummary gcSummary,
            NetworkAnalysisResult networkResult) {
        return evaluate(
                startTimeMs, endTimeMs, readOnlyMode, proc, sysHealth,
                threadDump, lockAnalysis, hotThreads, stackDiff,
                gcSamples, gcSummary, networkResult, null, null);
    }

    public static RiskDiagnosisResult evaluate(
            long startTimeMs,
            long endTimeMs,
            boolean readOnlyMode,
            JavaProcessInfo proc,
            SystemHealthSnapshot sysHealth,
            ThreadDumpSnapshot threadDump,
            LockAnalysisResult lockAnalysis,
            HotThreadReport hotThreads,
            StackDiffResult stackDiff,
            List<GcSamplePoint> gcSamples,
            GcAnalysisSummary gcSummary,
            NetworkAnalysisResult networkResult,
            HostCapacityTuningReport hostTuning,
            VmTuningEvaluation currentVmTuning) {

        List<RiskItem> items = new ArrayList<RiskItem>();
        List<String> checkedDimensions = new ArrayList<String>();

        evaluateProcessAndSystem(proc, sysHealth, items, checkedDimensions);
        evaluateHostAndVmTuning(hostTuning, currentVmTuning, items, checkedDimensions);
        evaluateHotThreads(readOnlyMode, hotThreads, items, checkedDimensions);
        evaluateGcAndMemory(readOnlyMode, proc, gcSamples, gcSummary, items, checkedDimensions);
        evaluateThreadsAndLocks(readOnlyMode, proc, threadDump, lockAnalysis, stackDiff, items, checkedDimensions);
        evaluateNetwork(readOnlyMode, networkResult, items, checkedDimensions);

        Collections.sort(items, new Comparator<RiskItem>() {
            @Override
            public int compare(RiskItem a, RiskItem b) {
                return Integer.compare(a.getSeverity().getOrder(), b.getSeverity().getOrder());
            }
        });

        int critical = 0;
        int warning = 0;
        int info = 0;
        int skipped = 0;
        for (int i = 0; i < items.size(); i++) {
            RiskItem.Severity s = items.get(i).getSeverity();
            if (s == RiskItem.Severity.CRITICAL) {
                critical++;
            } else if (s == RiskItem.Severity.WARNING) {
                warning++;
            } else if (s == RiskItem.Severity.INFO) {
                info++;
            } else {
                skipped++;
            }
        }

        int score = 100 - critical * 25 - warning * 10 - info * 2;
        if (score < 0) {
            score = 0;
        }

        return new RiskDiagnosisResult(
                endTimeMs,
                Math.max(0L, endTimeMs - startTimeMs),
                readOnlyMode,
                critical,
                warning,
                info,
                skipped,
                score,
                items,
                checkedDimensions);
    }

    private static void evaluateProcessAndSystem(
            JavaProcessInfo proc,
            SystemHealthSnapshot sys,
            List<RiskItem> items,
            List<String> dims) {
        if (proc == null) {
            return;
        }
        dims.add("进程资源与JVM配置");

        if (proc.getCpuPercent() >= 150.0) {
            items.add(new RiskItem(
                    RiskItem.Severity.CRITICAL,
                    "进程资源",
                    "进程 CPU 占用持续飙高",
                    "当前 CPU=" + FormatUtils.formatPercent(proc.getCpuPercent()),
                    "请切换到 [4] CPU热点 页定位具体高耗 CPU 线程",
                    3));
        } else if (proc.getCpuPercent() >= 80.0) {
            items.add(new RiskItem(
                    RiskItem.Severity.WARNING,
                    "进程资源",
                    "进程 CPU 占用偏高",
                    "当前 CPU=" + FormatUtils.formatPercent(proc.getCpuPercent()),
                    "关注 [4] CPU热点 线程是否处于正常业务高峰或死循环",
                    3));
        }

        if (proc.getThreadCount() >= 1500) {
            items.add(new RiskItem(
                    RiskItem.Severity.CRITICAL,
                    "进程资源",
                    "JVM 总线程数过多，存在线程泄漏或压垮调度器风险",
                    "当前线程数=" + proc.getThreadCount(),
                    "在 [3] JStack解析 中按 `v` 查看线程池健康画像定位无界创建来源",
                    2));
        } else if (proc.getThreadCount() >= 500) {
            items.add(new RiskItem(
                    RiskItem.Severity.WARNING,
                    "进程资源",
                    "JVM 线程数较多",
                    "当前线程数=" + proc.getThreadCount(),
                    "核查线程池最大线程配置是否合理",
                    2));
        }

        if (sys == null) {
            return;
        }
        dims.add("OS与容器资源体检");

        if (sys.getVmSwapKb() >= 100 * 1024L) {
            items.add(new RiskItem(
                    RiskItem.Severity.CRITICAL,
                    "OS/容器资源",
                    "JVM 进程已大量使用 Swap 内存",
                    "VmSwap=" + FormatUtils.formatKb(sys.getVmSwapKb()),
                    "Swap 会导致 STW GC 耗时成倍放大，建议调整 vm.swappiness=0 或扩充物理内存",
                    0));
        } else if (sys.getVmSwapKb() > 0) {
            items.add(new RiskItem(
                    RiskItem.Severity.WARNING,
                    "OS/容器资源",
                    "JVM 进程已发生 Swap 换出",
                    "VmSwap=" + FormatUtils.formatKb(sys.getVmSwapKb()),
                    "关注物理内存水位与宿主机内存竞争",
                    0));
        }

        if (sys.getFdUsedCount() >= 0 && sys.getFdSoftLimit() > 0) {
            double fdPct = (sys.getFdUsedCount() * 100.0) / sys.getFdSoftLimit();
            if (fdPct >= 90.0) {
                items.add(new RiskItem(
                        RiskItem.Severity.CRITICAL,
                        "OS/容器资源",
                        "文件句柄 (FD) 即将耗尽",
                        "已用 " + sys.getFdUsedCount() + " / 上限 " + sys.getFdSoftLimit()
                                + " (" + FormatUtils.formatPercent(fdPct) + ")",
                        "立即排查 Socket/文件流未关闭，并调大 ulimit -n",
                        7));
            } else if (fdPct >= 80.0) {
                items.add(new RiskItem(
                        RiskItem.Severity.WARNING,
                        "OS/容器资源",
                        "文件句柄 (FD) 使用率偏高",
                        "已用 " + sys.getFdUsedCount() + " / 上限 " + sys.getFdSoftLimit()
                                + " (" + FormatUtils.formatPercent(fdPct) + ")",
                        "建议检查网络连接数和文件句柄增长趋势",
                        7));
            }
        }

        if (sys.getCgroupMemoryLimitKb() > 0 && sys.getConfiguredXmxKb() > 0) {
            double xmxRatio = (sys.getConfiguredXmxKb() * 100.0) / sys.getCgroupMemoryLimitKb();
            if (xmxRatio > 85.0) {
                items.add(new RiskItem(
                        RiskItem.Severity.CRITICAL,
                        "OS/容器资源",
                        "容器内存限额与 -Xmx 过近，存在 OOMKilled 风险",
                        "-Xmx=" + FormatUtils.formatKb(sys.getConfiguredXmxKb())
                                + ", 容器限额=" + FormatUtils.formatKb(sys.getCgroupMemoryLimitKb())
                                + " (占比 " + FormatUtils.formatPercent(xmxRatio) + ")",
                        "堆外内存/Metaspace/线程栈还需空间，建议 -Xmx 不超过容器内存限额的 75%",
                        0));
            }
        }

        if (sys.getOomScore() >= 500) {
            items.add(new RiskItem(
                    RiskItem.Severity.WARNING,
                    "OS/容器资源",
                    "进程 Linux oom_score 偏高",
                    "oom_score=" + sys.getOomScore(),
                    "系统内存紧张时该进程优先级易被 OOM Killer 选中，检查容器与宿主机内存余量",
                    0));
        }

        List<String> cfgIssues = sys.getJvmConfigIssues();
        for (int i = 0; i < cfgIssues.size(); i++) {
            items.add(new RiskItem(
                    RiskItem.Severity.INFO,
                    "JVM配置体检",
                    cfgIssues.get(i),
                    "启动参数分析 (" + proc.getHeapSummary() + ")",
                    "建议在下次发布窗口完善 JVM 生产兜底参数",
                    0));
        }
    }

    private static void evaluateHostAndVmTuning(
            HostCapacityTuningReport hostTuning,
            VmTuningEvaluation vmEval,
            List<RiskItem> items,
            List<String> dims) {
        if (hostTuning == null && vmEval == null) {
            return;
        }
        dims.add("宿主机容量与VM参数调优");
        if (hostTuning != null) {
            List<VmParamAdviceItem> hList = hostTuning.getHostLevelAdvices();
            for (int i = 0; i < hList.size(); i++) {
                VmParamAdviceItem adv = hList.get(i);
                items.add(new RiskItem(
                        adv.getSeverity(),
                        adv.getCategory(),
                        adv.getReason(),
                        "当前: " + adv.getCurrentSetting(),
                        "建议调整: " + adv.getRecommendedSetting(),
                        9));
            }
        }
        if (vmEval != null) {
            List<VmParamAdviceItem> vList = vmEval.getAdvices();
            for (int i = 0; i < vList.size(); i++) {
                VmParamAdviceItem adv = vList.get(i);
                if (adv.getSeverity() == RiskItem.Severity.INFO && "运维兜底".equals(adv.getCategory())) {
                    continue;
                }
                items.add(new RiskItem(
                        adv.getSeverity(),
                        "参数调优/" + adv.getCategory(),
                        adv.getReason(),
                        "当前: " + adv.getCurrentSetting(),
                        "建议改为: " + adv.getRecommendedSetting(),
                        9));
            }
        }
    }

    private static void evaluateHotThreads(
            boolean readOnlyMode,
            HotThreadReport report,
            List<RiskItem> items,
            List<String> dims) {
        if (report == null) {
            items.add(new RiskItem(
                    RiskItem.Severity.SKIPPED,
                    "CPU热点线程",
                    "未获取到 CPU 热点线程数据",
                    readOnlyMode ? "只读降级采集未命中 /proc/task" : "采样失败或无权限",
                    "可切换到 [4] CPU热点 按 r 重新采集",
                    3));
            return;
        }
        dims.add("CPU热点线程(" + (report.isOsOnlyMode() ? "OS只读级" : "堆栈关联") + ")");
        List<HotThreadItem> threads = report.getHotThreads();
        if (threads.isEmpty()) {
            return;
        }
        HotThreadItem top = threads.get(0);
        if (report.isExactCpuAvailable()) {
            if (top.getCpuPercent() >= 90.0) {
                items.add(new RiskItem(
                        RiskItem.Severity.CRITICAL,
                        "CPU热点线程",
                        "存在单核打满的高 CPU 线程",
                        "线程 \"" + top.getThreadName() + "\" (" + top.getNidHex()
                                + ") CPU=" + FormatUtils.formatPercent(top.getCpuPercent()),
                        "检查该线程是否陷入死循环、正则回溯或高频自旋",
                        3));
            } else if (top.getCpuPercent() >= 60.0) {
                items.add(new RiskItem(
                        RiskItem.Severity.WARNING,
                        "CPU热点线程",
                        "存在较高 CPU 占用线程",
                        "线程 \"" + top.getThreadName() + "\" (" + top.getNidHex()
                                + ") CPU=" + FormatUtils.formatPercent(top.getCpuPercent()),
                        "前往 [4] CPU热点 查看热点线程堆栈与热门方法",
                        3));
            }
        } else if (top.getTotalSampleRounds() >= 2 && top.getActiveSampleHits() >= top.getTotalSampleRounds()) {
            items.add(new RiskItem(
                    RiskItem.Severity.WARNING,
                    "CPU热点线程",
                    "多轮采样持续活跃线程",
                    "线程 \"" + top.getThreadName() + "\" 连续 " + top.getActiveSampleHits()
                            + "/" + top.getTotalSampleRounds() + " 轮处于非空闲 RUNNABLE",
                    "前往 [4] CPU热点 核查该方法栈是否耗时过长",
                    3));
        }
    }

    private static void evaluateGcAndMemory(
            boolean readOnlyMode,
            JavaProcessInfo proc,
            List<GcSamplePoint> gcSamples,
            GcAnalysisSummary gcSummary,
            List<RiskItem> items,
            List<String> dims) {
        if (gcSamples == null || gcSamples.isEmpty()) {
            String reason = readOnlyMode
                    ? "当前 view 用户无权读取 hsperfdata 且未在启动参数中发现可读的 -Xloggc/-Xlog:gc* 日志"
                    : "未找到可用的 jstat 工具或目标进程未暴露性能数据";
            items.add(new RiskItem(
                    RiskItem.Severity.SKIPPED,
                    "GC与内存",
                    "GC 采样受限跳过",
                    reason,
                    "建议为应用开启 -Xloggc（JDK 8）或 -Xlog:gc*（JDK 9+）日志供只读巡检使用",
                    6));
            return;
        }
        String src = gcSummary != null ? gcSummary.getSourceDescription() : "GC采样";
        dims.add("GC与内存(" + src + ")");
        GcSamplePoint latest = gcSamples.get(gcSamples.size() - 1);

        if (latest.getOldPct() >= 92.0) {
            items.add(new RiskItem(
                    RiskItem.Severity.CRITICAL,
                    "GC与内存",
                    "老年代/堆内存使用率处于危险高水位",
                    "当前老年代/堆占用 " + FormatUtils.formatPercent(latest.getOldPct())
                            + " (来源: " + src + ")",
                    "存在频繁 Full GC 或 OutOfMemoryError 风险，建议前往 [7] GC采样 或 [9] 堆直方图 排查大对象",
                    6));
        } else if (latest.getOldPct() >= 85.0) {
            items.add(new RiskItem(
                    RiskItem.Severity.WARNING,
                    "GC与内存",
                    "老年代/堆内存使用率偏高",
                    "当前老年代/堆占用 " + FormatUtils.formatPercent(latest.getOldPct())
                            + " (来源: " + src + ")",
                    "观察多次采样后老年代是否能够被正常回收",
                    6));
        }

        if (latest.getMetaspacePct() >= 90.0) {
            items.add(new RiskItem(
                    RiskItem.Severity.WARNING,
                    "GC与内存",
                    "Metaspace 元空间使用率过高",
                    "Metaspace=" + FormatUtils.formatPercent(latest.getMetaspacePct()),
                    "检查动态代理/类加载器泄漏，并评估 -XX:MaxMetaspaceSize",
                    6));
        }

        if (gcSummary != null) {
            if (gcSummary.getAvgFgcMs() > 1500.0 || gcSummary.getMaxPauseMs() > 1500.0) {
                items.add(new RiskItem(
                        RiskItem.Severity.CRITICAL,
                        "GC与内存",
                        "存在严重 STW 长停顿 GC",
                        "最大停顿=" + FormatUtils.formatDouble(gcSummary.getMaxPauseMs(), 0)
                                + "ms, 平均 FGC=" + FormatUtils.formatDouble(gcSummary.getAvgFgcMs(), 0) + "ms",
                        "长停顿会触发 RPC/心跳超时摘除，建议结合 GC 日志与堆直方图优化回收器或内存分配",
                        6));
            } else if (gcSummary.getFgcDelta() > 0 || gcSummary.isOldMonotonicRising()) {
                items.add(new RiskItem(
                        RiskItem.Severity.WARNING,
                        "GC与内存",
                        "观测期间存在 Full GC 或老年代持续爬升",
                        "FGC增量=" + gcSummary.getFgcDelta()
                                + ", Old变化=" + FormatUtils.formatDouble(gcSummary.getOldPctDelta(), 1) + "%",
                        "前往 [7] GC采样 开启后台录制进一步跟踪趋势",
                        6));
            }
            if (gcSummary.getThroughputPercent() >= 0 && gcSummary.getThroughputPercent() < 95.0) {
                items.add(new RiskItem(
                        RiskItem.Severity.WARNING,
                        "GC与内存",
                        "GC 吞吐量低于健康阈值 (95%)",
                        "估算吞吐量=" + FormatUtils.formatPercent(gcSummary.getThroughputPercent()),
                        "JVM 花费过多 CPU 时间用于垃圾回收",
                        6));
            }
        }
    }

    private static void evaluateThreadsAndLocks(
            boolean readOnlyMode,
            JavaProcessInfo proc,
            ThreadDumpSnapshot dump,
            LockAnalysisResult lockRes,
            StackDiffResult diffRes,
            List<RiskItem> items,
            List<String> dims) {
        if (dump == null || dump.getThreads().isEmpty()) {
            String owner = proc == null || proc.getOwnerUser().isEmpty() ? "<属主>" : proc.getOwnerUser();
            int pid = proc == null ? 0 : proc.getPid();
            items.add(new RiskItem(
                    RiskItem.Severity.SKIPPED,
                    "线程/锁/线程池",
                    "无法在线抓取 Java 线程堆栈（已跳过死锁与锁竞争检查）",
                    readOnlyMode ? "当前为 view 只读降级模式，HotSpot Attach 要求同属主或 root" : "jstack/jcmd 不可用或执行失败",
                    "请让属主/运维执行: `sudo -u " + owner + " jstack -l " + pid
                            + " > /tmp/jstack_" + pid + ".log`，然后用 --jstack-file 或按 i 导入",
                    2));
            return;
        }
        dims.add("JStack/线程池/锁分析" + (dump.isOfflineLoaded() ? "(离线导入)" : ""));

        if (!dump.getDeadlocks().isEmpty()) {
            items.add(new RiskItem(
                    RiskItem.Severity.CRITICAL,
                    "锁与死锁",
                    "检测到 JVM 级死锁！",
                    "共发现 " + dump.getDeadlocks().size() + " 组死锁，涉及线程: "
                            + dump.getDeadlocks().get(0).getThreadNames(),
                    "立即前往 [5] 锁分析 查看死锁环形持有关系并修复加锁顺序",
                    4));
        }

        if (lockRes != null && !lockRes.getContentions().isEmpty()) {
            LockContentionItem top = lockRes.getContentions().get(0);
            if (top.getWaitingCount() >= 20) {
                items.add(new RiskItem(
                        RiskItem.Severity.CRITICAL,
                        "锁与死锁",
                        "存在严重锁竞争风暴",
                        "锁 " + top.getLockAddress() + " (" + top.getLockClassName()
                                + ") 阻塞了 " + top.getWaitingCount() + " 个线程",
                        "前往 [5] 锁分析 查看锁持有线程当前正在执行什么慢操作",
                        4));
            } else if (top.getWaitingCount() >= 5) {
                items.add(new RiskItem(
                        RiskItem.Severity.WARNING,
                        "锁与死锁",
                        "存在明显锁竞争等待",
                        "锁 " + top.getLockAddress() + " 阻塞 " + top.getWaitingCount() + " 个线程",
                        "关注锁持有者是否存在同步 I/O 或慢计算",
                        4));
            }
        }

        List<ThreadPoolSummary> pools = dump.getThreadPools();
        for (int i = 0; i < pools.size(); i++) {
            ThreadPoolSummary p = pools.get(i);
            if (isInternalVmThreadPool(p.getPoolPattern()) || p.getSampleTopFrame().isEmpty()) {
                continue;
            }
            if (p.getTotalCount() >= 10 && p.getBusyPercent() >= 85.0) {
                items.add(new RiskItem(
                        RiskItem.Severity.WARNING,
                        "线程池健康",
                        "线程池接近打满: " + p.getPoolPattern(),
                        "总数=" + p.getTotalCount() + ", RUNNABLE=" + p.getRunnableCount()
                                + ", BLOCKED=" + p.getBlockedCount()
                                + " (繁忙度 " + FormatUtils.formatPercent(p.getBusyPercent()) + ")",
                        "前往 [3] JStack解析 按 v 查看线程池画像及代表栈顶: " + p.getSampleTopFrame(),
                        2));
                break;
            }
        }

        if (diffRes != null && diffRes.getSnapshots().size() >= 2) {
            dims.add("多次堆栈对比(" + diffRes.getSnapshots().size() + "帧)");
            if (diffRes.getStuckBlockedCount() > 0) {
                items.add(new RiskItem(
                        RiskItem.Severity.WARNING,
                        "多次堆栈对比",
                        "存在多帧持续 BLOCKED 线程",
                        diffRes.getStuckBlockedCount() + " 个线程在多次采样中始终处于 BLOCKED",
                        "前往 [6] 堆栈对比 与 [5] 锁分析 联合定位阻塞源头",
                        5));
            }
            if (diffRes.getStuckRunnableCount() > 0) {
                items.add(new RiskItem(
                        RiskItem.Severity.WARNING,
                        "多次堆栈对比",
                        "存在同栈疑似卡死/长耗时 RUNNABLE 线程",
                        diffRes.getStuckRunnableCount() + " 个线程连续多帧停留在同一方法栈",
                        "前往 [6] 堆栈对比 核查是否卡在慢 SQL、同步网络调用或死循环",
                        5));
            }
        }
    }

    private static void evaluateNetwork(
            boolean readOnlyMode,
            NetworkAnalysisResult net,
            List<RiskItem> items,
            List<String> dims) {
        if (net == null) {
            items.add(new RiskItem(
                    RiskItem.Severity.SKIPPED,
                    "网络连接",
                    "未获取到网络连接数据",
                    readOnlyMode ? "只读降级模式下未识别到进程端口且主机级命令不可用" : "lsof/ss 命令不可用",
                    "可前往 [8] 网络聚合 按 p 手动输入服务监听端口进行过滤分析",
                    7));
            return;
        }
        dims.add("网络连接聚合(" + (net.isDegradedMode() ? "只读降级" : "精准PID") + ")");

        int cw = net.getCountByState("CLOSE_WAIT");
        if (cw >= 50) {
            items.add(new RiskItem(
                    RiskItem.Severity.CRITICAL,
                    "网络连接",
                    "存在大量 CLOSE_WAIT 连接，疑似连接泄漏",
                    "CLOSE_WAIT=" + cw + " (来源: " + net.getSourceDescription() + ")",
                    "前往 [8] 网络聚合 按远端目标排查未调用 close() 的 HTTPClient/DB 连接池",
                    7));
        } else if (cw >= 10) {
            items.add(new RiskItem(
                    RiskItem.Severity.WARNING,
                    "网络连接",
                    "存在较多 CLOSE_WAIT 连接",
                    "CLOSE_WAIT=" + cw,
                    "检查下游断连后本端连接释放逻辑",
                    7));
        }

        int tw = net.getCountByState("TIME_WAIT");
        if (tw >= 500) {
            items.add(new RiskItem(
                    RiskItem.Severity.WARNING,
                    "网络连接",
                    "TIME_WAIT 连接数量偏高",
                    "TIME_WAIT=" + tw,
                    "短连接创建过于频繁，建议检查长连接/KeepAlive 配置",
                    7));
        }
    }

    private static boolean isInternalVmThreadPool(String pattern) {
        if (pattern == null) {
            return true;
        }
        return pattern.contains("GC Thread")
                || pattern.contains("ParGC Thread")
                || pattern.contains("Gang worker")
                || pattern.contains("G1 ")
                || pattern.contains("CompilerThread")
                || pattern.contains("VM Thread")
                || pattern.contains("Safepoint");
    }
}
