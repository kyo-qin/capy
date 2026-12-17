package com.capy.tui.view;

import com.googlecode.lanterna.TextColor;
import com.capy.model.HotMethodItem;
import com.capy.model.StackDiffResult;
import com.capy.model.ThreadDiffItem;
import com.capy.model.ThreadDumpSnapshot;
import com.capy.model.ThreadInfo;
import com.capy.tui.AppState;
import com.capy.tui.RenderCanvas;
import com.capy.tui.Theme;
import com.capy.util.DisplayWidthUtils;
import com.capy.util.FormatUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * [6] 多次堆栈对比视图（支持一键连续采集 3 帧、追加帧、view 只读导入多段堆栈、异常线程与跨帧热点方法）。
 */
public final class StackDiffView {

    private StackDiffView() {
    }

    public static void render(RenderCanvas canvas, AppState state, int x, int y, int w, int h) {
        if (state.getSelectedProcess() == null) {
            ViewUtils.drawEmptyHint(canvas, x, y, w, h, "[6] 多次堆栈对比", "请先在 [1] 应用发现 页锁定目标进程");
            return;
        }
        List<ThreadDumpSnapshot> pool = state.getDiffPoolCopy();
        StackDiffResult diff = state.getStackDiffResult();

        canvas.drawPanel(x, y, w, 4, "堆栈对比池 (" + pool.size() + " 帧)", false);
        String topSummary = pool.size() < 2
                ? "当前对比池仅 " + pool.size() + " 帧，至少需要 2 帧才可进行对比"
                : "持续阻塞:" + diff.getStuckBlockedCount()
                + " | 同栈疑似卡死:" + diff.getStuckRunnableCount()
                + " | 状态迁移:" + diff.getStateChangedCount()
                + " | 新增/退出:" + diff.getNewThreadCount() + "/" + diff.getExitedThreadCount();
        canvas.drawText(x + 2, y + 1, topSummary,
                (diff != null && (diff.getStuckBlockedCount() > 0 || diff.getStuckRunnableCount() > 0))
                        ? Theme.FG_WARN : Theme.FG_ACCENT,
                Theme.BG_BASE, w - 4, true);
        canvas.drawText(x + 2, y + 2,
                "子视图:[" + (state.isDiffHotMethodSubView() ? "跨帧热点方法" : "线程变化对比") + "]   "
                        + "(c:连续采集3帧  s:追加1帧  i:导入离线堆栈  v:切子视图  x:清空)",
                Theme.FG_MUTED, Theme.BG_BASE, w - 4, false);

        if (pool.size() < 2 || diff == null) {
            ViewUtils.drawEmptyHint(canvas, x, y + 4, w, h - 4, "等待对比快照",
                    state.isReadOnlyMode()
                            ? "view 只读模式：按 i 导入包含多段堆栈的日志（支持单个文件含多次 Full thread dump）"
                            : "按 c 键自动连续采集 3 帧进行卡死/阻塞对比，或按 s 追加单帧快照");
            return;
        }

        if (state.isDiffHotMethodSubView()) {
            renderHotMethods(canvas, state, diff, x, y + 4, w, h - 4);
            return;
        }

        ViewUtils.SplitLayout layout = ViewUtils.computeSplit(canvas, x, y + 4, w, h - 4, state.isDetailFocus());
        List<ThreadDiffItem> items = diff.getItems();
        canvas.drawPanel(layout.leftX, layout.leftY, layout.leftW, layout.leftH,
                "线程变化排行 (" + items.size() + ")", !state.isDetailFocus());
        int innerX = layout.leftX + 1;
        int innerW = layout.leftW - 2;
        int rows = Math.max(1, layout.leftH - 3);

        int cursor = Math.min(state.getDiffCursor(), Math.max(0, items.size() - 1));
        int start = ViewUtils.computeScrollStart(cursor, items.size(), rows);
        for (int i = 0; i < rows && start + i < items.size(); i++) {
            int idx = start + i;
            ThreadDiffItem item = items.get(idx);
            boolean sel = (idx == cursor);
            int nameW = Math.max(10, innerW - 30);
            String row = DisplayWidthUtils.padRightToWidth("[" + item.getCategory().getLabel() + "]", 14) + " "
                    + DisplayWidthUtils.padRightToWidth(item.getStateSequence(), 13) + " "
                    + DisplayWidthUtils.padRightToWidth(item.getThreadName(), nameW);
            TextColor fg = categoryColor(item.getCategory());
            canvas.drawPaddedText(innerX, layout.leftY + 1 + i, row, fg,
                    sel && !state.isDetailFocus() ? Theme.BG_SELECTED : Theme.BG_BASE, innerW, sel);
        }

        canvas.drawPanel(layout.rightX, layout.rightY, layout.rightW, layout.rightH, "各帧状态与堆栈对比详情", state.isDetailFocus());
        if (!items.isEmpty()) {
            ThreadDiffItem selItem = items.get(cursor);
            List<String> lines = new ArrayList<String>();
            lines.add("线程: " + selItem.getThreadName() + " | 变化类型: " + selItem.getCategory().getLabel());
            lines.add("结论: " + selItem.getSummary());
            for (int f = 0; f < selItem.getFrameSnapshots().size(); f++) {
                ThreadInfo ti = selItem.getFrameSnapshots().get(f);
                lines.add("");
                if (ti == null) {
                    lines.add("--- 第 " + (f + 1) + " 帧: (该帧中线程不存在) ---");
                } else {
                    lines.add("--- 第 " + (f + 1) + " 帧 [" + ti.getState().getDisplayName() + "] ---");
                    int lim = Math.min(8, ti.getStackFrames().size());
                    for (int k = 0; k < lim; k++) {
                        lines.add("  at " + ti.getStackFrames().get(k));
                    }
                }
            }
            int limit = canvas.drawWrappedLines(layout.rightX + 2, layout.rightY + 1, layout.rightW - 4, layout.rightH - 2,
                    lines, state.getDiffDetailScroll(), Theme.FG_NORMAL);
            if (state.isDetailFocus() && state.getDiffDetailScroll() > limit) {
                state.setDiffDetailScroll(limit);
            }
        }
    }

