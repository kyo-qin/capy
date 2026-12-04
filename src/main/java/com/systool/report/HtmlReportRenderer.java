package com.systool.report;

import com.systool.model.DeadlockInfo;
import com.systool.model.DiagnosticReport;
import com.systool.model.GcAnalysisSummary;
import com.systool.model.GcSamplePoint;
import com.systool.model.HeapClassDiffItem;
import com.systool.model.HeapClassItem;
import com.systool.model.HeapDiffResult;
import com.systool.model.HeapHistogramSnapshot;
import com.systool.model.HostCapacityTuningReport;
import com.systool.model.HostResourceSnapshot;
import com.systool.model.HotMethodItem;
import com.systool.model.HotThreadItem;
import com.systool.model.HotThreadReport;
import com.systool.model.JavaProcessInfo;
import com.systool.model.LockAnalysisResult;
import com.systool.model.LockContentionItem;
import com.systool.model.NetworkAnalysisResult;
import com.systool.model.NetworkConnectionItem;
import com.systool.model.NetworkEndpointAggregate;
import com.systool.model.NetworkHostAggregate;
import com.systool.model.NetworkListenAggregate;
import com.systool.model.NetworkStateAggregate;
import com.systool.model.ProcessDeepResource;
import com.systool.model.RiskDiagnosisResult;
import com.systool.model.RiskItem;
import com.systool.model.StackDiffResult;
import com.systool.model.SystemHealthSnapshot;
import com.systool.model.ThreadDiffItem;
import com.systool.model.ThreadDumpSnapshot;
import com.systool.model.ThreadInfo;
import com.systool.model.ThreadPoolSummary;
import com.systool.model.VmParamAdviceItem;
import com.systool.model.VmTuningEvaluation;
import com.systool.parser.VmTuningAnalyzer;
import com.systool.util.FormatUtils;
import com.systool.util.SensitiveArgMasker;

import java.util.List;

/**
 * 单文件自包含离线 HTML VM 巡检与诊断报告渲染器（内联 CSS、SVG 趋势图与前端筛选脚本）。
 */
public final class HtmlReportRenderer {

    private HtmlReportRenderer() {
    }

    public static String render(DiagnosticReport report) {
        JavaProcessInfo proc = report.getProcessInfo();
        String titleApp = proc == null ? "JVM" : proc.getAppName() + " (PID " + proc.getPid() + ")";
        StringBuilder sb = new StringBuilder(32768);

        sb.append("<!DOCTYPE html>\n<html lang=\"zh-CN\">\n<head>\n");
        sb.append("<meta charset=\"UTF-8\">\n");
        sb.append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">\n");
        sb.append("<title>SysTool VM 巡检报告 - ").append(esc(titleApp)).append("</title>\n");
        sb.append("<style>\n").append(buildCss()).append("</style>\n");
        sb.append("</head>\n<body>\n<div class=\"container\">\n");

        renderHeader(sb, report, proc);
        renderRiskSection(sb, report.getRiskDiagnosis());
        renderResourceAndSystemSection(sb, report, proc);
        renderGcSection(sb, report.getGcSamples(), report.getGcSummary());
        renderHotThreadSection(sb, report.getHotThreadReport());
        renderLockSection(sb, report.getLockAnalysis());
        renderStackDiffSection(sb, report.getStackDiffResult());
        renderThreadPoolAndJStackSection(sb, report.getThreadDump());
        renderNetworkSection(sb, report.getNetworkResult());
        renderHeapSection(sb, report.getHeapSnapshot(), report.getHeapDiffResult());
        renderVmTuningSection(sb, report.getHostTuningReport(), report.getCurrentVmTuning());

