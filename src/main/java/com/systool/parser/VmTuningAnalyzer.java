package com.systool.parser;

import com.systool.collector.SystemHealthCollector;
import com.systool.model.HostCapacityTuningReport;
import com.systool.model.HostResourceSnapshot;
import com.systool.model.JavaProcessInfo;
import com.systool.model.RiskItem;
import com.systool.model.VmParamAdviceItem;
import com.systool.model.VmTuningEvaluation;
import com.systool.util.FormatUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 宿主机系统资源与多 VM 启动参数合理性评估及具体调优建议引擎（纯函数）。
 */
public final class VmTuningAnalyzer {

    private static final Pattern XMN_PATTERN = Pattern.compile("(?:^|\\s)-Xmn(\\S+)");
    private static final Pattern META_INIT_PATTERN = Pattern.compile("-XX:MetaspaceSize=(\\S+)");
    private static final Pattern META_MAX_PATTERN = Pattern.compile("-XX:MaxMetaspaceSize=(\\S+)");
    private static final Pattern DIRECT_MAX_PATTERN = Pattern.compile("-XX:MaxDirectMemorySize=(\\S+)");
    private static final Pattern XSS_PATTERN = Pattern.compile("(?:^|\\s)-Xss(\\S+)");
    private static final Pattern PARALLEL_THREADS_PATTERN = Pattern.compile("-XX:ParallelGCThreads=(\\d+)");
    private static final Pattern CONC_THREADS_PATTERN = Pattern.compile("-XX:ConcGCThreads=(\\d+)");
    private static final Pattern PAUSE_MS_PATTERN = Pattern.compile("-XX:MaxGCPauseMillis=(\\d+)");

    private static final long MB = 1024L;
    private static final long GB = 1024L * 1024L;

    private VmTuningAnalyzer() {
    }

