package com.capy.tui.view;

import com.capy.tui.AppState;
import com.capy.tui.RenderCanvas;
import com.capy.tui.Theme;
import com.capy.tui.TuiTasks;
import com.googlecode.lanterna.TextColor;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class WorkspaceOverlay {

    public static final class Command {
        public final char key;
        public final String label;

        private Command(char key, String label) {
            this.key = key;
            this.label = label;
        }
    }

    private WorkspaceOverlay() {
    }

    public static List<Command> commands(AppState state) {
        List<Command> commands = new ArrayList<Command>();
        add(commands, '?', "按键帮助");
        add(commands, 'u', "查看后台任务");
        AppState.ModalType context = state.getUtilityParent();
        if (context == AppState.ModalType.OTLP_CAPTURE) {
            add(commands, '\n', "启动或停止接收端");
            add(commands, 'v', "查看 Agent 参数");
            add(commands, 'w', "保存 Agent 参数");
            add(commands, 'b', "开启或关闭 Web");
            add(commands, 'p', "设置业务包");
            add(commands, 'c', "设置代码路径");
            add(commands, 'r', "生成遥测报告");
            if (!state.isOtlpAiRunning()) {
                add(commands, 'a', "提交 AI 压测分析");
            }
        } else if (context == AppState.ModalType.AI_CHAT || context == AppState.ModalType.AI_DIAGNOSIS) {
            add(commands, 'r', "重试 AI");
            add(commands, 'w', "导出 Markdown");
            add(commands, 'f', "跟随最新消息");
            if (context == AppState.ModalType.AI_CHAT) {
                add(commands, 'n', "新会话");
                add(commands, 'h', "会话历史");
            }
        } else {
            add(commands, 'o', "打开遥测采集");
            add(commands, 'z', "打开 AI 诊断");
            add(commands, 't', "打开 AI 对话");
            add(commands, 'r', "刷新或采集");
            add(commands, 'e', "导出 HTML");
            int tab = state.getActiveTab();
            if (tab == 0 || tab == 2 || tab == 7) {
                add(commands, '/', "过滤当前列表");
            }
            if (tab == 2 || tab == 5) {
                add(commands, 'i', "导入离线 JStack");
            }
            if (tab == 0) {
                add(commands, 's', "切换进程排序");
            } else if (tab == 2) {
                add(commands, 'v', "切换线程明细与线程池");
                add(commands, 'f', "按线程状态过滤");
                add(commands, 'a', "将快照加入堆栈对比");
            } else if (tab == 4) {
                add(commands, 'a', "切换空闲条件等待");
            } else if (tab == 7) {
                add(commands, 'v', "切换网络聚合维度");
                add(commands, 'p', "指定网络监听端口");
            } else if (tab == 8) {
                add(commands, 'd', "切换堆直方图与增长对比");
            }
            if (tab == 5) {
                add(commands, 'c', "连续采集堆栈");
                add(commands, 's', "追加堆栈快照");
            }
            if (tab == 6) {
                add(commands, ' ', "开启或暂停 GC 录制");
            }
            for (int i = 0; i < AppState.TAB_TITLES.length; i++) {
                add(commands, (char) ('0' + (i + 1) % 10), AppState.TAB_TITLES[i].substring(3));
            }
        }
        String query = state.getInputBuffer().trim().toLowerCase(Locale.ROOT);
        commands.removeIf(command -> !command.label.toLowerCase(Locale.ROOT).contains(query)
                && !String.valueOf(command.key).equals(query));
        return commands;
    }

    private static void add(List<Command> commands, char key, String label) {
        commands.add(new Command(key, label));
    }

    public static void render(RenderCanvas canvas, AppState state) {
        int w = Math.min(82, canvas.getWidth() - 2);
        int h = Math.min(21, canvas.getHeight() - 2);
        int x = (canvas.getWidth() - w) / 2;
        int y = (canvas.getHeight() - h) / 2;
        boolean tasks = state.getActiveModal() == AppState.ModalType.TASKS;
        canvas.drawBox(x, y, w, h, tasks ? "后台任务" : "命令菜单", true);
        if (tasks) {
            renderTasks(canvas, state, x + 2, y + 2, w - 4, h - 6);
        } else {
            renderCommands(canvas, state, x + 2, y + 2, w - 4, h - 5);
        }
    }

    private static void renderCommands(RenderCanvas canvas, AppState state, int x, int y, int w, int rows) {
        List<Command> commands = commands(state);
        canvas.drawPaddedText(x, y, "/ " + state.getInputBuffer() + "_", Theme.FG_PRIMARY, Theme.BG_HEADER, w, false);
        int visible = rows - 1;
        int selected = Math.min(state.getCommandCursor(), Math.max(0, commands.size() - 1));
        int start = ViewUtils.computeScrollStart(selected, commands.size(), visible);
        if (commands.isEmpty()) {
            canvas.drawText(x, y + 1, "没有匹配的命令", Theme.FG_MUTED, Theme.BG_BASE, w, false);
        }
        for (int i = start; i < commands.size() && i - start < visible; i++) {
            Command command = commands.get(i);
            String key = command.key == '\n' ? "Enter" : command.key == ' ' ? "Space" : String.valueOf(command.key);
            drawRow(canvas, x, y + 1 + i - start, w, i == selected, key + "  " + command.label, Theme.FG_NORMAL);
        }
        canvas.drawText(x, y + rows + 1, "Enter 执行  ↑/↓ 选择  Esc 返回", Theme.FG_ACCENT, Theme.BG_BASE, w, false);
    }

    private static void renderTasks(RenderCanvas canvas, AppState state, int x, int y, int w, int rows) {
        List<TuiTasks.Task> tasks = state.getTasks().snapshot();
        int selected = Math.max(0, tasks.indexOf(state.getSelectedTask()));
        TuiTasks.Task item = tasks.isEmpty() ? null : tasks.get(selected);
        int start = ViewUtils.computeScrollStart(selected, tasks.size(), rows);
        if (item == null) {
            canvas.drawText(x, y, "没有后台任务", Theme.FG_MUTED, Theme.BG_BASE, w, false);
        } else {
            for (int i = start; i < tasks.size() && i - start < rows; i++) {
                TuiTasks.Task task = tasks.get(i);
                drawRow(canvas, x, y + i - start, w, i == selected, task.getSummary(), statusColor(task.getStatus()));
            }
            canvas.drawText(x, y + rows, (selected + 1) + "/" + tasks.size() + "  " + item.getDetail(),
                    Theme.FG_PRIMARY, Theme.BG_BASE, w, false);
        }
        String actions = (item != null && item.canCancel() ? "x 取消任务  " : "")
                + (item != null && item.canOpenSession() ? "Enter 会话  " : "") + "↑/↓ 选择  Esc 返回";
        canvas.drawText(x, y + rows + 2, actions, Theme.FG_ACCENT, Theme.BG_BASE, w, false);
    }

    public static TextColor statusColor(TuiTasks.Status status) {
        switch (status) {
            case FAILED:
                return Theme.FG_DANGER;
            case PARTIAL:
                return Theme.FG_WARN;
            case DONE:
                return Theme.FG_SUCCESS;
            case RUNNING:
            case CANCELLING:
                return Theme.FG_ACCENT;
            default:
                return Theme.FG_MUTED;
        }
    }

    private static void drawRow(RenderCanvas canvas, int x, int y, int w, boolean selected, String text, TextColor color) {
        canvas.drawPaddedText(x, y, (selected ? "> " : "  ") + text, selected ? Theme.FG_PRIMARY : color,
                selected ? Theme.BG_SELECTED : Theme.BG_BASE, w, selected);
    }
}