        sb.append("<footer>由 SysTool Java 8 JVM 诊断与巡检工具离线生成 · 生成时间: ")
                .append(esc(FormatUtils.formatTimestamp(report.getGeneratedAtMs())))
                .append("</footer>\n");
        sb.append("</div>\n<script>\n").append(buildScript()).append("</script>\n</body>\n</html>\n");
        return sb.toString();
    }

    private static void renderHeader(StringBuilder sb, DiagnosticReport report, JavaProcessInfo proc) {
        RiskDiagnosisResult risk = report.getRiskDiagnosis();
        sb.append("<header class=\"hero\">\n");
        sb.append("  <div class=\"hero-top\">\n");
        sb.append("    <div><h1>SysTool VM 诊断巡检报告</h1><p class=\"sub\">")
                .append(esc(report.getEnvironmentInfo()))
                .append(" | 主机: ").append(esc(report.getHostName()))
                .append("</p></div>\n");
        sb.append("    <div class=\"badges\">\n");
        if (report.isReadOnlyMode()) {
            sb.append("      <span class=\"badge warn\">view 只读降级模式</span>\n");
        } else {
            sb.append("      <span class=\"badge ok\">完整采集模式</span>\n");
        }
        sb.append("      <span class=\"badge info\">参数脱敏: ")
                .append(report.isMaskSensitiveArgs() ? "已开启" : "未开启")
                .append("</span>\n");
        sb.append("    </div>\n  </div>\n");

        sb.append("  <div class=\"cards\">\n");
        if (proc != null) {
            addMetricCard(sb, "目标应用", proc.getAppName() + " (PID " + proc.getPid() + ")",
                    "属主: " + (proc.getOwnerUser().isEmpty() ? "-" : proc.getOwnerUser())
                            + " | 运行: " + proc.getElapsedTime());
            addMetricCard(sb, "进程资源",
                    "CPU " + FormatUtils.formatPercent(proc.getCpuPercent())
                            + " (均 " + FormatUtils.formatPercent(proc.getAvgCpuPercent()) + ")"
                            + " / RSS " + FormatUtils.formatKb(proc.getRssKb()),
                    "线程数: " + (proc.getThreadCount() >= 0 ? proc.getThreadCount() : "-")
                            + " | 堆配置: " + proc.getHeapSummary());
        }
        if (risk != null) {
            String scoreCls = risk.getCriticalCount() > 0 ? "crit"
                    : (risk.getWarningCount() > 0 ? "warn" : "ok");
            addMetricCard(sb, "巡检评分",
                    risk.getHealthScore() + " 分 (" + risk.getHealthLevelLabel() + ")",
                    "严重 " + risk.getCriticalCount() + " | 警告 " + risk.getWarningCount()
                            + " | 提示 " + risk.getInfoCount() + " | 跳过 " + risk.getSkippedCount(),
                    scoreCls);
        }
        addMetricCard(sb, "工具链探测", "Java 8 零侵入", report.getJdkLocatorSummary());
        sb.append("  </div>\n");

        if (!report.getNotes().isEmpty()) {
            sb.append("  <div class=\"note-box\"><strong>采集说明：</strong><ul>");
            for (int i = 0; i < report.getNotes().size(); i++) {
                sb.append("<li>").append(esc(report.getNotes().get(i))).append("</li>");
            }
            sb.append("</ul></div>\n");
        }
        sb.append("</header>\n");

        sb.append("<nav class=\"toc\">"
                + "<a href=\"#risk\">一键体检风险</a>"
                + "<a href=\"#sys\">资源与配置</a>"
                + "<a href=\"#gc\">GC采样趋势</a>"
                + "<a href=\"#cpu\">CPU热点</a>"
                + "<a href=\"#lock\">锁分析</a>"
                + "<a href=\"#diff\">堆栈对比</a>"
                + "<a href=\"#jstack\">线程池与JStack</a>"
                + "<a href=\"#net\">网络聚合</a>"
                + "<a href=\"#heap\">堆直方图</a>"
                + "<a href=\"#tuning\">容量与参数调优</a>"
                + "</nav>\n");
    }

    private static void renderRiskSection(StringBuilder sb, RiskDiagnosisResult risk) {
        sb.append("<section id=\"risk\" class=\"panel\">\n<h2>1. 一键 VM 巡检风险点</h2>\n");
        if (risk == null) {
            sb.append("<p class=\"empty\">未执行风险体检。</p></section>\n");
            return;
        }
        sb.append("<p class=\"meta\">已检维度: ").append(esc(joinStrings(risk.getCheckedDimensions(), "、")))
                .append(" | 耗时: ").append(risk.getDurationMs()).append(" ms</p>\n");
        if (risk.getItems().isEmpty()) {
            sb.append("<div class=\"ok-banner\">所有已检维度均未发现明显风险项。</div>\n");
        } else {
            sb.append("<table><thead><tr><th>级别</th><th>维度</th><th>风险描述</th><th>实测证据</th><th>排查建议</th></tr></thead><tbody>\n");
            for (int i = 0; i < risk.getItems().size(); i++) {
                RiskItem item = risk.getItems().get(i);
                sb.append("<tr><td><span class=\"sev ").append(severityCss(item.getSeverity()))
                        .append("\">").append(esc(item.getSeverity().getLabel())).append("</span></td>")
                        .append("<td>").append(esc(item.getCategory())).append("</td>")
                        .append("<td><strong>").append(esc(item.getTitle())).append("</strong></td>")
                        .append("<td class=\"mono\">").append(esc(item.getEvidence())).append("</td>")
                        .append("<td>").append(esc(item.getSuggestion())).append("</td></tr>\n");
            }
            sb.append("</tbody></table>\n");
        }
        sb.append("</section>\n");
    }


    private static void renderResourceAndSystemSection(
            StringBuilder sb,
            DiagnosticReport report,
            JavaProcessInfo proc) {
        sb.append("<section id=\"sys\" class=\"panel\">\n<h2>2. 应用资源、系统与容器体检</h2>\n");
        if (proc == null) {
            sb.append("<p class=\"empty\">无目标进程信息。</p></section>\n");
            return;
        }
        ProcessDeepResource deep = report.getDeepResource();
        SystemHealthSnapshot sys = deep != null ? deep.getSystemHealth() : null;

        sb.append("<div class=\"grid-2\">\n<div><table><tbody>\n");
        addKvRow(sb, "主类 / JAR", proc.getMainClass());
        addKvRow(sb, "Java 可执行路径", proc.getExecutablePath().isEmpty() ? "-" : proc.getExecutablePath());
        addKvRow(sb, "工作目录", deep != null && !deep.getWorkingDir().isEmpty() ? deep.getWorkingDir() : "-");
        addKvRow(sb, "GC 策略 / 日志", proc.getGcCollector()
                + (proc.getGcLogPath().isEmpty() ? " (未配置GC日志)" : " | 日志: " + proc.getGcLogPath()));
        if (deep != null && !deep.getListeningPorts().isEmpty()) {
            addKvRow(sb, "监听端口摘要", joinStrings(deep.getListeningPorts(), "; "));
        }
        sb.append("</tbody></table></div>\n<div><table><tbody>\n");
        if (sys != null) {
            addKvRow(sb, "VmRSS / VmPeak", FormatUtils.formatKb(sys.getVmRssKb())
                    + " / " + FormatUtils.formatKb(sys.getVmPeakKb()));
            addKvRow(sb, "Swap 使用量", sys.getVmSwapKb() >= 0 ? FormatUtils.formatKb(sys.getVmSwapKb()) : "-");
            addKvRow(sb, "文件句柄 FD", (sys.getFdUsedCount() >= 0 ? sys.getFdUsedCount() : "只读受限")
                    + " / " + (sys.getFdSoftLimit() == -1L ? "unlimited"
                    : (sys.getFdSoftLimit() > 0 ? String.valueOf(sys.getFdSoftLimit()) : "-")));
            addKvRow(sb, "cgroup 内存限额", sys.getCgroupMemoryLimitKb() > 0
                    ? FormatUtils.formatKb(sys.getCgroupMemoryLimitKb()) : "未限制或非容器环境");
            addKvRow(sb, "OOM Score", sys.getOomScore() >= 0 ? String.valueOf(sys.getOomScore()) : "-");
        }
        sb.append("</tbody></table></div>\n</div>\n");

        if (sys != null && !sys.getJvmConfigIssues().isEmpty()) {
            sb.append("<h3>JVM 启动配置体检提醒</h3><ul>");
            for (int i = 0; i < sys.getJvmConfigIssues().size(); i++) {
                sb.append("<li>").append(esc(sys.getJvmConfigIssues().get(i))).append("</li>");
            }
            sb.append("</ul>\n");
        }

        String maskedCmd = SensitiveArgMasker.maskCommandLine(
                proc.getCommandLine(), report.isMaskSensitiveArgs());
        sb.append("<details><summary>完整启动命令行"
                + (report.isMaskSensitiveArgs() ? "（已自动脱敏）" : "（未脱敏）")
                + "</summary><pre class=\"code\">").append(esc(maskedCmd)).append("</pre></details>\n");
        sb.append("</section>\n");
    }


    private static void renderGcSection(
            StringBuilder sb,
            List<GcSamplePoint> samples,
            GcAnalysisSummary summary) {
        sb.append("<section id=\"gc\" class=\"panel\">\n<h2>3. GC 采样与内存趋势</h2>\n");
        if (samples == null || samples.isEmpty()) {
            sb.append("<p class=\"empty\">未采集到 GC 数据（可能是 view 只读模式无权限且未配置可读 GC 日志）。</p></section>\n");
            return;
        }
        if (summary != null) {
            sb.append("<p class=\"meta\">数据源: ").append(esc(summary.getSourceDescription()))
                    .append(" | 样本数: ").append(summary.getSampleCount())
                    .append(" | 估算吞吐量: ").append(FormatUtils.formatPercent(summary.getThroughputPercent()))
                    .append(" | 平均 YGC: ").append(FormatUtils.formatDouble(summary.getAvgYgcMs(), 1)).append(" ms")
                    .append(" | 平均 FGC: ").append(FormatUtils.formatDouble(summary.getAvgFgcMs(), 1)).append(" ms</p>\n");
            if (!summary.getAlerts().isEmpty()) {
                sb.append("<div class=\"warn-box\"><ul>");
                for (int i = 0; i < summary.getAlerts().size(); i++) {
                    sb.append("<li>").append(esc(summary.getAlerts().get(i))).append("</li>");
                }
                sb.append("</ul></div>\n");
            }
        }

        sb.append(renderGcSvgChart(samples));

        sb.append("<table><thead><tr><th>时间</th><th>S0%</th><th>S1%</th><th>Eden%</th><th>Old/Heap%</th>"
                + "<th>Meta%</th><th>YGC(次数/秒)</th><th>FGC(次数/秒)</th><th>总GC耗时(s)</th></tr></thead><tbody>\n");
        int start = Math.max(0, samples.size() - 40);
        for (int i = start; i < samples.size(); i++) {
            GcSamplePoint p = samples.get(i);
            sb.append("<tr><td>").append(esc(FormatUtils.formatShortTime(p.getSampleTimeMs()))).append("</td>")
                    .append("<td>").append(FormatUtils.formatPercent(p.getS0Pct())).append("</td>")
                    .append("<td>").append(FormatUtils.formatPercent(p.getS1Pct())).append("</td>")
                    .append("<td>").append(FormatUtils.formatPercent(p.getEdenPct())).append("</td>")
                    .append("<td><strong>").append(FormatUtils.formatPercent(p.getOldPct())).append("</strong></td>")
                    .append("<td>").append(FormatUtils.formatPercent(p.getMetaspacePct())).append("</td>")
                    .append("<td>").append(p.getYgcCount()).append(" / ").append(FormatUtils.formatDouble(p.getYgcTimeSec(), 3)).append("</td>")
                    .append("<td>").append(p.getFgcCount()).append(" / ").append(FormatUtils.formatDouble(p.getFgcTimeSec(), 3)).append("</td>")
                    .append("<td>").append(FormatUtils.formatDouble(p.getTotalGcTimeSec(), 3)).append("</td></tr>\n");
        }
        sb.append("</tbody></table>\n</section>\n");
    }

    private static String renderGcSvgChart(List<GcSamplePoint> samples) {
        int w = 780;
        int h = 180;
        int padL = 42;
        int padR = 16;
        int padT = 16;
        int padB = 26;
        int chartW = w - padL - padR;
        int chartH = h - padT - padB;

        StringBuilder svg = new StringBuilder();
        svg.append("<div class=\"svg-wrap\"><svg viewBox=\"0 0 ").append(w).append(' ').append(h)
                .append("\" width=\"100%\" height=\"180\">\n");
        for (int pct = 0; pct <= 100; pct += 25) {
            int y = padT + chartH - (pct * chartH / 100);
            svg.append("<line x1=\"").append(padL).append("\" y1=\"").append(y)
                    .append("\" x2=\"").append(w - padR).append("\" y2=\"").append(y)
                    .append("\" stroke=\"#2c3545\" stroke-dasharray=\"3,3\"/>\n");
            svg.append("<text x=\"4\" y=\"").append(y + 4).append("\" fill=\"#8b949e\" font-size=\"10\">")
                    .append(pct).append("%</text>\n");
        }

        appendPolyline(svg, samples, "old", "#f85149", padL, padT, chartW, chartH);
        appendPolyline(svg, samples, "eden", "#3fb950", padL, padT, chartW, chartH);
        appendPolyline(svg, samples, "meta", "#58a6ff", padL, padT, chartW, chartH);

        svg.append("<text x=\"").append(padL).append("\" y=\"").append(h - 6)
                .append("\" fill=\"#f85149\" font-size=\"11\">■ Old/Heap%</text>");
        svg.append("<text x=\"").append(padL + 90).append("\" y=\"").append(h - 6)
                .append("\" fill=\"#3fb950\" font-size=\"11\">■ Eden%</text>");
        svg.append("<text x=\"").append(padL + 160).append("\" y=\"").append(h - 6)
                .append("\" fill=\"#58a6ff\" font-size=\"11\">■ Metaspace%</text>");
        svg.append("</svg></div>\n");
        return svg.toString();
    }

    private static void appendPolyline(
            StringBuilder svg,
            List<GcSamplePoint> samples,
            String metric,
            String color,
            int padL,
            int padT,
            int chartW,
            int chartH) {
        StringBuilder pts = new StringBuilder();
        int n = samples.size();
        for (int i = 0; i < n; i++) {
            GcSamplePoint p = samples.get(i);
            double v = "old".equals(metric) ? p.getOldPct()
                    : ("eden".equals(metric) ? p.getEdenPct() : p.getMetaspacePct());
            if (v < 0) {
                continue;
            }
            v = Math.max(0.0, Math.min(100.0, v));
            int x = n == 1 ? (padL + chartW / 2) : (padL + (i * chartW) / (n - 1));
            int y = padT + chartH - (int) Math.round((v / 100.0) * chartH);
            if (pts.length() > 0) {
                pts.append(' ');
            }
            pts.append(x).append(',').append(y);
        }
        if (pts.length() > 0) {
            svg.append("<polyline fill=\"none\" stroke=\"").append(color)
                    .append("\" stroke-width=\"2\" points=\"").append(pts).append("\"/>\n");
        }
    }

    private static void renderHotThreadSection(StringBuilder sb, HotThreadReport report) {
        sb.append("<section id=\"cpu\" class=\"panel\">\n<h2>4. CPU 热点线程</h2>\n");
        if (report == null) {
            sb.append("<p class=\"empty\">未采集 CPU 热点数据。</p></section>\n");
            return;
        }
        sb.append("<p class=\"meta\">数据源: ").append(esc(report.getSourceDescription()))
                .append(" | 采样窗口: ").append(report.getSampleWindowMs()).append(" ms</p>\n");
        if (!report.getNote().isEmpty()) {
            sb.append("<p class=\"note\">").append(esc(report.getNote())).append("</p>\n");
        }

        List<HotThreadItem> threads = report.getHotThreads();
        if (!threads.isEmpty()) {
            String colTitle = report.isExactCpuAvailable() ? "CPU%" : "活跃占比";
            sb.append("<table><thead><tr><th>#</th><th>NID</th><th>线程名</th><th>状态</th><th>")
                    .append(colTitle).append("</th><th>栈顶方法 / 详情</th></tr></thead><tbody>\n");
            int limit = Math.min(20, threads.size());
            for (int i = 0; i < limit; i++) {
                HotThreadItem item = threads.get(i);
                String metric = report.isExactCpuAvailable()
                        ? FormatUtils.formatPercent(item.getCpuPercent())
                        : (item.getActiveSampleHits() + "/" + item.getTotalSampleRounds()
                        + " (" + FormatUtils.formatPercent(item.getCpuPercent()) + ")");
                String top = item.getThreadInfo() == null
                        ? "(OS级只读线程，无Java堆栈)"
                        : item.getThreadInfo().getTopFrame();
                sb.append("<tr><td>").append(i + 1).append("</td>")
                        .append("<td class=\"mono\">").append(esc(item.getNidHex())).append("</td>")
                        .append("<td>").append(esc(item.getThreadName())).append("</td>")
                        .append("<td>").append(esc(item.getState())).append("</td>")
                        .append("<td><strong>").append(esc(metric)).append("</strong></td>")
                        .append("<td class=\"mono\">").append(esc(top)).append("</td></tr>\n");
            }
            sb.append("</tbody></table>\n");
        }

        if (!report.getHotMethods().isEmpty()) {
            sb.append("<h3>活跃栈顶热点方法 Top 10</h3><table><thead><tr><th>方法签名</th><th>命中</th><th>占比</th><th>涉及线程</th></tr></thead><tbody>\n");
            int mLimit = Math.min(10, report.getHotMethods().size());
            for (int i = 0; i < mLimit; i++) {
                HotMethodItem hm = report.getHotMethods().get(i);
                sb.append("<tr><td class=\"mono\">").append(esc(hm.getMethodSignature())).append("</td>")
                        .append("<td>").append(hm.getHitCount()).append("</td>")
                        .append("<td>").append(FormatUtils.formatPercent(hm.getPercentage())).append("</td>")
                        .append("<td>").append(hm.getThreadCount()).append("</td></tr>\n");
            }
            sb.append("</tbody></table>\n");
        }
        sb.append("</section>\n");
    }


    private static void renderLockSection(StringBuilder sb, LockAnalysisResult lock) {
        sb.append("<section id=\"lock\" class=\"panel\">\n<h2>5. 锁分析与死锁检测</h2>\n");
        if (lock == null) {
            sb.append("<p class=\"empty\">无堆栈数据，未执行锁分析。</p></section>\n");
            return;
        }
        if (!lock.getDeadlocks().isEmpty()) {
            sb.append("<div class=\"crit-banner\"><strong>发现 ").append(lock.getDeadlocks().size())
                    .append(" 组 JVM 级死锁！</strong>");
            for (int i = 0; i < lock.getDeadlocks().size(); i++) {
                DeadlockInfo dl = lock.getDeadlocks().get(i);
                sb.append("<pre class=\"code\">").append(esc(dl.getRawBlock())).append("</pre>");
            }
            sb.append("</div>\n");
        }
        if (!lock.getSuggestions().isEmpty()) {
            sb.append("<ul>");
            for (int i = 0; i < lock.getSuggestions().size(); i++) {
                sb.append("<li>").append(esc(lock.getSuggestions().get(i))).append("</li>");
            }
            sb.append("</ul>\n");
        }
        if (!lock.getContentions().isEmpty()) {
            sb.append("<table><thead><tr><th>锁地址</th><th>锁对象类型</th><th>阻塞线程数</th><th>持有线程</th><th>等待线程样本</th></tr></thead><tbody>\n");
            for (int i = 0; i < lock.getContentions().size(); i++) {
                LockContentionItem c = lock.getContentions().get(i);
                String owner = c.getOwnerThread() == null ? "未知" : c.getOwnerThread().getName();
                StringBuilder waiters = new StringBuilder();
                int wLim = Math.min(5, c.getWaitingThreads().size());
                for (int w = 0; w < wLim; w++) {
                    if (w > 0) {
                        waiters.append(", ");
                    }
                    waiters.append(c.getWaitingThreads().get(w).getName());
                }
                sb.append("<tr><td class=\"mono\">").append(esc(c.getLockAddress())).append("</td>")
                        .append("<td class=\"mono\">").append(esc(c.getLockClassName())).append("</td>")
                        .append("<td><strong>").append(c.getWaitingCount()).append("</strong></td>")
                        .append("<td>").append(esc(owner)).append("</td>")
                        .append("<td>").append(esc(waiters.toString())).append("</td></tr>\n");
            }
            sb.append("</tbody></table>\n");
        }
        sb.append("</section>\n");
    }


    private static void renderStackDiffSection(StringBuilder sb, StackDiffResult diff) {
        sb.append("<section id=\"diff\" class=\"panel\">\n<h2>6. 多次堆栈对比</h2>\n");
        if (diff == null || diff.getSnapshots().size() < 2) {
            sb.append("<p class=\"empty\">对比池快照不足 2 帧，未生成对比分析。</p></section>\n");
            return;
        }
        sb.append("<p class=\"meta\">参与对比帧数: ").append(diff.getSnapshots().size())
                .append(" | 持续阻塞: ").append(diff.getStuckBlockedCount())
                .append(" | 同栈疑似卡死: ").append(diff.getStuckRunnableCount())
                .append(" | 状态迁移: ").append(diff.getStateChangedCount())
                .append(" | 新增/退出: ").append(diff.getNewThreadCount()).append("/").append(diff.getExitedThreadCount())
                .append("</p>\n");

        sb.append("<table><thead><tr><th>线程名</th><th>类别</th><th>状态变化序列</th><th>结论摘要</th></tr></thead><tbody>\n");
        int count = 0;
        for (int i = 0; i < diff.getItems().size() && count < 40; i++) {
            ThreadDiffItem item = diff.getItems().get(i);
            if (item.getCategory() == ThreadDiffItem.ChangeCategory.STABLE && count > 10) {
                continue;
            }
            count++;
            sb.append("<tr><td>").append(esc(item.getThreadName())).append("</td>")
                    .append("<td><strong>").append(esc(item.getCategory().getLabel())).append("</strong></td>")
                    .append("<td class=\"mono\">").append(esc(item.getStateSequence())).append("</td>")
                    .append("<td>").append(esc(item.getSummary())).append("</td></tr>\n");
        }
        sb.append("</tbody></table>\n</section>\n");
    }

    private static void renderThreadPoolAndJStackSection(StringBuilder sb, ThreadDumpSnapshot dump) {
        sb.append("<section id=\"jstack\" class=\"panel\">\n<h2>7. 线程池健康画像与 JStack 堆栈</h2>\n");
        if (dump == null || dump.getThreads().isEmpty()) {
            sb.append("<p class=\"empty\">未采集或导入 JStack 快照。</p></section>\n");
            return;
        }
        sb.append("<p class=\"meta\">来源: ").append(esc(dump.getSourceDescription()))
                .append(" | 总线程: ").append(dump.getTotalThreads())
                .append(" | RUNNABLE: ").append(dump.getRunnableCount())
                .append(" | BLOCKED: ").append(dump.getBlockedCount())
                .append(" | WAITING: ").append(dump.getWaitingCount())
                .append(" | TIMED_WAITING: ").append(dump.getTimedWaitingCount()).append("</p>\n");

        List<ThreadPoolSummary> pools = dump.getThreadPools();
        if (!pools.isEmpty()) {
            sb.append("<h3>线程池健康画像</h3><table><thead><tr><th>线程池模式</th><th>总数</th>"
                    + "<th>RUNNABLE</th><th>BLOCKED</th><th>WAITING</th><th>TIMED_W</th><th>繁忙率</th><th>代表栈顶</th></tr></thead><tbody>\n");
            int pLim = Math.min(20, pools.size());
            for (int i = 0; i < pLim; i++) {
                ThreadPoolSummary p = pools.get(i);
                sb.append("<tr><td class=\"mono\">").append(esc(p.getPoolPattern())).append("</td>")
                        .append("<td>").append(p.getTotalCount()).append("</td>")
                        .append("<td>").append(p.getRunnableCount()).append("</td>")
                        .append("<td>").append(p.getBlockedCount()).append("</td>")
                        .append("<td>").append(p.getWaitingCount()).append("</td>")
                        .append("<td>").append(p.getTimedWaitingCount()).append("</td>")
                        .append("<td>").append(FormatUtils.formatPercent(p.getBusyPercent())).append("</td>")
                        .append("<td class=\"mono\">").append(esc(p.getSampleTopFrame())).append("</td></tr>\n");
            }
            sb.append("</tbody></table>\n");
        }

        sb.append("<h3>线程明细筛选</h3>\n");
        sb.append("<div class=\"filter-bar\"><input id=\"threadFilter\" type=\"text\" placeholder=\"输入线程名或堆栈关键字实时过滤...\" oninput=\"filterThreads()\">"
                + "<select id=\"stateFilter\" onchange=\"filterThreads()\">"
                + "<option value=\"\">全部状态</option><option value=\"RUNNABLE\">RUNNABLE</option>"
                + "<option value=\"BLOCKED\">BLOCKED</option><option value=\"WAITING\">WAITING</option>"
                + "<option value=\"TIMED_WAITING\">TIMED_WAITING</option></select></div>\n");
        sb.append("<div id=\"threadList\">\n");
        int tLim = Math.min(300, dump.getThreads().size());
        for (int i = 0; i < tLim; i++) {
            ThreadInfo ti = dump.getThreads().get(i);
            StringBuilder stackText = new StringBuilder();
            for (int f = 0; f < ti.getStackFrames().size(); f++) {
                stackText.append("  at ").append(ti.getStackFrames().get(f)).append('\n');
            }
            sb.append("<details class=\"thread-item\" data-state=\"").append(esc(ti.getState().getDisplayName()))
                    .append("\"><summary><span class=\"t-state\">[").append(esc(ti.getState().getDisplayName()))
                    .append("]</span> ").append(esc(ti.getName())).append(" <span class=\"mono\">(nid=")
                    .append(esc(ti.getNidHex())).append(")</span></summary><pre class=\"code\">")
                    .append(esc(stackText.length() == 0 ? "(无堆栈帧)" : stackText.toString()))
                    .append("</pre></details>\n");
        }
        sb.append("</div>\n</section>\n");
    }

    private static void renderNetworkSection(StringBuilder sb, NetworkAnalysisResult net) {
        sb.append("<section id=\"net\" class=\"panel\">\n<h2>8. 网络连接四维聚合</h2>\n");
        if (net == null) {
            sb.append("<p class=\"empty\">未采集网络连接数据。</p></section>\n");
            return;
        }
        sb.append("<p class=\"meta\">数据源: ").append(esc(net.getSourceDescription()))
                .append(" | 总连接数: ").append(net.getTotalRawCount())
                .append(" | 监听端口数: ").append(net.getListenPortCount()).append("</p>\n");
        if (!net.getAlerts().isEmpty()) {
            sb.append("<div class=\"warn-box\"><ul>");
            for (int i = 0; i < net.getAlerts().size(); i++) {
                sb.append("<li>").append(esc(net.getAlerts().get(i))).append("</li>");
            }
            sb.append("</ul></div>\n");
        }

        sb.append("<div class=\"grid-2\">\n<div><h3>按状态分布</h3><table><thead><tr><th>状态</th><th>数量</th><th>占比</th></tr></thead><tbody>\n");
        for (int i = 0; i < net.getStateAggregates().size(); i++) {
            NetworkStateAggregate sa = net.getStateAggregates().get(i);
            sb.append("<tr><td>").append(esc(sa.getState())).append("</td><td>").append(sa.getCount())
                    .append("</td><td>").append(FormatUtils.formatPercent(sa.getPercentage())).append("</td></tr>\n");
        }
        sb.append("</tbody></table></div>\n<div><h3>本地监听端口与连入数</h3><table><thead><tr><th>协议</th><th>监听地址</th><th>总连入</th><th>ESTABLISHED</th><th>CLOSE_WAIT</th></tr></thead><tbody>\n");
        for (int i = 0; i < net.getListenAggregates().size(); i++) {
            NetworkListenAggregate la = net.getListenAggregates().get(i);
            sb.append("<tr><td>").append(esc(la.getProtocol())).append("</td><td class=\"mono\">")
                    .append(esc(la.getLocalAddress())).append("</td><td>").append(la.getInboundTotalCount())
                    .append("</td><td>").append(la.getInboundEstablishedCount())
                    .append("</td><td>").append(la.getInboundCloseWaitCount()).append("</td></tr>\n");
        }
        sb.append("</tbody></table></div>\n</div>\n");

        sb.append("<div class=\"grid-2\">\n<div><h3>按远端 IP:端口 排行</h3><table><thead><tr><th>远端目标</th><th>总连接</th><th>ESTAB</th><th>CLOSE_WAIT</th><th>TIME_WAIT</th></tr></thead><tbody>\n");
        int epLim = Math.min(25, net.getEndpointAggregates().size());
        for (int i = 0; i < epLim; i++) {
            NetworkEndpointAggregate ea = net.getEndpointAggregates().get(i);
            sb.append("<tr><td class=\"mono\">").append(esc(ea.getEndpoint())).append("</td><td>")
                    .append(ea.getTotalCount()).append("</td><td>").append(ea.getEstablishedCount())
                    .append("</td><td>").append(ea.getCloseWaitCount()).append("</td><td>")
                    .append(ea.getTimeWaitCount()).append("</td></tr>\n");
        }
        sb.append("</tbody></table></div>\n<div><h3>按远端 IP 主机汇总</h3><table><thead><tr><th>远端 IP</th><th>总连接</th><th>ESTAB</th><th>CLOSE_WAIT</th><th>涉及端口数</th></tr></thead><tbody>\n");
        int hLim = Math.min(25, net.getHostAggregates().size());
        for (int i = 0; i < hLim; i++) {
            NetworkHostAggregate ha = net.getHostAggregates().get(i);
            sb.append("<tr><td class=\"mono\">").append(esc(ha.getRemoteIp())).append("</td><td>")
                    .append(ha.getTotalCount()).append("</td><td>").append(ha.getEstablishedCount())
                    .append("</td><td>").append(ha.getCloseWaitCount()).append("</td><td>")
                    .append(ha.getDistinctPortCount()).append("</td></tr>\n");
        }
        sb.append("</tbody></table></div>\n</div>\n");

        if (!net.getRawConnections().isEmpty()) {
            sb.append("<details><summary>原始连接明细（展示 ")
                    .append(net.getRawConnections().size()).append(" / ").append(net.getTotalRawCount())
                    .append(" 条）</summary><table><thead><tr><th>协议</th><th>本地地址</th><th>远端地址</th><th>状态</th></tr></thead><tbody>\n");
            int rLim = Math.min(200, net.getRawConnections().size());
            for (int i = 0; i < rLim; i++) {
                NetworkConnectionItem c = net.getRawConnections().get(i);
                sb.append("<tr><td>").append(esc(c.getProtocol())).append("</td><td class=\"mono\">")
                        .append(esc(c.getLocalAddressText())).append("</td><td class=\"mono\">")
                        .append(esc(c.getRemoteAddressText())).append("</td><td>")
                        .append(esc(c.getState())).append("</td></tr>\n");
            }
            sb.append("</tbody></table></details>\n");
        }
        sb.append("</section>\n");
    }


    private static void renderHeapSection(
            StringBuilder sb,
            HeapHistogramSnapshot snap,
            HeapDiffResult diff) {
        sb.append("<section id=\"heap\" class=\"panel\">\n<h2>9. 堆对象直方图与增量 Diff（手动采集项）</h2>\n");
        if (snap == null && diff == null) {
            sb.append("<p class=\"empty\">本次巡检未触发手动堆直方图采样（为保护线上不产生额外 STW，默认仅在 TUI 按需触发）。</p></section>\n");
            return;
        }
        if (diff != null && !diff.getItems().isEmpty()) {
            sb.append("<h3>两次采样增长 Diff Top 20</h3><table><thead><tr><th>类名</th><th>实例增量</th><th>字节增量</th><th>当前总字节</th></tr></thead><tbody>\n");
            int lim = Math.min(20, diff.getItems().size());
            for (int i = 0; i < lim; i++) {
                HeapClassDiffItem d = diff.getItems().get(i);
                sb.append("<tr><td class=\"mono\">").append(esc(d.getClassName())).append("</td>")
                        .append("<td>").append(d.getDeltaInstances()).append("</td>")
                        .append("<td>").append(FormatUtils.formatBytes(d.getDeltaBytes())).append("</td>")
                        .append("<td>").append(FormatUtils.formatBytes(d.getAfterBytes())).append("</td></tr>\n");
            }
            sb.append("</tbody></table>\n");
        }
        if (snap != null && !snap.getItems().isEmpty()) {
            sb.append("<h3>堆对象占用 Top 25（总计 ").append(FormatUtils.formatBytes(snap.getTotalBytes()))
                    .append("）</h3><table><thead><tr><th>#</th><th>类名</th><th>实例数</th><th>占用字节</th></tr></thead><tbody>\n");
            int lim = Math.min(25, snap.getItems().size());
            for (int i = 0; i < lim; i++) {
                HeapClassItem item = snap.getItems().get(i);
                sb.append("<tr><td>").append(item.getRank()).append("</td>")
                        .append("<td class=\"mono\">").append(esc(item.getClassName())).append("</td>")
                        .append("<td>").append(item.getInstances()).append("</td>")
                        .append("<td>").append(FormatUtils.formatBytes(item.getBytes())).append("</td></tr>\n");
            }
            sb.append("</tbody></table>\n");
        }
        sb.append("</section>\n");
    }

    /**
     * 渲染整机系统资源与多 VM 启动参数调优独立单文件离线 HTML 报告。
     */
    public static String renderHostTuningReport(HostCapacityTuningReport report) {
        StringBuilder sb = new StringBuilder(16384);
        sb.append("<!DOCTYPE html>\n<html lang=\"zh-CN\">\n<head>\n");
        sb.append("<meta charset=\"UTF-8\">\n");
        sb.append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">\n");
        sb.append("<title>SysTool 宿主机容量与多 VM 启动参数调优报告</title>\n");
        sb.append("<style>\n").append(buildCss()).append("</style>\n");
        sb.append("</head>\n<body>\n<div class=\"container\">\n");

        HostResourceSnapshot host = report.getHostResource();
        sb.append("<header class=\"hero\">\n");
        sb.append("  <div class=\"hero-top\"><div><h1>宿主机容量与多 VM 启动参数调优报告</h1><p class=\"sub\">")
                .append(esc(report.getEnvironmentInfo())).append(" | 主机: ")
                .append(esc(report.getHostName())).append("</p></div></div>\n");
        sb.append("  <div class=\"cards\">\n");
        if (host != null) {
            addMetricCard(sb, "宿主机有效资源",
                    FormatUtils.formatKb(host.getEffectiveMemLimitKb()) + " / " + host.getEffectiveCpuCores() + " 核",
                    "可用内存: " + FormatUtils.formatKb(host.getAvailableMemKb())
                            + " | 已用Swap: " + FormatUtils.formatKb(host.getUsedSwapKb())
                            + " | Load: " + FormatUtils.formatDouble(host.getLoadAverage1m(), 2));
        }
        String overCls = report.getMemoryOversubscribePct() > 100.0 ? "crit"
                : (report.getMemoryOversubscribePct() > 85.0 ? "warn" : "ok");
        addMetricCard(sb, "已部署 Java VM",
                report.getVmCount() + " 个实例",
                "实际RSS合计: " + FormatUtils.formatKb(report.getTotalActualRssKb())
                        + " | JVM安全总预算: " + FormatUtils.formatKb(report.getJvmMemoryBudgetKb()));
        addMetricCard(sb, "整机内存承诺占比",
                FormatUtils.formatPercent(report.getMemoryOversubscribePct()),
                "有效Xmx合计: " + FormatUtils.formatKb(report.getTotalEffectiveXmxKb())
                        + " + 估算堆外: " + FormatUtils.formatKb(report.getTotalEstimatedOffHeapKb()),
                overCls);
        sb.append("  </div>\n</header>\n");

        if (!report.getHostLevelAdvices().isEmpty()) {
            sb.append("<section class=\"panel\"><h2>整机容量风险与建议</h2>");
            renderAdviceTable(sb, report.getHostLevelAdvices());
            sb.append("</section>\n");
        }

        sb.append("<section class=\"panel\"><h2>各 VM 启动参数评估总览</h2>\n");
        sb.append("<table><thead><tr><th>PID</th><th>应用名</th><th>当前堆/GC</th><th>Meta上限</th><th>实际RSS</th>"
                + "<th>评估结论</th><th>推荐堆/Meta/GC</th></tr></thead><tbody>\n");
        for (int i = 0; i < report.getVmEvaluations().size(); i++) {
            VmTuningEvaluation ev = report.getVmEvaluations().get(i);
            JavaProcessInfo p = ev.getProcess();
            sb.append("<tr><td>").append(p.getPid()).append("</td>")
                    .append("<td><strong>").append(esc(p.getAppName())).append("</strong></td>")
                    .append("<td class=\"mono\">").append(esc(p.getHeapSummary())).append(" | ").append(esc(ev.getGcCollector())).append("</td>")
                    .append("<td class=\"mono\">").append(ev.getMaxMetaspaceKb() > 0 ? FormatUtils.formatKb(ev.getMaxMetaspaceKb()) : "未限制").append("</td>")
                    .append("<td>").append(FormatUtils.formatKb(p.getRssKb())).append("</td>")
                    .append("<td><strong>").append(esc(ev.getHealthLabel())).append("</strong></td>")
                    .append("<td class=\"mono\">-Xmx").append(VmTuningAnalyzer.formatJvmFlagSize(ev.getRecommendedXmxKb()))
                    .append(" / Meta ").append(VmTuningAnalyzer.formatJvmFlagSize(ev.getRecommendedMaxMetaKb()))
                    .append(" / ").append(esc(ev.getRecommendedGc())).append("</td></tr>\n");
        }
        sb.append("</tbody></table></section>\n");

        for (int i = 0; i < report.getVmEvaluations().size(); i++) {
            VmTuningEvaluation ev = report.getVmEvaluations().get(i);
            JavaProcessInfo p = ev.getProcess();
            sb.append("<section class=\"panel\"><h2>VM #").append(i + 1).append(" · ")
                    .append(esc(p.getAppName())).append(" (PID ").append(p.getPid()).append(")</h2>\n");
            if (ev.getAdvices().isEmpty()) {
                sb.append("<div class=\"ok-banner\">当前启动参数结合宿主机资源与混部密度评估为合理。</div>\n");
            } else {
                renderAdviceTable(sb, ev.getAdvices());
            }
            sb.append("<h3>建议调整后的启动参数组合（可直接参考）</h3><pre class=\"code\">")
                    .append(esc(ev.getRecommendedJvmArgs())).append("</pre></section>\n");
        }

        sb.append("<footer>由 SysTool Java 8 JVM 诊断与巡检工具离线生成 · 生成时间: ")
                .append(esc(FormatUtils.formatTimestamp(report.getGeneratedAtMs())))
                .append("</footer>\n</div>\n</body>\n</html>\n");
        return sb.toString();
    }

    private static void renderVmTuningSection(
            StringBuilder sb,
            HostCapacityTuningReport hostTuning,
            VmTuningEvaluation curVmTuning) {
        sb.append("<section id=\"tuning\" class=\"panel\">\n<h2>10. 宿主机资源与多 VM 启动参数调优建议</h2>\n");
        if (hostTuning == null && curVmTuning == null) {
            sb.append("<p class=\"empty\">未执行宿主机容量与参数调优评估。</p></section>\n");
            return;
        }
        if (hostTuning != null) {
            HostResourceSnapshot host = hostTuning.getHostResource();
            sb.append("<p class=\"meta\">宿主机资源: 有效内存 ").append(host == null ? "-" : FormatUtils.formatKb(host.getEffectiveMemLimitKb()))
                    .append(" (可用 ").append(host == null ? "-" : FormatUtils.formatKb(host.getAvailableMemKb())).append(")")
                    .append(" | CPU ").append(host == null ? 0 : host.getEffectiveCpuCores()).append(" 核")
                    .append(" | 本机 Java VM 数量: <strong>").append(hostTuning.getVmCount()).append("</strong>")
                    .append(" | 整机承诺内存占比: <strong>").append(FormatUtils.formatPercent(hostTuning.getMemoryOversubscribePct())).append("</strong></p>\n");
            if (!hostTuning.getHostLevelAdvices().isEmpty()) {
                sb.append("<h3>整机级容量提示</h3>");
                renderAdviceTable(sb, hostTuning.getHostLevelAdvices());
            }
        }
        if (curVmTuning != null) {
            sb.append("<h3>当前应用参数评估与调整建议（").append(esc(curVmTuning.getHealthLabel())).append("）</h3>\n");
            if (curVmTuning.getAdvices().isEmpty()) {
                sb.append("<div class=\"ok-banner\">当前启动参数配置合理。</div>\n");
            } else {
                renderAdviceTable(sb, curVmTuning.getAdvices());
            }
            sb.append("<h3>推荐启动参数组合</h3><pre class=\"code\">")
                    .append(esc(curVmTuning.getRecommendedJvmArgs())).append("</pre>\n");
        }
        sb.append("</section>\n");
    }

    private static void renderAdviceTable(StringBuilder sb, List<VmParamAdviceItem> advices) {
        sb.append("<table><thead><tr><th>级别</th><th>参数项</th><th>当前配置</th><th>建议调整</th><th>原因说明</th></tr></thead><tbody>\n");
        for (int i = 0; i < advices.size(); i++) {
            VmParamAdviceItem a = advices.get(i);
            sb.append("<tr><td><span class=\"sev ").append(severityCss(a.getSeverity()))
                    .append("\">").append(esc(a.getSeverity().getLabel())).append("</span></td>")
                    .append("<td>").append(esc(a.getCategory())).append("</td>")
                    .append("<td class=\"mono\">").append(esc(a.getCurrentSetting())).append("</td>")
                    .append("<td class=\"mono\"><strong>").append(esc(a.getRecommendedSetting())).append("</strong></td>")
                    .append("<td>").append(esc(a.getReason())).append("</td></tr>\n");
        }
        sb.append("</tbody></table>\n");
    }

    private static void addMetricCard(StringBuilder sb, String label, String val, String sub) {
        addMetricCard(sb, label, val, sub, "");
    }

    private static void addMetricCard(StringBuilder sb, String label, String val, String sub, String cls) {
        sb.append("    <div class=\"card ").append(cls).append("\"><div class=\"c-label\">")
                .append(esc(label)).append("</div><div class=\"c-val\">").append(esc(val))
                .append("</div><div class=\"c-sub\">").append(esc(sub)).append("</div></div>\n");
    }

    private static void addKvRow(StringBuilder sb, String k, String v) {
        sb.append("<tr><th>").append(esc(k)).append("</th><td class=\"mono\">")
                .append(esc(v)).append("</td></tr>\n");
    }

    private static String severityCss(RiskItem.Severity s) {
        switch (s) {
            case CRITICAL:
                return "sev-crit";
            case WARNING:
                return "sev-warn";
            case SKIPPED:
                return "sev-skip";
            default:
                return "sev-info";
        }
    }

    private static String joinStrings(List<String> list, String sep) {
        if (list == null || list.isEmpty()) {
            return "-";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) {
                sb.append(sep);
            }
            sb.append(list.get(i));
        }
        return sb.toString();
    }

    private static String esc(String s) {
        return FormatUtils.escapeHtml(s);
    }

    private static String buildCss() {
        return "body{margin:0;background:#0d1117;color:#c9d1d9;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,'PingFang SC','Microsoft YaHei',sans-serif;line-height:1.5;}"
                + ".container{max-width:1280px;margin:0 auto;padding:24px;}"
                + ".hero{background:#161b22;border:1px solid #30363d;border-radius:10px;padding:20px;margin-bottom:16px;}"
                + ".hero-top{display:flex;justify-content:space-between;align-items:flex-start;flex-wrap:wrap;gap:12px;}"
                + "h1{margin:0 0 6px 0;font-size:22px;color:#58a6ff;}h2{margin:0 0 12px 0;font-size:17px;color:#79c0ff;border-bottom:1px solid #30363d;padding-bottom:6px;}"
                + "h3{margin:14px 0 8px 0;font-size:14px;color:#d2a8ff;}.sub,.meta{color:#8b949e;font-size:13px;margin:4px 0 10px 0;}"
                + ".badges{display:flex;gap:8px;flex-wrap:wrap;}.badge{padding:4px 10px;border-radius:999px;font-size:12px;font-weight:600;}"
                + ".badge.ok{background:#132f1f;color:#3fb950;border:1px solid #238636;}.badge.warn{background:#342209;color:#d29922;border:1px solid #9e6a03;}.badge.info{background:#11233c;color:#58a6ff;border:1px solid #1f6feb;}"
                + ".cards{display:grid;grid-template-columns:repeat(auto-fit,minmax(240px,1fr));gap:12px;margin-top:14px;}"
                + ".card{background:#0d1117;border:1px solid #30363d;border-radius:8px;padding:12px;}"
                + ".card.crit{border-color:#f85149;}.card.warn{border-color:#d29922;}.card.ok{border-color:#238636;}"
                + ".c-label{font-size:12px;color:#8b949e;}.c-val{font-size:16px;font-weight:700;color:#f0f6fc;margin:4px 0;}.c-sub{font-size:12px;color:#8b949e;word-break:break-all;}"
                + ".toc{display:flex;flex-wrap:wrap;gap:8px;margin-bottom:16px;background:#161b22;padding:10px 14px;border-radius:8px;border:1px solid #30363d;}"
                + ".toc a{color:#58a6ff;text-decoration:none;font-size:13px;padding:3px 8px;border-radius:4px;background:#0d1117;border:1px solid #21262d;}"
                + ".toc a:hover{border-color:#58a6ff;}"
                + ".panel{background:#161b22;border:1px solid #30363d;border-radius:10px;padding:18px;margin-bottom:16px;overflow-x:auto;}"
                + ".grid-2{display:grid;grid-template-columns:repeat(auto-fit,minmax(380px,1fr));gap:16px;}"
                + "table{width:100%;border-collapse:collapse;font-size:13px;margin:8px 0;}th,td{border:1px solid #30363d;padding:7px 9px;text-align:left;vertical-align:top;}"
                + "th{background:#21262d;color:#f0f6fc;white-space:nowrap;}tr:nth-child(even){background:#12171f;}"
                + ".mono,pre.code{font-family:ui-monospace,SFMono-Regular,Menlo,Monaco,Consolas,monospace;font-size:12px;word-break:break-all;}"
                + "pre.code{background:#0d1117;border:1px solid #30363d;padding:10px;border-radius:6px;white-space:pre-wrap;margin:8px 0;max-height:360px;overflow:auto;}"
                + ".sev{padding:2px 7px;border-radius:4px;font-size:12px;font-weight:600;white-space:nowrap;}"
                + ".sev-crit{background:#3d1418;color:#ff7b72;}.sev-warn{background:#342209;color:#e3b341;}.sev-info{background:#11233c;color:#79c0ff;}.sev-skip{background:#21262d;color:#8b949e;}"
                + ".ok-banner{background:#132f1f;border:1px solid #238636;padding:12px;border-radius:6px;color:#3fb950;}"
                + ".crit-banner{background:#3d1418;border:1px solid #f85149;padding:12px;border-radius:6px;margin-bottom:10px;}"
                + ".warn-box,.note-box{background:#2a1f0b;border:1px solid #9e6a03;padding:10px 14px;border-radius:6px;margin:10px 0;font-size:13px;}"
                + ".svg-wrap{background:#0d1117;border:1px solid #30363d;border-radius:6px;padding:8px;margin:10px 0;}"
                + ".filter-bar{display:flex;gap:10px;margin:10px 0;flex-wrap:wrap;}"
                + ".filter-bar input,.filter-bar select{background:#0d1117;color:#c9d1d9;border:1px solid #30363d;border-radius:6px;padding:6px 10px;font-size:13px;}"
                + ".filter-bar input{flex:1;min-width:220px;}"
                + "details{margin:6px 0;}summary{cursor:pointer;color:#c9d1d9;padding:4px 0;}.t-state{color:#79c0ff;font-weight:600;}"
                + ".empty,.note{color:#8b949e;font-size:13px;}footer{text-align:center;color:#8b949e;font-size:12px;margin:24px 0 8px 0;}";
    }

    private static String buildScript() {
        return "function filterThreads(){"
                + "var kw=(document.getElementById('threadFilter').value||'').toLowerCase();"
                + "var st=document.getElementById('stateFilter').value||'';"
                + "var items=document.querySelectorAll('.thread-item');"
                + "for(var i=0;i<items.length;i++){"
                + "var el=items[i];var est=el.getAttribute('data-state')||'';"
                + "var txt=el.textContent.toLowerCase();"
                + "var show=(!st||est===st)&&(!kw||txt.indexOf(kw)!==-1);"
                + "el.style.display=show?'':'none';"
                + "}}";
    }
}