    /**
     * 结合宿主机系统资源与本机已部署的全部 Java VM 进行容量评估与逐实例参数调优分析。
     */
    public static HostCapacityTuningReport analyze(
            long timestampMs,
            String hostName,
            String envInfo,
            HostResourceSnapshot host,
            List<JavaProcessInfo> processes) {

        List<JavaProcessInfo> procs = processes == null
                ? Collections.<JavaProcessInfo>emptyList()
                : processes;
        int vmCount = procs.size();
        long effectiveMemKb = host != null && host.getEffectiveMemLimitKb() > 0
                ? host.getEffectiveMemLimitKb()
                : 8L * GB;
        int effectiveCores = host != null && host.getEffectiveCpuCores() > 0
                ? host.getEffectiveCpuCores()
                : 4;

        long jvmBudgetKb = computeJvmMemoryBudgetKb(effectiveMemKb);
        long totalActualRssKb = 0L;
        long totalEffectiveXmxKb = 0L;
        long totalOffHeapKb = 0L;

        // 第一遍：统计各 VM 的实际配置与估算占用
        List<ParsedVmFlags> parsedList = new ArrayList<ParsedVmFlags>(vmCount);
        for (int i = 0; i < vmCount; i++) {
            JavaProcessInfo p = procs.get(i);
            ParsedVmFlags pf = parseFlags(p, effectiveMemKb);
            parsedList.add(pf);
            if (p.getRssKb() > 0) {
                totalActualRssKb += p.getRssKb();
            }
            totalEffectiveXmxKb += pf.effectiveXmxKb;
            totalOffHeapKb += pf.estimatedOffHeapKb;
        }

        long totalCommittedKb = totalEffectiveXmxKb + totalOffHeapKb;
        double oversubscribePct = effectiveMemKb > 0
                ? (totalCommittedKb * 100.0) / effectiveMemKb
                : 0.0;

        // 整机级容量建议
        List<VmParamAdviceItem> hostAdvices = new ArrayList<VmParamAdviceItem>();
        if (vmCount > 0 && oversubscribePct > 100.0) {
            hostAdvices.add(new VmParamAdviceItem(
                    RiskItem.Severity.CRITICAL,
                    "整机内存超卖",
                    "承诺总内存 " + FormatUtils.formatKb(totalCommittedKb) + " / 有效内存 "
                            + FormatUtils.formatKb(effectiveMemKb)
                            + " (" + FormatUtils.formatPercent(oversubscribePct) + ")",
                    "单机全部 VM 堆+堆外总和控制在 " + FormatUtils.formatKb(jvmBudgetKb) + " 以内",
                    "所有 JVM 理论峰值内存已超出宿主机物理/容器内存上限，并发高峰极易触发 Linux OOM Killer！"));
        } else if (vmCount > 0 && oversubscribePct > 85.0) {
            hostAdvices.add(new VmParamAdviceItem(
                    RiskItem.Severity.WARNING,
                    "整机内存余量紧张",
                    "承诺总内存占比 " + FormatUtils.formatPercent(oversubscribePct),
                    "建议保留至少 15%~20% 系统缓冲内存，控制总占用 <= " + FormatUtils.formatKb(jvmBudgetKb),
                    "PageCache 与内核空间余量偏少，可能影响磁盘/网络 I/O 性能或诱发 Swap。"));
        }

        if (host != null && host.getUsedSwapKb() > 256L * MB) {
            hostAdvices.add(new VmParamAdviceItem(
                    RiskItem.Severity.WARNING,
                    "宿主机Swap使用",
                    "已用 Swap=" + FormatUtils.formatKb(host.getUsedSwapKb()),
                    "调低各 VM -Xmx 总和并设置 vm.swappiness=0",
                    "宿主机已大量使用 Swap，JVM STW GC 扫描换出页时停顿耗时将成倍恶化。"));
        }

        if (vmCount > effectiveCores * 2 && effectiveCores > 0) {
            hostAdvices.add(new VmParamAdviceItem(
                    RiskItem.Severity.WARNING,
                    "多VM并发密度过高",
                    "已部署 " + vmCount + " 个 VM / 宿主机 " + effectiveCores + " 核",
                    "为每个 VM 显式限制 -XX:ParallelGCThreads 并评估拆分节点部署",
                    "单机进程密度超过核心数 2 倍，GC 与业务线程上下文切换开销显著增加。"));
        }

        // 第二遍：结合整机预算、VM 数量与核数，逐一生成每个 VM 的参数评估与调优建议
        long perVmTotalQuotaKb = vmCount > 0 ? (jvmBudgetKb / vmCount) : jvmBudgetKb;
        List<VmTuningEvaluation> evaluations = new ArrayList<VmTuningEvaluation>(vmCount);
        for (int i = 0; i < vmCount; i++) {
            evaluations.add(evaluateSingleVm(
                    parsedList.get(i),
                    vmCount,
                    effectiveMemKb,
                    jvmBudgetKb,
                    perVmTotalQuotaKb,
                    effectiveCores,
                    oversubscribePct));
        }

        Collections.sort(evaluations, new Comparator<VmTuningEvaluation>() {
            @Override
            public int compare(VmTuningEvaluation a, VmTuningEvaluation b) {
                int c = Integer.compare(b.getCriticalCount(), a.getCriticalCount());
                if (c != 0) {
                    return c;
                }
                int w = Integer.compare(b.getWarningCount(), a.getWarningCount());
                if (w != 0) {
                    return w;
                }
                return Long.compare(b.getEffectiveXmxKb(), a.getEffectiveXmxKb());
            }
        });

        return new HostCapacityTuningReport(
                timestampMs,
                hostName,
                envInfo,
                host,
                vmCount,
                jvmBudgetKb,
                totalActualRssKb,
                totalEffectiveXmxKb,
                totalOffHeapKb,
                totalCommittedKb,
                oversubscribePct,
                hostAdvices,
                evaluations);
    }

    /**
     * 计算整机扣除 OS/内核/PageCache 预留后可供所有 JVM 使用的安全内存总预算。
     */
    public static long computeJvmMemoryBudgetKb(long effectiveMemKb) {
        if (effectiveMemKb <= 0) {
            return 2L * GB;
        }
        long reserveKb;
        if (effectiveMemKb < 8L * GB) {
            reserveKb = Math.min((long) (effectiveMemKb * 0.35), (long) (1.5 * GB));
        } else if (effectiveMemKb <= 32L * GB) {
            reserveKb = Math.max(2L * GB, (long) (effectiveMemKb * 0.20));
        } else {
            reserveKb = Math.max(4L * GB, (long) (effectiveMemKb * 0.15));
        }
        return Math.max(512L * MB, effectiveMemKb - reserveKb);
    }

