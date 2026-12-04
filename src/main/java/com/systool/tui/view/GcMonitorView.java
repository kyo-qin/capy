package com.systool.tui.view;

import com.googlecode.lanterna.TextColor;
import com.systool.model.GcAnalysisSummary;
import com.systool.model.GcSamplePoint;
import com.systool.tui.AppState;
import com.systool.tui.RenderCanvas;
import com.systool.tui.Theme;
import com.systool.util.DisplayWidthUtils;
import com.systool.util.FormatUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * [7] GC 采样与内存趋势视图（支持后台持续录制、进度条、Sparkline 与 view 只读 GC 日志降级）。
 */
public final class GcMonitorView {

    private GcMonitorView() {
    }

    public static void render(RenderCanvas canvas, AppState state, int x, int y, int w, int h) {
        if (state.getSelectedProcess() == null) {
            ViewUtils.drawEmptyHint(canvas, x, y, w, h, "[7] GC 采样", "请先在 [1] 应用发现 页锁定目标进程");
            return;
        }

        List<GcSamplePoint> samples = state.getGcSamplesCopy();
        GcAnalysisSummary summary = state.getGcSummary();

        // 顶部状态与内存区进度条面板
        int topH = 8;
        canvas.drawBox(x, y, w, topH,
                "GC 实时监控 [" + (state.isGcRecording() ? "后台录制中" : "已暂停") + "] "
                        + (state.getGcSourceDescription().isEmpty() ? "" : "(" + state.getGcSourceDescription() + ")"),
                false);
        canvas.drawText(x + 2, y + 1,
                "Space:开启/暂停后台录制(切页继续)   r:单次采样   x:清空历史",
                Theme.FG_MUTED, Theme.BG_BASE, w - 4, false);

        if (samples.isEmpty()) {
            canvas.drawText(x + 2, y + 3,
                    state.isReadOnlyMode()
                            ? "等待采样（view 只读模式下将自动尝试读取进程 -Xloggc / -Xlog:gc* 日志）"
                            : "尚无 GC 采样数据，按 r 采样或按 Space 开启后台持续录制",
                    Theme.FG_WARN, Theme.BG_BASE, w - 4, false);
            return;
        }

        GcSamplePoint latest = samples.get(samples.size() - 1);
        int barW = Math.max(8, Math.min(22, (w - 30) / 3));
        drawMeter(canvas, x + 2, y + 2, "Eden:", latest.getEdenPct(), barW, Theme.FG_SUCCESS);
        drawMeter(canvas, x + 2 + barW + 14, y + 2, "Old :", latest.getOldPct(), barW,
                latest.getOldPct() >= 85 ? Theme.FG_DANGER : Theme.FG_WARN);
        drawMeter(canvas, x + 2, y + 3, "Meta:", latest.getMetaspacePct(), barW, Theme.FG_ACCENT);
        drawMeter(canvas, x + 2 + barW + 14, y + 3, "S0/1:", Math.max(latest.getS0Pct(), latest.getS1Pct()), barW, Theme.FG_NORMAL);

        // Sparkline 趋势图
        List<Double> oldSeries = new ArrayList<Double>(samples.size());
        for (int i = 0; i < samples.size(); i++) {
            oldSeries.add(samples.get(i).getOldPct());
        }
        canvas.drawText(x + 2, y + 4, "Old/Heap 趋势:", Theme.FG_PRIMARY, Theme.BG_BASE, 16, false);
        canvas.drawSparkline(x + 18, y + 4, Math.max(10, w - 22), oldSeries, 100.0, Theme.FG_DANGER);

        if (summary != null) {
            String sumLine = "样本:" + summary.getSampleCount()
                    + " | YGC:" + latest.getYgcCount() + "(" + FormatUtils.formatDouble(summary.getAvgYgcMs(), 1) + "ms)"
                    + " | FGC:" + latest.getFgcCount() + "(" + FormatUtils.formatDouble(summary.getAvgFgcMs(), 1) + "ms)"
                    + " | 吞吐量:" + FormatUtils.formatPercent(summary.getThroughputPercent());
            canvas.drawText(x + 2, y + 5, sumLine, Theme.FG_ACCENT, Theme.BG_BASE, w - 4, true);
            String alertLine = summary.getAlerts().isEmpty()
                    ? "状态: 正常，未触发 GC 告警"
                    : "告警: " + summary.getAlerts().get(0);
            canvas.drawText(x + 2, y + 6, alertLine,
                    summary.getAlerts().isEmpty() ? Theme.FG_SUCCESS : Theme.FG_DANGER, Theme.BG_BASE, w - 4, false);
        }

        // 下方历史样本表格
        int tableY = y + topH;
        int tableH = Math.max(4, h - topH);
        canvas.drawBox(x, tableY, w, tableH, "采样历史记录 (最近 " + samples.size() + " 点)", true);
        int innerX = x + 1;
        int innerW = w - 2;
        String hdr = formatGcRow("时间", "S0%", "S1%", "Eden%", "Old%", "Meta%", "YGC", "YGCT", "FGC", "FGCT", "GCT", innerW);
        canvas.drawPaddedText(innerX, tableY + 1, hdr, Theme.FG_ACCENT, Theme.BG_HEADER, innerW, true);

        int rows = Math.max(1, tableH - 3);
        int cursor = Math.min(state.getGcCursor(), samples.size() - 1);
        int start = ViewUtils.computeScrollStart(cursor, samples.size(), rows);
        for (int i = 0; i < rows && start + i < samples.size(); i++) {
            int idx = start + i;
            GcSamplePoint p = samples.get(idx);
            boolean sel = (idx == cursor);
            String line = formatGcRow(
                    FormatUtils.formatShortTime(p.getSampleTimeMs()),
                    FormatUtils.formatPercent(p.getS0Pct()),
                    FormatUtils.formatPercent(p.getS1Pct()),
                    FormatUtils.formatPercent(p.getEdenPct()),
                    FormatUtils.formatPercent(p.getOldPct()),
                    FormatUtils.formatPercent(p.getMetaspacePct()),
                    String.valueOf(p.getYgcCount()),
                    FormatUtils.formatDouble(p.getYgcTimeSec(), 2),
                    String.valueOf(p.getFgcCount()),
                    FormatUtils.formatDouble(p.getFgcTimeSec(), 2),
                    FormatUtils.formatDouble(p.getTotalGcTimeSec(), 2),
                    innerW);
            TextColor fg = p.getOldPct() >= 85.0 ? Theme.FG_WARN : Theme.FG_NORMAL;
            canvas.drawPaddedText(innerX, tableY + 2 + i, line, fg,
                    sel ? Theme.BG_SELECTED : Theme.BG_BASE, innerW, sel);
        }
    }

