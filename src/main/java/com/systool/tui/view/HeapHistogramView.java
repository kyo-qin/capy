package com.systool.tui.view;

import com.googlecode.lanterna.TextColor;
import com.systool.model.HeapClassDiffItem;
import com.systool.model.HeapClassItem;
import com.systool.model.HeapDiffResult;
import com.systool.model.HeapHistogramSnapshot;
import com.systool.tui.AppState;
import com.systool.tui.RenderCanvas;
import com.systool.tui.Theme;
import com.systool.util.DisplayWidthUtils;
import com.systool.util.FormatUtils;

import java.util.List;

/**
 * [9] 堆对象直方图与增长 Diff 视图（纯手动按 r 触发，绝不附带 :live 以免触发 Full GC）。
 */
public final class HeapHistogramView {

    private HeapHistogramView() {
    }

    public static void render(RenderCanvas canvas, AppState state, int x, int y, int w, int h) {
        if (state.getSelectedProcess() == null) {
            ViewUtils.drawEmptyHint(canvas, x, y, w, h, "[9] 堆对象直方图", "请先在 [1] 应用发现 页锁定目标进程");
            return;
        }

        HeapHistogramSnapshot snap = state.getHeapSnapshot();
        HeapDiffResult diff = state.getHeapDiffResult();

        canvas.drawBox(x, y, w, 4, "堆对象直方图（手动安全采集，不触发 Full GC）", false);
        if (snap == null) {
            canvas.drawText(x + 2, y + 1,
                    "未采集直方图。为保护业务不引入 STW，本页不会自动采样。",
                    Theme.FG_WARN, Theme.BG_BASE, w - 4, true);
            canvas.drawText(x + 2, y + 2,
                    "按 r 执行单次安全采样（连续采样两次后按 d 切换「增长 Diff」排查内存泄漏）",
                    Theme.FG_MUTED, Theme.BG_BASE, w - 4, false);
            return;
        }

        String info = "来源: " + snap.getSourceDescription()
                + " | 总实例:" + snap.getTotalInstances()
                + " | 总占用:" + FormatUtils.formatBytes(snap.getTotalBytes())
                + " | 采样:" + FormatUtils.formatShortTime(snap.getSampleTimeMs());
        canvas.drawText(x + 2, y + 1, info,
                snap.getItems().isEmpty() ? Theme.FG_DANGER : Theme.FG_ACCENT, Theme.BG_BASE, w - 4, true);
        canvas.drawText(x + 2, y + 2,
                "当前视角:[" + (state.isHeapDiffSubView() ? "两次增长 Diff" : "当前占用 Top 类") + "]   "
                        + "(r:重新采样并更新Diff  d:切换 Top类/增长Diff)"
                        + (snap.getNote().isEmpty() ? "" : "  提示:" + snap.getNote()),
                Theme.FG_MUTED, Theme.BG_BASE, w - 4, false);

        int bodyY = y + 4;
        int bodyH = Math.max(4, h - 4);
        canvas.drawBox(x, bodyY, w, bodyH,
                state.isHeapDiffSubView() ? "内存增长 Diff 排行" : "堆对象占用排行", true);
        int innerX = x + 1;
        int innerW = w - 2;
        int rows = Math.max(1, bodyH - 3);

        if (state.isHeapDiffSubView()) {
            if (diff == null || diff.getItems().isEmpty()) {
                canvas.drawText(innerX + 1, bodyY + 2,
                        "尚无对比增量数据：请按 r 再次采样一次以计算两次之间的增长 Diff",
                        Theme.FG_WARN, Theme.BG_BASE, innerW - 2, false);
                return;
            }
            int clsW = Math.max(20, innerW - 38);
            String hdr = DisplayWidthUtils.padRightToWidth("类名", clsW) + " "
                    + DisplayWidthUtils.padLeftToWidth("实例增量", 11) + " "
                    + DisplayWidthUtils.padLeftToWidth("字节增量", 12) + " "
                    + DisplayWidthUtils.padLeftToWidth("当前总占用", 12);
            canvas.drawPaddedText(innerX, bodyY + 1, hdr, Theme.FG_ACCENT, Theme.BG_HEADER, innerW, true);

            List<HeapClassDiffItem> list = diff.getItems();
            int cursor = Math.min(state.getHeapCursor(), list.size() - 1);
            int start = ViewUtils.computeScrollStart(cursor, list.size(), rows);
            for (int i = 0; i < rows && start + i < list.size(); i++) {
                int idx = start + i;
                HeapClassDiffItem item = list.get(idx);
                boolean sel = (idx == cursor);
                String line = DisplayWidthUtils.padRightToWidth(item.getClassName(), clsW) + " "
                        + DisplayWidthUtils.padLeftToWidth((item.getDeltaInstances() >= 0 ? "+" : "") + item.getDeltaInstances(), 11) + " "
                        + DisplayWidthUtils.padLeftToWidth((item.getDeltaBytes() >= 0 ? "+" : "-") + FormatUtils.formatBytes(Math.abs(item.getDeltaBytes())), 12) + " "
                        + DisplayWidthUtils.padLeftToWidth(FormatUtils.formatBytes(item.getAfterBytes()), 12);
                TextColor fg = item.getDeltaBytes() > 1024L * 1024L ? Theme.FG_DANGER
                        : (item.getDeltaBytes() > 0 ? Theme.FG_WARN : Theme.FG_SUCCESS);
                canvas.drawPaddedText(innerX, bodyY + 2 + i, line, fg,
                        sel ? Theme.BG_SELECTED : Theme.BG_BASE, innerW, sel);
            }
        } else {
            List<HeapClassItem> list = snap.getItems();
            int clsW = Math.max(20, innerW - 32);
            String hdr = DisplayWidthUtils.padLeftToWidth("排名", 5) + " "
                    + DisplayWidthUtils.padRightToWidth("类名", clsW) + " "
                    + DisplayWidthUtils.padLeftToWidth("实例数", 12) + " "
                    + DisplayWidthUtils.padLeftToWidth("占用大小", 12);
            canvas.drawPaddedText(innerX, bodyY + 1, hdr, Theme.FG_ACCENT, Theme.BG_HEADER, innerW, true);
            if (list.isEmpty()) {
                canvas.drawText(innerX + 1, bodyY + 2,
                        snap.getNote().isEmpty() ? "直方图为空" : snap.getNote(),
                        Theme.FG_WARN, Theme.BG_BASE, innerW - 2, false);
                return;
            }
            int cursor = Math.min(state.getHeapCursor(), list.size() - 1);
            int start = ViewUtils.computeScrollStart(cursor, list.size(), rows);
            for (int i = 0; i < rows && start + i < list.size(); i++) {
                int idx = start + i;
                HeapClassItem item = list.get(idx);
                boolean sel = (idx == cursor);
                String line = DisplayWidthUtils.padLeftToWidth(String.valueOf(item.getRank()), 5) + " "
                        + DisplayWidthUtils.padRightToWidth(item.getClassName(), clsW) + " "
                        + DisplayWidthUtils.padLeftToWidth(String.valueOf(item.getInstances()), 12) + " "
                        + DisplayWidthUtils.padLeftToWidth(FormatUtils.formatBytes(item.getBytes()), 12);
                canvas.drawPaddedText(innerX, bodyY + 2 + i, line, Theme.FG_NORMAL,
                        sel ? Theme.BG_SELECTED : Theme.BG_BASE, innerW, sel);
            }
        }
    }
}