    private static VmTuningEvaluation evaluateSingleVm(
            ParsedVmFlags pf,
            int vmCount,
            long effectiveMemKb,
            long jvmBudgetKb,
            long perVmTotalQuotaKb,
            int effectiveCores,
            double oversubscribePct) {

        JavaProcessInfo proc = pf.proc;
        List<VmParamAdviceItem> advices = new ArrayList<VmParamAdviceItem>();

        // 估算合理的堆推荐值：均分安全配额减去堆外保留，向下对齐至干净 JVM 参数档位
        long rawTargetHeapKb = Math.max(256L * MB, perVmTotalQuotaKb - pf.estimatedOffHeapKb);
        long cleanPerVmHeapKb = alignJvmSizeKb(rawTargetHeapKb);
        long recXmxKb = pf.explicitXmx
                ? (oversubscribePct > 95.0 && pf.effectiveXmxKb > cleanPerVmHeapKb ? cleanPerVmHeapKb : pf.effectiveXmxKb)
                : cleanPerVmHeapKb;
        // 若单实例堆自己就超过整机安全预算，强制压回
        if (recXmxKb > alignJvmSizeKb(Math.max(256L * MB, jvmBudgetKb - pf.estimatedOffHeapKb))) {
            recXmxKb = alignJvmSizeKb(Math.max(256L * MB, jvmBudgetKb - pf.estimatedOffHeapKb));
        }
        String recHeapToken = formatJvmFlagSize(recXmxKb);

        // 1. 堆内存 (-Xms / -Xmx) 合理性
        if (!pf.explicitXmx) {
            RiskItem.Severity sev = vmCount >= 2 ? RiskItem.Severity.CRITICAL : RiskItem.Severity.WARNING;
            advices.add(new VmParamAdviceItem(
                    sev,
                    "堆内存(-Xmx)",
                    "未显式配置 (JVM 默认按有效内存 1/4 ≈ " + FormatUtils.formatKb(pf.effectiveXmxKb) + ")",
                    "-Xms" + recHeapToken + " -Xmx" + recHeapToken,
                    "本机部署了 " + vmCount + " 个 VM，不限制 -Xmx 极易导致各实例按宿主机内存 1/4 扩张并引发整机 OOM"));
        } else if (oversubscribePct > 95.0 && pf.configuredXmxKb > cleanPerVmHeapKb) {
            advices.add(new VmParamAdviceItem(
                    RiskItem.Severity.CRITICAL,
                    "堆内存(-Xmx)",
                    "-Xmx" + proc.getXmx() + " (" + FormatUtils.formatKb(pf.configuredXmxKb) + ")",
                    "-Xms" + recHeapToken + " -Xmx" + recHeapToken,
                    "整机已部署 " + vmCount + " 个 VM 且总承诺内存占比达 "
                            + FormatUtils.formatPercent(oversubscribePct)
                            + "，建议按均分预算(" + FormatUtils.formatKb(cleanPerVmHeapKb) + ")下调堆上限"));
        } else if (pf.configuredXmsKb <= 0 || pf.configuredXmsKb != pf.configuredXmxKb) {
            advices.add(new VmParamAdviceItem(
                    RiskItem.Severity.INFO,
                    "堆内存(-Xms)",
                    (pf.configuredXmsKb <= 0 ? "未设置 -Xms" : "-Xms" + proc.getXms())
                            + " / -Xmx" + proc.getXmx(),
                    "-Xms" + formatJvmFlagSize(pf.configuredXmxKb) + " -Xmx" + formatJvmFlagSize(pf.configuredXmxKb),
                    "生产环境建议将 -Xms 与 -Xmx 设为一致，避免运行期动态扩缩堆引发额外 GC 抖动"));
        }

        // 2. 垃圾回收器选型与冲突参数
        String curGc = proc.getGcCollector();
        String recGc = curGc;
        if (recXmxKb >= 4L * GB && !"G1GC".equals(curGc) && !"ZGC".equals(curGc) && !"ShenandoahGC".equals(curGc)) {
            recGc = "G1GC";
            advices.add(new VmParamAdviceItem(
                    RiskItem.Severity.WARNING,
                    "GC选型",
                    curGc + " (堆 " + recHeapToken + ")",
                    "-XX:+UseG1GC -XX:MaxGCPauseMillis=200",
                    "堆内存 >= 4GB 时继续使用 Parallel/CMS 易出现数秒级 Full GC 长停顿，建议切换 G1GC 控制停顿"));
        } else if ("G1GC".equals(curGc) && recXmxKb <= 2L * GB && effectiveCores <= 2) {
            advices.add(new VmParamAdviceItem(
                    RiskItem.Severity.INFO,
                    "GC选型",
                    "G1GC (小堆 " + recHeapToken + ", " + effectiveCores + "核)",
                    "可评估 -XX:+UseParallelGC（若更看重吞吐与低内存开销）",
                    "小堆低核环境 G1 的 RSet/卡表堆外额外内存占比相对较高"));
        } else if ("CMS".equals(curGc)) {
            recGc = "G1GC";
            advices.add(new VmParamAdviceItem(
                    RiskItem.Severity.INFO,
                    "GC选型",
                    "CMS (已过时)",
                    "-XX:+UseG1GC -XX:MaxGCPauseMillis=200",
                    "CMS 容易因内存碎片触发退化 Serial Full GC，在高版本 JDK 已被移除，建议逐步迁移 G1GC"));
        }

        if ("G1GC".equals(curGc) && pf.configuredXmnKb > 0) {
            advices.add(new VmParamAdviceItem(
                    RiskItem.Severity.WARNING,
                    "GC参数冲突",
                    "G1GC 同时固定了 -Xmn (" + FormatUtils.formatKb(pf.configuredXmnKb) + ")",
                    "移除 -Xmn，改用 -XX:MaxGCPauseMillis=200",
                    "显式 -Xmn 会锁死 G1 年轻代大小，导致 G1 无法通过自适应调整满足停顿时间目标"));
        }

        // 3. 多 VM 混部 GC 线程争抢
        int recParallel = Math.max(2, Math.min(8, (int) Math.round((effectiveCores * 2.0) / Math.max(1, vmCount))));
        int recConc = Math.max(1, recParallel / 4);
        if (vmCount >= 3) {
            int defaultParallelEstimate = effectiveCores <= 8 ? effectiveCores : (8 + (effectiveCores - 8) * 5 / 8);
            int curParallel = pf.parallelGcThreads > 0 ? pf.parallelGcThreads : defaultParallelEstimate;
            if (pf.parallelGcThreads <= 0 || curParallel * vmCount > effectiveCores * 2) {
                advices.add(new VmParamAdviceItem(
                        RiskItem.Severity.WARNING,
                        "GC线程争抢",
                        pf.parallelGcThreads <= 0
                                ? "未限制 (默认约 " + defaultParallelEstimate + " 线程/实例 × " + vmCount + " 实例)"
                                : "-XX:ParallelGCThreads=" + pf.parallelGcThreads,
                        "-XX:ParallelGCThreads=" + recParallel
                                + ("G1GC".equals(recGc) ? " -XX:ConcGCThreads=" + recConc : ""),
                        "单机混部 " + vmCount + " 个 VM 且核心仅 " + effectiveCores
                                + " 核，多个 JVM 同时 GC 时会严重争抢 CPU 并拉长 STW 时间"));
            }
        }

        // 4. Metaspace 合理性
        long recMaxMetaKb = recXmxKb >= 2L * GB ? 512L * MB : 256L * MB;
        if (pf.maxMetaspaceKb <= 0) {
            advices.add(new VmParamAdviceItem(
                    RiskItem.Severity.WARNING,
                    "Metaspace",
                    "未设置 -XX:MaxMetaspaceSize (默认无上限)",
                    "-XX:MetaspaceSize=" + formatJvmFlagSize(recMaxMetaKb / 2)
                            + " -XX:MaxMetaspaceSize=" + formatJvmFlagSize(recMaxMetaKb),
                    "未限制元空间上限时，动态类/反射/CGLib 泄漏可能持续侵占宿主机原生内存导致容器 OOMKilled"));
        } else {
            recMaxMetaKb = pf.maxMetaspaceKb;
            if (pf.maxMetaspaceKb > recXmxKb / 2 || pf.maxMetaspaceKb > 1024L * MB) {
                long suggested = recXmxKb >= 2L * GB ? 512L * MB : 256L * MB;
                recMaxMetaKb = suggested;
                advices.add(new VmParamAdviceItem(
                        RiskItem.Severity.INFO,
                        "Metaspace",
                        "-XX:MaxMetaspaceSize=" + FormatUtils.formatKb(pf.maxMetaspaceKb),
                        "-XX:MaxMetaspaceSize=" + formatJvmFlagSize(suggested),
                        "MaxMetaspaceSize 相对当前堆偏大，建议结合实际已用 Metaspace 收敛上限释放冗余额度"));
            }
            if (pf.metaspaceInitKb <= 0) {
                advices.add(new VmParamAdviceItem(
                        RiskItem.Severity.INFO,
                        "Metaspace",
                        "未设置初始 -XX:MetaspaceSize (默认约 21MB)",
                        "-XX:MetaspaceSize=" + formatJvmFlagSize(Math.max(128L * MB, recMaxMetaKb / 2)),
                        "初始阈值过低会导致应用刚启动加载完框架类时就触发不必要的 Full GC/并发收集"));
            }
        }

        // 5. 堆外 DirectMemory 与线程栈 -Xss
        if (proc.getThreadCount() >= 300 && pf.xssKb <= 0) {
            advices.add(new VmParamAdviceItem(
                    RiskItem.Severity.INFO,
                    "线程栈(-Xss)",
                    "未设置 (Linux/macOS 默认 1MB/线程 × " + proc.getThreadCount() + " 线程)",
                    "-Xss256k 或 -Xss512k",
                    "线程数较多，适当调小栈大小可明显降低线程栈原生内存开销（每 1000 线程可省约 500~750MB）"));
        }
        if (pf.maxDirectMemoryKb <= 0 && oversubscribePct > 80.0) {
            advices.add(new VmParamAdviceItem(
                    RiskItem.Severity.INFO,
                    "堆外DirectMemory",
                    "未限制 (默认约等于 -Xmx=" + FormatUtils.formatKb(pf.effectiveXmxKb) + ")",
                    "-XX:MaxDirectMemorySize=" + formatJvmFlagSize(Math.min(512L * MB, Math.max(128L * MB, recXmxKb / 4))),
                    "本机内存偏紧，建议为 Netty/NIO 直接内存设定明确上限避免堆外翻倍导致超卖"));
        }

        // 6. 运维兜底参数
        String cmd = proc.getCommandLine();
        if (!cmd.contains("HeapDumpOnOutOfMemoryError")) {
            advices.add(new VmParamAdviceItem(
                    RiskItem.Severity.INFO,
                    "运维兜底",
                    "未配置 OOM 自动 Dump",
                    "-XX:+HeapDumpOnOutOfMemoryError -XX:HeapDumpPath=/tmp/heapdump-%p.hprof",
                    "发生 OOM 时可自动保留现场用于排查根因"));
        }
        if (proc.getGcLogPath().isEmpty() && !cmd.contains("-Xloggc") && !cmd.contains("-Xlog:gc")) {
            advices.add(new VmParamAdviceItem(
                    RiskItem.Severity.INFO,
                    "运维兜底",
                    "未配置 GC 日志",
                    "-Xloggc:/tmp/gc-%p.log -XX:+PrintGCDetails -XX:+PrintGCDateStamps",
                    "开启 GC 日志可实现长期监控回溯与 view 只读降级解析"));
        }

        int crit = 0;
        int warn = 0;
        int info = 0;
        for (int i = 0; i < advices.size(); i++) {
            RiskItem.Severity s = advices.get(i).getSeverity();
            if (s == RiskItem.Severity.CRITICAL) {
                crit++;
            } else if (s == RiskItem.Severity.WARNING) {
                warn++;
            } else if (s == RiskItem.Severity.INFO) {
                info++;
            }
        }

        String recArgs = buildRecommendedArgsString(
                recXmxKb, recGc, recMaxMetaKb,
                vmCount >= 3 ? recParallel : 0,
                vmCount >= 3 && "G1GC".equals(recGc) ? recConc : 0,
                proc.getThreadCount() >= 300,
                oversubscribePct > 80.0);

        return new VmTuningEvaluation(
                proc,
                pf.configuredXmsKb,
                pf.configuredXmxKb,
                pf.effectiveXmxKb,
                pf.explicitXmx,
                pf.configuredXmnKb,
                pf.metaspaceInitKb,
                pf.maxMetaspaceKb,
                pf.maxDirectMemoryKb,
                pf.xssKb,
                curGc,
                pf.parallelGcThreads,
                pf.concGcThreads,
                pf.maxGcPauseMs,
                pf.estimatedOffHeapKb,
                recXmxKb,
                recMaxMetaKb,
                recGc,
                crit,
                warn,
                info,
                advices,
                recArgs);
    }

