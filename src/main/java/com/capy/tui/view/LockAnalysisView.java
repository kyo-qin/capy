package com.capy.tui.view;

import com.googlecode.lanterna.TextColor;
import com.capy.model.DeadlockInfo;
import com.capy.model.LockAnalysisResult;
import com.capy.model.LockContentionItem;
import com.capy.model.ThreadInfo;
import com.capy.tui.AppState;
import com.capy.tui.RenderCanvas;
import com.capy.tui.Theme;
import com.capy.util.DisplayWidthUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * [5] 锁分析与死锁检测视图。
 */
public final class LockAnalysisView {

    private LockAnalysisView() {
    }

    public static void render(RenderCanvas canvas, AppState state, int x, int y, int w, int h) {
        if (state.getSelectedProcess() == null) {
            ViewUtils.drawEmptyHint(canvas, x, y, w, h, "[5] 锁分析", "请先在 [1] 应用发现 页锁定目标进程");
            return;
        }
        LockAnalysisResult res = state.getLockAnalysis();
        if (res == null) {
            ViewUtils.drawEmptyHint(canvas, x, y, w, h, "[5] 锁分析",
                    state.isReadOnlyMode() ? "view 只读模式暂无堆栈：请在 [3] JStack 按 i 导入离线堆栈文件" : "尚未采集堆栈（按 r 采集）");
            return;
        }

        // 顶部死锁与建议横幅
        canvas.drawPanel(x, y, w, 4, "锁竞争与死锁概览", false);
        boolean hasDeadlock = !res.getDeadlocks().isEmpty();
        String topMsg = hasDeadlock
                ? "!!! 严重告警：检测到 " + res.getDeadlocks().size() + " 组 JVM 级死锁 !!!"
                : "真实锁竞争: " + res.getContentions().size() + " 处 | BLOCKED 线程: " + res.getTotalBlockedThreads()
                + " | 空闲条件等待: " + res.getConditionWaits().size() + " 处";
        canvas.drawText(x + 2, y + 1, topMsg, hasDeadlock ? Theme.FG_DANGER : Theme.FG_ACCENT, Theme.BG_BASE, w - 4, true);
        canvas.drawText(x + 2, y + 2,
                "当前显示: " + (state.isLockShowConditionWaits() ? "含线程池等空闲条件等待" : "仅真实锁竞争与死锁")
                        + "   (a:切换显示空闲等待  r:刷新堆栈)",
                Theme.FG_MUTED, Theme.BG_BASE, w - 4, false);

        List<LockContentionItem> list = new ArrayList<LockContentionItem>(res.getContentions());
        if (state.isLockShowConditionWaits()) {
            list.addAll(res.getConditionWaits());
        }

        ViewUtils.SplitLayout layout = ViewUtils.computeSplit(canvas, x, y + 4, w, h - 4, state.isDetailFocus());
        canvas.drawPanel(layout.leftX, layout.leftY, layout.leftW, layout.leftH,
                "锁对象列表 (" + list.size() + ")", !state.isDetailFocus());
        int innerX = layout.leftX + 1;
        int innerW = layout.leftW - 2;
        int rows = Math.max(1, layout.leftH - 3);

        if (list.isEmpty()) {
            canvas.drawText(innerX + 1, layout.leftY + 2, "未发现真实锁竞争阻塞", Theme.FG_SUCCESS, Theme.BG_BASE, innerW - 2, false);
        } else {
            int cursor = Math.min(state.getLockCursor(), list.size() - 1);
            int start = ViewUtils.computeScrollStart(cursor, list.size(), rows);
            for (int i = 0; i < rows && start + i < list.size(); i++) {
                int idx = start + i;
                LockContentionItem item = list.get(idx);
                boolean sel = (idx == cursor);
                String tag = item.isDeadlockInvolved() ? "[死锁]" : (item.isConditionWaitOnly() ? "[条件]" : "[竞争]");
                String owner = item.getOwnerThread() == null ? "无持有者" : item.getOwnerThread().getName();
                String line = tag + " 等:" + item.getWaitingCount() + " | " + item.getLockAddress()
                        + " (" + item.getLockClassName() + ") <- " + owner;
                TextColor fg = item.isDeadlockInvolved() ? Theme.FG_DANGER
                        : (item.isConditionWaitOnly() ? Theme.FG_MUTED : Theme.FG_WARN);
                canvas.drawPaddedText(innerX, layout.leftY + 1 + i,
                        DisplayWidthUtils.padRightToWidth(line, innerW), fg,
                        sel && !state.isDetailFocus() ? Theme.BG_SELECTED : Theme.BG_BASE, innerW, sel);
            }
        }

        canvas.drawPanel(layout.rightX, layout.rightY, layout.rightW, layout.rightH, "持有者堆栈与等待者列表", state.isDetailFocus());
        List<String> lines = new ArrayList<String>();
        if (hasDeadlock) {
            lines.add("=== JVM 死锁详情 ===");
            for (int i = 0; i < res.getDeadlocks().size(); i++) {
                DeadlockInfo dl = res.getDeadlocks().get(i);
                lines.add(dl.getRawBlock());
            }
            lines.add("");
        }
        if (!list.isEmpty()) {
            LockContentionItem item = list.get(Math.min(state.getLockCursor(), list.size() - 1));
            lines.add("锁地址: " + item.getLockAddress() + " (" + item.getLockClassName() + ")");
            if (item.getOwnerThread() != null) {
                lines.add("持有线程: " + item.getOwnerThread().getName());
                for (int f = 0; f < Math.min(10, item.getOwnerThread().getStackFrames().size()); f++) {
                    lines.add("  at " + item.getOwnerThread().getStackFrames().get(f));
                }
            } else {
                lines.add("持有线程: 未在快照中匹配到明确持有者");
            }
            lines.add("");
            lines.add("等待/阻塞线程 (" + item.getWaitingCount() + "):");
            for (int wIdx = 0; wIdx < item.getWaitingThreads().size(); wIdx++) {
                ThreadInfo wt = item.getWaitingThreads().get(wIdx);
                lines.add("  - " + wt.getName() + " [" + wt.getState().getDisplayName() + "] " + wt.getTopFrame());
            }
        }
        int limit = canvas.drawWrappedLines(layout.rightX + 2, layout.rightY + 1, layout.rightW - 4, layout.rightH - 2,
                lines, state.getLockDetailScroll(), Theme.FG_NORMAL);
        if (state.isDetailFocus() && state.getLockDetailScroll() > limit) {
            state.setLockDetailScroll(limit);
        }
    }
}
