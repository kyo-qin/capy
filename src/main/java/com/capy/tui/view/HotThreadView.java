package com.capy.tui.view;

import com.googlecode.lanterna.TextColor;
import com.capy.model.HotMethodItem;
import com.capy.model.HotThreadItem;
import com.capy.model.HotThreadReport;
import com.capy.tui.AppState;
import com.capy.tui.RenderCanvas;
import com.capy.tui.Theme;
import com.capy.util.DisplayWidthUtils;
import com.capy.util.FormatUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * [4] CPU 热点线程视图（支持精确 CPU% 与 view 只读 /proc OS 级热点降级）。
 */
public final class HotThreadView {

    private HotThreadView() {
    }

    public static void render(RenderCanvas canvas, AppState state, int x, int y, int w, int h) {
        if (state.getSelectedProcess() == null) {
            ViewUtils.drawEmptyHint(canvas, x, y, w, h, "[4] CPU 热点线程", "请先在 [1] 应用发现 页锁定目标进程");
            return;
        }
        HotThreadReport report = state.getHotThreadReport();
        if (report == null) {
            ViewUtils.drawEmptyHint(canvas, x, y, w, h, "[4] CPU 热点线程", "正在采集 CPU 热点线程（按 r 重新采样）...");
            return;
        }

        canvas.drawPanel(x, y, w, 4, "CPU 热点采样概览", false);
        canvas.drawText(x + 2, y + 1,
                "数据源: " + report.getSourceDescription() + " | 采样窗口: " + report.getSampleWindowMs() + "ms",
                Theme.FG_ACCENT, Theme.BG_BASE, w - 4, true);
        String subInfo = report.getNote().isEmpty()
                ? "共采集线程 " + report.getHotThreads().size() + " 个，按 CPU/活跃度降序排列 (r:重新采样)"
                : report.getNote();
        canvas.drawText(x + 2, y + 2, subInfo, Theme.FG_MUTED, Theme.BG_BASE, w - 4, false);

        ViewUtils.SplitLayout layout = ViewUtils.computeSplit(canvas, x, y + 4, w, h - 4, state.isDetailFocus());
        List<HotThreadItem> threads = report.getHotThreads();
        canvas.drawPanel(layout.leftX, layout.leftY, layout.leftW, layout.leftH,
                "热点线程排行 (" + threads.size() + ")", !state.isDetailFocus());

        int innerX = layout.leftX + 1;
        int innerW = layout.leftW - 2;
        int listRows = Math.max(1, layout.leftH - 3);

        if (threads.isEmpty()) {
            canvas.drawWrappedLines(innerX + 1, layout.leftY + 1, innerW - 2, listRows,
                    report.getOsThreadOverview(), 0, Theme.FG_NORMAL);
        } else {
            int cursor = Math.min(state.getHotCursor(), threads.size() - 1);
            int start = ViewUtils.computeScrollStart(cursor, threads.size(), listRows);
            for (int i = 0; i < listRows && start + i < threads.size(); i++) {
                int idx = start + i;
                HotThreadItem item = threads.get(idx);
                boolean sel = (idx == cursor);
                String metric = report.isExactCpuAvailable()
                        ? FormatUtils.formatPercent(item.getCpuPercent())
                        : (item.getActiveSampleHits() + "/" + item.getTotalSampleRounds());
                int nameW = Math.max(10, innerW - 36);
                String text = DisplayWidthUtils.padRightToWidth(item.getNidHex(), 8) + " "
                        + DisplayWidthUtils.padLeftToWidth(metric, 7) + " "
                        + DisplayWidthUtils.padRightToWidth(item.getState(), 10) + " "
                        + DisplayWidthUtils.padRightToWidth(item.getThreadName(), nameW);
                TextColor fg = item.getCpuPercent() >= 80.0 ? Theme.FG_DANGER
                        : (item.getCpuPercent() >= 40.0 ? Theme.FG_WARN : Theme.FG_NORMAL);
                canvas.drawPaddedText(innerX, layout.leftY + 1 + i, text, fg,
                        sel && !state.isDetailFocus() ? Theme.BG_SELECTED : Theme.BG_BASE, innerW, sel);
            }
        }

        canvas.drawPanel(layout.rightX, layout.rightY, layout.rightW, layout.rightH, "线程堆栈与热点方法", state.isDetailFocus());
        List<String> lines = new ArrayList<String>();
        if (!threads.isEmpty()) {
            HotThreadItem sel = threads.get(Math.min(state.getHotCursor(), threads.size() - 1));
            lines.add("选中线程: " + sel.getThreadName() + " | nid=" + sel.getNidHex() + " (" + sel.getNidDec() + ")");
            if (sel.getThreadInfo() != null) {
                lines.addAll(JStackView.buildThreadDetailLines(sel.getThreadInfo()));
            } else {
                lines.add("提示: 当前为 OS 级只读采集，缺失 Java 堆栈。如需关联 Java 代码，请在 [3] JStack 按 i 导入离线堆栈。");
            }
        }
        if (!report.getHotMethods().isEmpty()) {
            lines.add("");
            lines.add("=== 活跃栈顶热点方法 Top 10 ===");
            int mLim = Math.min(10, report.getHotMethods().size());
            for (int i = 0; i < mLim; i++) {
                HotMethodItem hm = report.getHotMethods().get(i);
                lines.add((i + 1) + ". [" + hm.getHitCount() + "次 / "
                        + FormatUtils.formatPercent(hm.getPercentage()) + "] " + hm.getMethodSignature());
            }
        }
        int limit = canvas.drawWrappedLines(layout.rightX + 2, layout.rightY + 1, layout.rightW - 4, layout.rightH - 2,
                lines, state.getHotDetailScroll(), Theme.FG_NORMAL);
        if (state.isDetailFocus() && state.getHotDetailScroll() > limit) {
            state.setHotDetailScroll(limit);
        }
    }
}