    private static String buildRecommendedArgsString(
            long recXmxKb,
            String recGc,
            long recMaxMetaKb,
            int recParallel,
            int recConc,
            boolean compactStack,
            boolean limitDirect) {
        StringBuilder sb = new StringBuilder();
        String heap = formatJvmFlagSize(recXmxKb);
        sb.append("-Xms").append(heap).append(" -Xmx").append(heap);
        if ("G1GC".equals(recGc) || recXmxKb >= 4L * GB) {
            sb.append(" -XX:+UseG1GC -XX:MaxGCPauseMillis=200");
        } else if ("ParallelGC".equals(recGc)) {
            sb.append(" -XX:+UseParallelGC");
        }
        if (recParallel > 0) {
            sb.append(" -XX:ParallelGCThreads=").append(recParallel);
        }
        if (recConc > 0) {
            sb.append(" -XX:ConcGCThreads=").append(recConc);
        }
        sb.append(" -XX:MetaspaceSize=").append(formatJvmFlagSize(Math.max(128L * MB, recMaxMetaKb / 2)));
        sb.append(" -XX:MaxMetaspaceSize=").append(formatJvmFlagSize(recMaxMetaKb));
        if (compactStack) {
            sb.append(" -Xss512k");
        }
        if (limitDirect) {
            sb.append(" -XX:MaxDirectMemorySize=").append(
                    formatJvmFlagSize(Math.min(512L * MB, Math.max(128L * MB, recXmxKb / 4))));
        }
        sb.append(" -XX:+HeapDumpOnOutOfMemoryError");
        return sb.toString();
    }

