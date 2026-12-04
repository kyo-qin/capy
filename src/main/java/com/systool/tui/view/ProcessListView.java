package com.systool.tui.view;

import com.googlecode.lanterna.TextColor;
import com.systool.model.GcSamplePoint;
import com.systool.model.JavaProcessInfo;
import com.systool.model.ProcessDeepResource;
import com.systool.model.SystemHealthSnapshot;
import com.systool.tui.AppState;
import com.systool.tui.RenderCanvas;
import com.systool.tui.Theme;
import com.systool.util.DisplayWidthUtils;
import com.systool.util.FormatUtils;
import com.systool.util.OsDetector;
import com.systool.util.SensitiveArgMasker;

import java.util.ArrayList;
import java.util.List;

/**
 * [1] 应用发现与资源展示视图（支持排序/过滤/锁定与选中进程深度资源展示）。
 */
public final class ProcessListView {

    private ProcessListView() {
    }

    public static void render(RenderCanvas canvas, AppState state, int x, int y, int w, int h) {
        ViewUtils.SplitLayout layout = ViewUtils.computeSplit(x, y, w, h);
        List<JavaProcessInfo> list = ViewUtils.filterAndSortProcesses(state);

        String leftTitle = "Java 应用列表 (" + list.size() + ") [排序:" + state.getProcessSortMode().getLabel() + "]"
                + (state.getProcessFilter().isEmpty() ? "" : " [过滤:" + state.getProcessFilter() + "]");
        canvas.drawBox(layout.leftX, layout.leftY, layout.leftW, layout.leftH, leftTitle, !state.isDetailFocus());

        int innerX = layout.leftX + 1;
        int innerW = layout.leftW - 2;
        int rowY = layout.leftY + 1;

        String header = formatRow("PID", "属主", "应用名称", "CPU%", "均CPU", "RSS内存", "线程", "运行", innerW);
        canvas.drawPaddedText(innerX, rowY, header, Theme.FG_ACCENT, Theme.BG_HEADER, innerW, true);
        rowY++;

        int listRows = Math.max(1, layout.leftH - 4);
        if (list.isEmpty()) {
            canvas.drawText(innerX + 1, rowY + 1, "未发现匹配的本地 Java 进程（按 r 刷新）", Theme.FG_WARN, Theme.BG_BASE, innerW - 2, false);
        } else {
            int cursor = Math.min(state.getProcessCursor(), list.size() - 1);
            int start = ViewUtils.computeScrollStart(cursor, list.size(), listRows);
            for (int i = 0; i < listRows && start + i < list.size(); i++) {
                int idx = start + i;
                JavaProcessInfo p = list.get(idx);
                boolean selected = (idx == cursor);
                boolean locked = state.isTargetLocked(p.getPid());
                String mark = locked ? "★" : (selected ? ">" : " ");
                String rowText = formatRow(
                        mark + p.getPid(),
                        p.getOwnerUser().isEmpty() ? "-" : p.getOwnerUser(),
                        p.getAppName(),
                        FormatUtils.formatPercent(p.getCpuPercent()),
                        FormatUtils.formatPercent(p.getAvgCpuPercent()),
                        FormatUtils.formatKb(p.getRssKb()),
                        p.getThreadCount() >= 0 ? String.valueOf(p.getThreadCount()) : "-",
                        p.getElapsedTime(),
                        innerW);
                TextColor bg = selected ? Theme.BG_SELECTED : Theme.BG_BASE;
                TextColor fg = locked ? Theme.FG_SUCCESS : (selected ? Theme.FG_PRIMARY : Theme.FG_NORMAL);
                canvas.drawPaddedText(innerX, rowY + i, rowText, fg, bg, innerW, selected || locked);
            }
        }
        JavaProcessInfo focused = list.isEmpty()
                ? state.getSelectedProcess()
                : list.get(Math.min(state.getProcessCursor(), list.size() - 1));
        boolean focusedLocked = focused != null && state.isTargetLocked(focused.getPid());
        String footerHint = focusedLocked
                ? "Enter:取消锁定  2-9/→:诊断视图  I:AI诊断  s:切排序  /:过滤  r:刷新"
                : "Enter:锁定目标  I:AI诊断  s:切排序  /:过滤  r:刷新";
        canvas.drawText(innerX, layout.leftY + layout.leftH - 2,
                footerHint,
                Theme.FG_MUTED, Theme.BG_BASE, innerW, false);

        // 右侧/下方：当前选中进程的深度资源与系统/容器体检详情
        String rightTitle = focused == null
                ? "进程资源详情"
                : ("深度资源与体检 - PID " + focused.getPid() + (focusedLocked ? " [★已锁定]" : ""));
        canvas.drawBox(layout.rightX, layout.rightY, layout.rightW, layout.rightH, rightTitle, state.isDetailFocus());
        if (focused == null) {
            return;
        }

        List<String> lines = buildDetailLines(focused, state);
        canvas.drawWrappedLines(
                layout.rightX + 2,
                layout.rightY + 1,
                layout.rightW - 4,
                layout.rightH - 2,
                lines,
                state.getProcessDetailScroll(),
                Theme.FG_NORMAL);
    }

