package com.capy.tui.view;

import com.googlecode.lanterna.TextColor;
import com.capy.model.HostCapacityTuningReport;
import com.capy.model.HostResourceSnapshot;
import com.capy.model.JavaProcessInfo;
import com.capy.model.VmParamAdviceItem;
import com.capy.model.VmTuningEvaluation;
import com.capy.parser.VmTuningAnalyzer;
import com.capy.tui.AppState;
import com.capy.tui.RenderCanvas;
import com.capy.tui.Theme;
import com.capy.util.DisplayWidthUtils;
import com.capy.util.FormatUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * [0] 整机容量与多 VM 启动参数调优视图（结合宿主机内存/CPU/Swap 与已部署 VM 数量评估参数合理性）。
 */
public final class HostTuningView {

    private HostTuningView() {
    }

    public static void render(RenderCanvas canvas, AppState state, int x, int y, int w, int h) {
        HostCapacityTuningReport report = state.getHostTuningReport();
        if (report == null) {
            ViewUtils.drawEmptyHint(canvas, x, y, w, h, "[0] 容量与启动参数调优",
                    "正在采集宿主机资源并评估全部 Java VM 启动参数（按 r 刷新）...");
            return;
        }

        HostResourceSnapshot host = report.getHostResource();
        int topH = 6;
        canvas.drawPanel(x, y, w, topH, "宿主机资源与多 VM 容量总览", false);

        String hostLine = "宿主机: 有效内存 "
                + (host == null ? "-" : FormatUtils.formatKb(host.getEffectiveMemLimitKb()))
                + " | 可用 " + (host == null ? "-" : FormatUtils.formatKb(host.getAvailableMemKb()))
                + " | Swap已用 " + (host == null ? "-" : FormatUtils.formatKb(host.getUsedSwapKb()))
                + " | CPU " + (host == null ? 0 : host.getEffectiveCpuCores()) + "核"
                + " | Load " + (host == null ? "-" : FormatUtils.formatDouble(host.getLoadAverage1m(), 2));
        canvas.drawText(x + 2, y + 1, hostLine, Theme.FG_ACCENT, Theme.BG_BASE, w - 4, true);

        String capLine = "已部署VM: " + report.getVmCount() + "个"
                + " | JVM安全总预算: " + FormatUtils.formatKb(report.getJvmMemoryBudgetKb())
                + " | 实际RSS合计: " + FormatUtils.formatKb(report.getTotalActualRssKb())
                + " | 有效Xmx+堆外: " + FormatUtils.formatKb(report.getTotalCommittedMemKb());
        canvas.drawText(x + 2, y + 2, capLine, Theme.FG_PRIMARY, Theme.BG_BASE, w - 4, false);

        double overPct = report.getMemoryOversubscribePct();
        TextColor overColor = overPct > 100.0 ? Theme.FG_DANGER
                : (overPct > 85.0 ? Theme.FG_WARN : Theme.FG_SUCCESS);
        canvas.drawText(x + 2, y + 3, "整机承诺占比:", Theme.FG_PRIMARY, Theme.BG_BASE, 14, false);
        int barW = Math.max(10, Math.min(30, w - 42));
        canvas.drawProgressBar(x + 16, y + 3, barW, Math.min(100.0, overPct), overColor);
        String overNote = FormatUtils.formatPercent(overPct)
                + (overPct > 100.0 ? " [严重超卖]" : (overPct > 85.0 ? " [余量紧张]" : " [健康]"));
        canvas.drawText(x + 17 + barW, y + 3, overNote, overColor, Theme.BG_BASE, w - 19 - barW, true);

        String hostAdv = report.getHostLevelAdvices().isEmpty()
                ? "r:刷新评估  Enter:锁定/取消锁定VM  e:导出整机调优HTML报告"
                : "整机提示: " + report.getHostLevelAdvices().get(0).getReason();
        canvas.drawText(x + 2, y + 4, hostAdv,
                report.getHostLevelAdvices().isEmpty() ? Theme.FG_MUTED : Theme.FG_WARN,
                Theme.BG_BASE, w - 4, false);

        ViewUtils.SplitLayout layout = ViewUtils.computeSplit(canvas, x, y + topH, w, h - topH, state.isDetailFocus());
        List<VmTuningEvaluation> list = report.getVmEvaluations();
        canvas.drawPanel(layout.leftX, layout.leftY, layout.leftW, layout.leftH,
                "本机 Java VM 参数评估 (" + list.size() + ")", !state.isDetailFocus());
        int innerX = layout.leftX + 1;
        int innerW = layout.leftW - 2;
        int rows = Math.max(1, layout.leftH - 3);

        if (list.isEmpty()) {
            canvas.drawText(innerX + 1, layout.leftY + 2, "未发现运行中的 Java VM", Theme.FG_WARN, Theme.BG_BASE, innerW - 2, false);
        } else {
            int cursor = Math.min(state.getTuningCursor(), list.size() - 1);
            int start = ViewUtils.computeScrollStart(cursor, list.size(), rows);
            for (int i = 0; i < rows && start + i < list.size(); i++) {
                int idx = start + i;
                VmTuningEvaluation ev = list.get(idx);
                JavaProcessInfo p = ev.getProcess();
                boolean sel = (idx == cursor);
                boolean locked = state.isTargetLocked(p.getPid());
                int appW = Math.max(8, innerW - 35);
                String pidCol = (locked ? "★" : " ") + p.getPid();
                String line = DisplayWidthUtils.padRightToWidth(pidCol, 8) + " "
                        + DisplayWidthUtils.padRightToWidth(p.getAppName(), appW) + " "
                        + DisplayWidthUtils.padRightToWidth(ev.getHealthLabel(), 11) + " "
                        + DisplayWidthUtils.padRightToWidth("-> " + VmTuningAnalyzer.formatJvmFlagSize(ev.getRecommendedXmxKb())
                        + "/" + VmTuningAnalyzer.formatJvmFlagSize(ev.getRecommendedMaxMetaKb()), 13);
                TextColor fg = ev.getCriticalCount() > 0 ? Theme.FG_DANGER
                        : (ev.getWarningCount() > 0 ? Theme.FG_WARN : Theme.FG_SUCCESS);
                canvas.drawPaddedText(innerX, layout.leftY + 1 + i, line, fg,
                        sel && !state.isDetailFocus() ? Theme.BG_SELECTED : Theme.BG_BASE, innerW, sel);
            }
        }

        canvas.drawPanel(layout.rightX, layout.rightY, layout.rightW, layout.rightH, "参数分析与调整建议", state.isDetailFocus());
        if (!list.isEmpty()) {
            VmTuningEvaluation selEv = list.get(Math.min(state.getTuningCursor(), list.size() - 1));
            List<String> lines = new ArrayList<String>();
            JavaProcessInfo p = selEv.getProcess();
            lines.add("应用: " + p.getAppName() + " (PID " + p.getPid() + ")"
                    + (state.isTargetLocked(p.getPid()) ? " [★已锁定]" : "")
                    + " | 结论: " + selEv.getHealthLabel());
            lines.add("当前堆: " + p.getHeapSummary() + " | GC: " + selEv.getGcCollector()
                    + " | Meta上限: " + (selEv.getMaxMetaspaceKb() > 0 ? FormatUtils.formatKb(selEv.getMaxMetaspaceKb()) : "未设"));
            lines.add("实际RSS: " + FormatUtils.formatKb(p.getRssKb())
                    + " | 估算堆外: " + FormatUtils.formatKb(selEv.getEstimatedOffHeapKb())
                    + " | 线程数: " + (p.getThreadCount() >= 0 ? p.getThreadCount() : "-"));
            lines.add("");
            if (selEv.getAdvices().isEmpty()) {
                lines.add("当前启动参数与宿主机资源匹配合理，无需紧急调整。");
            } else {
                lines.add("=== 参数诊断与调整建议 ===");
                for (int i = 0; i < selEv.getAdvices().size(); i++) {
                    VmParamAdviceItem a = selEv.getAdvices().get(i);
                    lines.add("[" + a.getSeverity().getLabel() + "][" + a.getCategory() + "] " + a.getReason());
                    lines.add("  当前: " + a.getCurrentSetting());
                    lines.add("  建议: " + a.getRecommendedSetting());
                }
            }
            lines.add("");
            lines.add("=== 推荐启动参数组合 ===");
            lines.add("  " + selEv.getRecommendedJvmArgs());
            int limit = canvas.drawWrappedLines(layout.rightX + 2, layout.rightY + 1, layout.rightW - 4, layout.rightH - 2,
                    lines, state.getTuningDetailScroll(), Theme.FG_NORMAL);
            if (state.isDetailFocus() && state.getTuningDetailScroll() > limit) {
                state.setTuningDetailScroll(limit);
            }
        }
    }
}