    private static ParsedVmFlags parseFlags(JavaProcessInfo p, long effectiveMemKb) {
        String cmd = p.getCommandLine();
        long xmsKb = SystemHealthCollector.parseJvmSizeKb(p.getXms());
        long xmxKb = SystemHealthCollector.parseJvmSizeKb(p.getXmx());
        boolean explicitXmx = xmxKb > 0;
        long effectiveXmxKb = explicitXmx ? xmxKb : Math.max(256L * MB, effectiveMemKb / 4L);

        long xmnKb = extractSizeFlag(XMN_PATTERN, cmd);
        long metaInitKb = extractSizeFlag(META_INIT_PATTERN, cmd);
        long maxMetaKb = extractSizeFlag(META_MAX_PATTERN, cmd);
        long maxDirectKb = extractSizeFlag(DIRECT_MAX_PATTERN, cmd);
        long xssKb = extractSizeFlag(XSS_PATTERN, cmd);
        int parallelThreads = extractIntFlag(PARALLEL_THREADS_PATTERN, cmd);
        int concThreads = extractIntFlag(CONC_THREADS_PATTERN, cmd);
        int maxPauseMs = extractIntFlag(PAUSE_MS_PATTERN, cmd);

        // 估算堆外原生内存开销 = Metaspace(实际指定或默认256M) + 线程栈(线程数 * Xss或1M, 默认至少128M) + CodeCache/Direct(256M)
        long metaEst = maxMetaKb > 0 ? Math.min(maxMetaKb, 512L * MB) : 256L * MB;
        long perThreadKb = xssKb > 0 ? xssKb : 1024L;
        long stackEst = p.getThreadCount() > 0 ? Math.max(64L * MB, p.getThreadCount() * perThreadKb) : 128L * MB;
        long directCodeEst = maxDirectKb > 0 ? Math.min(maxDirectKb + 128L * MB, 512L * MB) : 256L * MB;
        long offHeapEst = metaEst + stackEst + directCodeEst;

        return new ParsedVmFlags(
                p, xmsKb, xmxKb, effectiveXmxKb, explicitXmx,
                xmnKb, metaInitKb, maxMetaKb, maxDirectKb, xssKb,
                parallelThreads, concThreads, maxPauseMs, offHeapEst);
    }