    private static List<String> buildDetailLines(JavaProcessInfo p, AppState state) {
        List<String> lines = new ArrayList<String>();
        boolean ro = OsDetector.isReadOnlyFor(p.getOwnerUser());
        lines.add("应用名称: " + p.getAppName() + " | 属主: " + (p.getOwnerUser().isEmpty() ? "-" : p.getOwnerUser())
                + (ro ? " [view只读降级]" : ""));
        lines.add("CPU/内存: 实时CPU=" + FormatUtils.formatPercent(p.getCpuPercent())
                + " | 均CPU=" + FormatUtils.formatPercent(p.getAvgCpuPercent())
                + " | RSS=" + FormatUtils.formatKb(p.getRssKb()));
        lines.add("主类/JAR: " + p.getMainClass());
        lines.add("Java路径: " + (p.getExecutablePath().isEmpty() ? "-" : p.getExecutablePath()));
        lines.add("堆与GC  : " + p.getHeapSummary() + " | " + p.getGcCollector()
                + (p.getGcLogPath().isEmpty() ? "" : " | 日志:" + p.getGcLogPath()));
        if (!p.getResourceNote().isEmpty()) {
            lines.add("提示    : " + p.getResourceNote());
        }

        ProcessDeepResource deep = state.getSelectedDeepResource();
        if (deep != null && deep.getPid() == p.getPid()) {
            lines.add("工作目录: " + deep.getWorkingDir());
            SystemHealthSnapshot sys = deep.getSystemHealth();
            if (sys != null) {
                lines.add("系统资源: Swap=" + FormatUtils.formatKb(sys.getVmSwapKb())
                        + " | FD=" + (sys.getFdUsedCount() >= 0 ? sys.getFdUsedCount() : "受限")
                        + "/" + (sys.getFdSoftLimit() == -1L ? "unlimited"
                        : (sys.getFdSoftLimit() > 0 ? String.valueOf(sys.getFdSoftLimit()) : "-"))
                        + " | cgroup限额=" + (sys.getCgroupMemoryLimitKb() > 0
                        ? FormatUtils.formatKb(sys.getCgroupMemoryLimitKb()) : "未限"));
                if (!sys.getJvmConfigIssues().isEmpty()) {
                    lines.add("配置提醒:");
                    for (int i = 0; i < sys.getJvmConfigIssues().size(); i++) {
                        lines.add("  - " + sys.getJvmConfigIssues().get(i));
                    }
                }
            }
            GcSamplePoint heap = deep.getHeapSnapshot();
            if (heap != null) {
                lines.add("实时堆占用: Old/Heap=" + FormatUtils.formatPercent(heap.getOldPct())
                        + ", Eden=" + FormatUtils.formatPercent(heap.getEdenPct())
                        + ", Meta=" + FormatUtils.formatPercent(heap.getMetaspacePct())
                        + " (" + deep.getHeapSourceNote() + ")");
            } else if (!deep.getHeapSourceNote().isEmpty()) {
                lines.add("实时堆占用: " + deep.getHeapSourceNote());
            }
            if (!deep.getListeningPorts().isEmpty()) {
                lines.add("监听端口: " + deep.getListeningPorts());
            }
        } else {
            lines.add("深度资源: 正在按需拉取...");
        }
        lines.add("完整命令(已脱敏): " + SensitiveArgMasker.maskCommandLine(
                p.getCommandLine(), state.isExportMaskSensitive()));
        return lines;
    }

    private static String formatRow(
            String pid, String owner, String app, String cpu, String avgCpu,
            String rss, String th, String etime, int width) {
        // 含属主列总固定宽度：8+1+7+1 + appW + 1+6+1+6+1+9+1+5+1+9 = 57 + appW
        // 较窄时自动省略属主列：8+1 + appW + 1+6+1+6+1+9+1+5+1+9 = 49 + appW
        boolean showOwner = width >= 68;
        int fixed = showOwner ? 57 : 49;
        int appW = Math.max(8, width - fixed);
        StringBuilder sb = new StringBuilder();
        sb.append(DisplayWidthUtils.padRightToWidth(pid, 8)).append(' ');
        if (showOwner) {
            sb.append(DisplayWidthUtils.padRightToWidth(owner, 7)).append(' ');
        }
        sb.append(DisplayWidthUtils.padRightToWidth(app, appW)).append(' ')
                .append(DisplayWidthUtils.padLeftToWidth(cpu, 6)).append(' ')
                .append(DisplayWidthUtils.padLeftToWidth(avgCpu, 6)).append(' ')
                .append(DisplayWidthUtils.padLeftToWidth(rss, 9)).append(' ')
                .append(DisplayWidthUtils.padLeftToWidth(th, 5)).append(' ')
                .append(DisplayWidthUtils.padLeftToWidth(etime, 9));
        return sb.toString();
    }
}