    private static void renderHotMethods(
            RenderCanvas canvas, AppState state, StackDiffResult diff, int x, int y, int w, int h) {
        List<HotMethodItem> methods = diff.getHotMethods();
        canvas.drawPanel(x, y, w, h, "跨帧活跃栈顶热点方法 (" + methods.size() + ")", true);
        int innerX = x + 1;
        int innerW = w - 2;
        int methodW = Math.max(20, innerW - 24);
        String hdr = DisplayWidthUtils.padRightToWidth("方法签名", methodW) + " "
                + DisplayWidthUtils.padLeftToWidth("命中", 6) + " "
                + DisplayWidthUtils.padLeftToWidth("占比", 7) + " "
                + DisplayWidthUtils.padLeftToWidth("线程数", 7);
        canvas.drawPaddedText(innerX, y + 1, hdr, Theme.FG_ACCENT, Theme.BG_HEADER, innerW, true);

        int rows = Math.max(1, h - 4);
        int cursor = Math.min(state.getDiffCursor(), Math.max(0, methods.size() - 1));
        int start = ViewUtils.computeScrollStart(cursor, methods.size(), rows);
        for (int i = 0; i < rows && start + i < methods.size(); i++) {
            int idx = start + i;
            HotMethodItem hm = methods.get(idx);
            boolean sel = (idx == cursor);
            String line = DisplayWidthUtils.padRightToWidth(hm.getMethodSignature(), methodW) + " "
                    + DisplayWidthUtils.padLeftToWidth(String.valueOf(hm.getHitCount()), 6) + " "
                    + DisplayWidthUtils.padLeftToWidth(FormatUtils.formatPercent(hm.getPercentage()), 7) + " "
                    + DisplayWidthUtils.padLeftToWidth(String.valueOf(hm.getThreadCount()), 7);
            canvas.drawPaddedText(innerX, y + 2 + i, line, Theme.FG_NORMAL,
                    sel && !state.isDetailFocus() ? Theme.BG_SELECTED : Theme.BG_BASE, innerW, sel);
        }
    }

    private static TextColor categoryColor(ThreadDiffItem.ChangeCategory cat) {
        switch (cat) {
            case STUCK_BLOCKED:
                return Theme.FG_DANGER;
            case STUCK_RUNNABLE:
                return Theme.FG_WARN;
            case STATE_CHANGED:
                return Theme.FG_ACCENT;
            case NEW_THREAD:
                return Theme.FG_SUCCESS;
            default:
                return Theme.FG_MUTED;
        }
    }
}