    private static long extractSizeFlag(Pattern p, String cmd) {
        if (cmd == null || cmd.isEmpty()) {
            return -1L;
        }
        Matcher m = p.matcher(cmd);
        return m.find() ? SystemHealthCollector.parseJvmSizeKb(m.group(1)) : -1L;
    }

    private static int extractIntFlag(Pattern p, String cmd) {
        if (cmd == null || cmd.isEmpty()) {
            return -1;
        }
        Matcher m = p.matcher(cmd);
        if (!m.find()) {
            return -1;
        }
        try {
            return Integer.parseInt(m.group(1));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * 将目标 KB 向下对齐到干净的 JVM 内存档位（256m/512m/768m/1g/1536m/2g/3g/4g...）。
     */
    public static long alignJvmSizeKb(long rawKb) {
        if (rawKb <= 256L * MB) {
            return 256L * MB;
        }
        if (rawKb < 1024L * MB) {
            return (rawKb / (256L * MB)) * (256L * MB);
        }
        if (rawKb < 4L * GB) {
            return (rawKb / (512L * MB)) * (512L * MB);
        }
        return (rawKb / GB) * GB;
    }

    public static String formatJvmFlagSize(long kb) {
        if (kb <= 0) {
            return "512m";
        }
        if (kb >= GB && kb % GB == 0) {
            return (kb / GB) + "g";
        }
        long mb = Math.max(128L, kb / MB);
        return mb + "m";
    }

    private static final class ParsedVmFlags {
        private final JavaProcessInfo proc;
        private final long configuredXmsKb;
        private final long configuredXmxKb;
        private final long effectiveXmxKb;
        private final boolean explicitXmx;
        private final long configuredXmnKb;
        private final long metaspaceInitKb;
        private final long maxMetaspaceKb;
        private final long maxDirectMemoryKb;
        private final long xssKb;
        private final int parallelGcThreads;
        private final int concGcThreads;
        private final int maxGcPauseMs;
        private final long estimatedOffHeapKb;

        private ParsedVmFlags(
                JavaProcessInfo proc,
                long configuredXmsKb,
                long configuredXmxKb,
                long effectiveXmxKb,
                boolean explicitXmx,
                long configuredXmnKb,
                long metaspaceInitKb,
                long maxMetaspaceKb,
                long maxDirectMemoryKb,
                long xssKb,
                int parallelGcThreads,
                int concGcThreads,
                int maxGcPauseMs,
                long estimatedOffHeapKb) {
            this.proc = proc;
            this.configuredXmsKb = configuredXmsKb;
            this.configuredXmxKb = configuredXmxKb;
            this.effectiveXmxKb = effectiveXmxKb;
            this.explicitXmx = explicitXmx;
            this.configuredXmnKb = configuredXmnKb;
            this.metaspaceInitKb = metaspaceInitKb;
            this.maxMetaspaceKb = maxMetaspaceKb;
            this.maxDirectMemoryKb = maxDirectMemoryKb;
            this.xssKb = xssKb;
            this.parallelGcThreads = parallelGcThreads;
            this.concGcThreads = concGcThreads;
            this.maxGcPauseMs = maxGcPauseMs;
            this.estimatedOffHeapKb = estimatedOffHeapKb;
        }
    }
}
