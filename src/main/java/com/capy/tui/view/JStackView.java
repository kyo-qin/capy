package com.capy.tui.view;

import com.googlecode.lanterna.TextColor;
import com.capy.model.LockReference;
import com.capy.model.ThreadDumpSnapshot;
import com.capy.model.ThreadInfo;
import com.capy.model.ThreadPoolSummary;
import com.capy.tui.AppState;
import com.capy.tui.RenderCanvas;
import com.capy.tui.Theme;
import com.capy.util.DisplayWidthUtils;
import com.capy.util.FormatUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * [3] JStack 解析与线程池健康画像视图（支持状态过滤、搜索、加入对比池、view 只读离线导入）。
 */
public final class JStackView {

    private JStackView() {
    }

    public static void render(RenderCanvas canvas, AppState state, int x, int y, int w, int h) {
        if (state.getSelectedProcess() == null) {
            ViewUtils.drawEmptyHint(canvas, x, y, w, h, "[3] JStack 解析", "请先在 [1] 应用发现 页锁定目标进程");
            return;
        }
        ThreadDumpSnapshot dump = state.getThreadDump();
        if (dump == null) {
            String hint = state.isReadOnlyMode()
                    ? "view 只读模式无法在线 Attach：按 i 导入属主导出的堆栈文件，或让属主执行 jstack -l "
                    + state.getSelectedProcess().getPid()
                    : "正在采集或尚无快照（按 r 采集 JStack，按 i 可导入离线堆栈文件）";
            ViewUtils.drawEmptyHint(canvas, x, y, w, h, "[3] JStack 解析", hint);
            return;
        }

        // 顶部状态统计条
        canvas.drawPanel(x, y, w, 4, "JStack 概览 [" + dump.getSourceDescription() + "]", false);
        String stats = "线程总数 " + dump.getTotalThreads()
                + "  死锁 " + dump.getDeadlocks().size()
                + "  BLOCKED:" + dump.getBlockedCount()
                + "  RUNNABLE:" + dump.getRunnableCount()
                + "  WAITING:" + dump.getWaitingCount()
                + "  TIMED_WAITING:" + dump.getTimedWaitingCount();
        canvas.drawText(x + 2, y + 1, stats,
                dump.getDeadlocks().isEmpty() ? Theme.FG_ACCENT : Theme.FG_DANGER, Theme.BG_BASE, w - 4, true);

        String subMode = state.isJstackPoolSubView() ? "线程池健康画像" : "线程明细";
        String stLabel = state.getJstackStateFilter() == null ? "全部" : state.getJstackStateFilter().getDisplayName();
        canvas.drawText(x + 2, y + 2,
                subMode + "  状态 " + stLabel + "  采样 " + FormatUtils.formatShortTime(dump.getSampleTimeMs())
                        + (state.getJstackFilter().isEmpty() ? "" : "  关键字:" + state.getJstackFilter()),
                Theme.FG_MUTED, Theme.BG_BASE, w - 4, false);

        if (state.isJstackPoolSubView()) {
            renderThreadPools(canvas, state, dump, x, y + 4, w, h - 4);
            return;
        }

        ViewUtils.SplitLayout layout = ViewUtils.computeSplit(canvas, x, y + 4, w, h - 4, state.isDetailFocus());
        List<ThreadInfo> threads = ViewUtils.filterThreads(state);
        canvas.drawPanel(layout.leftX, layout.leftY, layout.leftW, layout.leftH,
                "线程列表 (" + threads.size() + ")", !state.isDetailFocus());

        int innerX = layout.leftX + 1;
        int innerW = layout.leftW - 2;
        int listRows = Math.max(1, layout.leftH - 3);
        if (threads.isEmpty()) {
            canvas.drawText(innerX + 1, layout.leftY + 2, "无匹配线程", Theme.FG_WARN, Theme.BG_BASE, innerW - 2, false);
        } else {
            int cursor = Math.min(state.getJstackCursor(), threads.size() - 1);
            int start = ViewUtils.computeScrollStart(cursor, threads.size(), listRows);
            for (int i = 0; i < listRows && start + i < threads.size(); i++) {
                int idx = start + i;
                ThreadInfo ti = threads.get(idx);
                boolean sel = (idx == cursor);
                String st = DisplayWidthUtils.padRightToWidth(ti.getState().getDisplayName(), 13);
                String nid = DisplayWidthUtils.padRightToWidth(ti.getNidHex(), 8);
                int nameW = Math.max(8, innerW - 26);
                String row = (sel && !state.isDetailFocus() ? "> " : "  ") + st + " " + nid + " "
                        + DisplayWidthUtils.padRightToWidth(ti.getName(), nameW);
                TextColor fg = stateColor(ti.getState());
                TextColor bg = sel && !state.isDetailFocus() ? Theme.BG_SELECTED : Theme.BG_BASE;
                canvas.drawPaddedText(innerX, layout.leftY + 1 + i, row, fg, bg, innerW, sel);
            }
        }

        canvas.drawPanel(layout.rightX, layout.rightY, layout.rightW, layout.rightH, "完整堆栈与持锁明细", state.isDetailFocus());
        if (!threads.isEmpty()) {
            ThreadInfo selThread = threads.get(Math.min(state.getJstackCursor(), threads.size() - 1));
            List<String> detailLines = buildThreadDetailLines(selThread);
            int limit = canvas.drawWrappedLines(
                    layout.rightX + 2, layout.rightY + 1, layout.rightW - 4, layout.rightH - 2,
                    detailLines, state.getJstackDetailScroll(), Theme.FG_NORMAL);
            if (state.isDetailFocus() && state.getJstackDetailScroll() > limit) {
                state.setJstackDetailScroll(limit);
            }
        }
    }

