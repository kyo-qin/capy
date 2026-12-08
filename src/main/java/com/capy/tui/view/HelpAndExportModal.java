package com.capy.tui.view;

import com.googlecode.lanterna.TextColor;
import com.capy.tui.AppState;
import com.capy.tui.RenderCanvas;
import com.capy.tui.Theme;

import java.util.Arrays;
import java.util.List;

/**
 * 快捷键帮助与单文件离线 HTML 导出弹窗渲染器。
 */
public final class HelpAndExportModal {

    private HelpAndExportModal() {
    }

    public static void render(RenderCanvas canvas, AppState state) {
        AppState.ModalType modal = state.getActiveModal();
        if (modal == AppState.ModalType.NONE) {
            return;
        }
        if (modal == AppState.ModalType.AI_DIAGNOSIS || modal == AppState.ModalType.AI_CHAT) {
            AiDiagnosisModal.render(canvas, state);
            return;
        }
        if (modal == AppState.ModalType.OTLP_CAPTURE) {
            OtlpCaptureModal.render(canvas, state);
            return;
        }
        int w = canvas.getWidth();
        int h = canvas.getHeight();
        int boxW = Math.min(w - 4, 74);
        int boxH = Math.min(h - 4, modal == AppState.ModalType.HELP ? 20 : 14);
        if (boxW < 30 || boxH < 8) {
            return;
        }
        int x = (w - boxW) / 2;
        int y = (h - boxH) / 2;

        canvas.fillRect(x, y, boxW, boxH, Theme.BG_MODAL);
        if (modal == AppState.ModalType.HELP) {
            canvas.drawBox(x, y, boxW, boxH, "Capy 快捷键帮助 (Esc 关闭)", true);
            List<String> lines = Arrays.asList(
                    "全局: ←/→ (或 h/l, [/]) 左右切换视图 | 0-9 直达视图 | Tab 切换列表/详情焦点",
                    "      ↑/↓ (或 j/k) 选择与滚动 | r 刷新 | e 导出HTML | I AI诊断 | C AI对话 | O 遥测 | ? 帮助 | q 退出",
                    "AI 弹窗  : 默认只读自动+中高危人工审批(y/YES确认) | n 新会话 | h 历史 | w 导出MD | s 停止",
                    "[0]容量调优: 评估各VM堆/GC/Meta参数并给推荐值 | Enter 锁定/取消锁定目标",
                    "[1]应用发现: Enter 锁定/取消锁定目标 | s 切换排序(CPU/均CPU/MEM/PID) | / 过滤",
                    "[2]一键体检: r 重新扫描全维度风险 | Enter 直达选中风险对应视图",
                    "[3]JStack  : v 切换线程池健康画像 | f 状态过滤 | / 搜索 | a 加入对比 | i 导入离线堆栈",
                    "[5]锁分析  : a 切换是否显示线程池等空闲条件等待",
                    "[6]堆栈对比: c 连续采集3帧 | s 追加1帧 | i 导入离线堆栈 | v 切热点方法 | x 清空",
                    "[7]GC采样  : Space 开启/暂停后台持续录制(切页不中断) | r 单次 | x 清空",
                    "[8]网络聚合: v 切换四维视图(下游目标/上游IP/监听端口/明细) | p 指定过滤端口",
                    "[9]堆直方图: r 手动安全采样(绝不触发Full GC) | d 切换 Top类 / 增长Diff"
            );
            canvas.drawWrappedLines(x + 2, y + 1, boxW - 4, boxH - 2, lines, 0, Theme.FG_PRIMARY);
        } else if (modal == AppState.ModalType.EXPORT) {
            canvas.drawBox(x, y, boxW, boxH, "导出单文件离线 HTML 巡检报告", true);
            String target = state.getSelectedProcess() == null
                    ? "(请先选择目标 Java 进程)"
                    : state.getSelectedProcess().getAppName() + " (PID " + state.getSelectedProcess().getPid() + ")";
            canvas.drawText(x + 2, y + 2, "目标应用: " + target, Theme.FG_ACCENT, Theme.BG_MODAL, boxW - 4, true);
            canvas.drawText(x + 2, y + 4,
                    "[m] 采集模式: " + (state.isExportFullMode()
                            ? "完整新鲜体检导出（重新全量采集含多次堆栈对比）"
                            : "快速导出（复用已有采样并自动补采缺失轻量项）"),
                    Theme.FG_PRIMARY, Theme.BG_MODAL, boxW - 4, false);
            canvas.drawText(x + 2, y + 5,
                    "[k] 敏感脱敏: " + (state.isExportMaskSensitive()
                            ? "已开启（password/secret/token 替换为 ******）"
                            : "已关闭（保留原始启动参数）"),
                    Theme.FG_PRIMARY, Theme.BG_MODAL, boxW - 4, false);
            canvas.drawText(x + 2, y + 7,
                    "输出目录: " + state.getConfig().getExportDir(),
                    Theme.FG_MUTED, Theme.BG_MODAL, boxW - 4, false);
            canvas.drawText(x + 2, y + 9,
                    "按 Enter 立即生成 HTML 报告 | m 切模式 | k 切脱敏 | Esc 取消",
                    Theme.FG_SUCCESS, Theme.BG_MODAL, boxW - 4, true);
        } else {
            String title = modal == AppState.ModalType.INPUT_FILTER ? "输入过滤关键字 (Enter确认 / Esc取消)"
                    : (modal == AppState.ModalType.INPUT_OFFLINE_JSTACK
                    ? "输入离线 JStack 文件路径 (多个用逗号分隔)"
                    : "输入服务监听端口号 (供 view 只读网络过滤)");
            canvas.drawBox(x, y, boxW, boxH, title, true);
            canvas.drawText(x + 2, y + 3, "> " + state.getInputBuffer() + "_",
                    Theme.FG_ACCENT, Theme.BG_BASE, boxW - 4, true);
            canvas.drawText(x + 2, y + 6, "Enter 确认应用 | Backspace 删除 | Esc 取消",
                    Theme.FG_MUTED, Theme.BG_MODAL, boxW - 4, false);
        }
    }
}