    private static void drawMeter(
            RenderCanvas canvas, int x, int y, String label, double pct, int barW, TextColor color) {
        canvas.drawText(x, y, label, Theme.FG_PRIMARY, Theme.BG_BASE, 6, false);
        canvas.drawProgressBar(x + 6, y, barW, pct, color);
        canvas.drawText(x + 6 + barW + 1, y, FormatUtils.formatPercent(pct), color, Theme.BG_BASE, 7, true);
    }

    private static String formatGcRow(
            String time, String s0, String s1, String eden, String old, String meta,
            String ygc, String ygct, String fgc, String fgct, String gct, int w) {
        return DisplayWidthUtils.padRightToWidth(time, 9) + " "
                + DisplayWidthUtils.padLeftToWidth(s0, 6) + " "
                + DisplayWidthUtils.padLeftToWidth(s1, 6) + " "
                + DisplayWidthUtils.padLeftToWidth(eden, 7) + " "
                + DisplayWidthUtils.padLeftToWidth(old, 7) + " "
                + DisplayWidthUtils.padLeftToWidth(meta, 7) + " "
                + DisplayWidthUtils.padLeftToWidth(ygc, 6) + " "
                + DisplayWidthUtils.padLeftToWidth(ygct, 7) + " "
                + DisplayWidthUtils.padLeftToWidth(fgc, 5) + " "
                + DisplayWidthUtils.padLeftToWidth(fgct, 7) + " "
                + DisplayWidthUtils.padLeftToWidth(gct, 7);
    }
}