    private static void renderThreadPools(
            RenderCanvas canvas, AppState state, ThreadDumpSnapshot dump, int x, int y, int w, int h) {
        List<ThreadPoolSummary> pools = dump.getThreadPools();
        String title = "线程池健康画像 (" + pools.size() + " 组，按总数降序)";
        canvas.drawPanel(x, y, w, h, title, true);
        int innerX = x + 1;
        int innerW = w - 2;
        int nameW = Math.max(18, (int) (innerW * 0.30));
        int frameW = Math.max(16, innerW - nameW - 42);
        String hdr = DisplayWidthUtils.padRightToWidth("线程池模式", nameW) + " "
                + DisplayWidthUtils.padLeftToWidth("总数", 5) + " "
                + DisplayWidthUtils.padLeftToWidth("RUN", 5) + " "
                + DisplayWidthUtils.padLeftToWidth("BLK", 5) + " "
                + DisplayWidthUtils.padLeftToWidth("WAIT", 5) + " "
                + DisplayWidthUtils.padLeftToWidth("繁忙%", 7) + "  "
                + DisplayWidthUtils.padRightToWidth("代表栈顶", frameW);
        canvas.drawPaddedText(innerX, y + 1, hdr, Theme.FG_ACCENT, Theme.BG_HEADER, innerW, true);

        int rows = Math.max(1, h - 4);
        int cursor = Math.min(state.getJstackCursor(), Math.max(0, pools.size() - 1));
        int start = ViewUtils.computeScrollStart(cursor, pools.size(), rows);
        for (int i = 0; i < rows && start + i < pools.size(); i++) {
            int idx = start + i;
            ThreadPoolSummary p = pools.get(idx);
            boolean sel = (idx == cursor);
            String line = DisplayWidthUtils.padRightToWidth(p.getPoolPattern(), nameW) + " "
                    + DisplayWidthUtils.padLeftToWidth(String.valueOf(p.getTotalCount()), 5) + " "
                    + DisplayWidthUtils.padLeftToWidth(String.valueOf(p.getRunnableCount()), 5) + " "
                    + DisplayWidthUtils.padLeftToWidth(String.valueOf(p.getBlockedCount()), 5) + " "
                    + DisplayWidthUtils.padLeftToWidth(String.valueOf(p.getWaitingCount() + p.getTimedWaitingCount()), 5) + " "
                    + DisplayWidthUtils.padLeftToWidth(FormatUtils.formatPercent(p.getBusyPercent()), 7) + "  "
                    + DisplayWidthUtils.padRightToWidth(p.getSampleTopFrame(), frameW);
            TextColor fg = (p.getTotalCount() >= 10 && p.getBusyPercent() >= 85.0) ? Theme.FG_WARN : Theme.FG_NORMAL;
            canvas.drawPaddedText(innerX, y + 2 + i, line, fg, sel && !state.isDetailFocus() ? Theme.BG_SELECTED : Theme.BG_BASE, innerW, sel);
        }
    }

    public static List<String> buildThreadDetailLines(ThreadInfo t) {
        List<String> lines = new ArrayList<String>();
        lines.add("\"" + t.getName() + "\" " + (t.isDaemon() ? "daemon " : "")
                + "tid=" + t.getTidHex() + " nid=" + t.getNidHex());
        lines.add("状态: " + t.getState().getDisplayName()
                + (t.getStateDetail().isEmpty() ? "" : " (" + t.getStateDetail() + ")")
                + (t.getCpuMs() >= 0 ? " | cpu=" + FormatUtils.formatDouble(t.getCpuMs(), 1) + "ms" : ""));
        if (!t.getLockReferences().isEmpty()) {
            lines.add("锁引用:");
            for (int i = 0; i < t.getLockReferences().size(); i++) {
                LockReference lr = t.getLockReferences().get(i);
                lines.add("  - " + lr.getAction().getLabel() + " <" + lr.getLockAddress()
                        + "> (" + lr.getLockClassName() + ")");
            }
        }
        lines.add("调用堆栈:");
        if (t.getStackFrames().isEmpty()) {
            lines.add("  (无 Java 堆栈帧)");
        } else {
            for (int i = 0; i < t.getStackFrames().size(); i++) {
                lines.add("  at " + t.getStackFrames().get(i));
            }
        }
        return lines;
    }

    private static TextColor stateColor(ThreadInfo.ThreadState st) {
        switch (st) {
            case RUNNABLE:
                return Theme.FG_SUCCESS;
            case BLOCKED:
                return Theme.FG_DANGER;
            case WAITING:
            case TIMED_WAITING:
                return Theme.FG_WARN;
            default:
                return Theme.FG_MUTED;
        }
    }
}
