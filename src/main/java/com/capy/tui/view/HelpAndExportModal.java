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
        int boxW = Math.min(w - 4,
                (modal == AppState.ModalType.INPUT_APP_PACKAGES || modal == AppState.ModalType.INPUT_CODE_PATHS) ? 78 : 74);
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
                    "全局  ←/→、h/l 或 [/] 切换视图  0-9 直达  Tab 切换列表与详情",
                    "导航  ↑/↓ 或 j/k 移动  PgUp/PgDn 翻页  Home/End 跳至两端",
                    "工作区  o 遥测  z AI 诊断  t AI 对话",
                    "操作  r 刷新  e 导出 HTML  m 命令菜单  u 后台任务  ? 帮助  q 退出",
                    "遥测  Enter 启停  v Agent 参数  a 提交 AI 分析  Esc 返回",
                    "任务  x 取消所选任务  Esc 返回",
                    "AI 弹窗  : 默认只读自动+中高危人工审批(y/YES确认) | n 新会话 | h 历史 | w 导出MD | s 停止",
                    "AI 输入  方向键移动光标  Ctrl+G 换行  Enter 发送  Tab 浏览",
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
            int limit = canvas.drawWrappedLines(x + 2, y + 1, boxW - 4, boxH - 3, lines,
                    state.getModalScroll(), Theme.FG_PRIMARY);
            state.setModalScrollLimit(limit);
            canvas.drawText(x + 2, y + boxH - 2, "↑/↓ 滚动  PgUp/PgDn 翻页  Esc 返回  "
                    + (state.getModalScroll() + 1) + "/" + (limit + 1),
                    Theme.FG_ACCENT, Theme.BG_BASE, boxW - 4, false);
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
        } else if (modal == AppState.ModalType.INPUT_APP_PACKAGES) {
            canvas.drawBox(x, y, boxW, boxH, "设置业务包前缀（多个用逗号分隔，留空恢复自动识别）", true);
            String buf = state.getInputBuffer();
            int maxChars = Math.max(10, boxW - 8);
            String visible = buf.length() > maxChars ? "…" + buf.substring(buf.length() - maxChars + 1) : buf;
            canvas.drawText(x + 2, y + 3, "> " + visible + "_",
                    Theme.FG_ACCENT, Theme.BG_BASE, boxW - 4, true);
            canvas.drawText(x + 2, y + 5, "示例：com.company.order,com.company.pay（支持逗号、分号或空格分隔）",
                    Theme.FG_PRIMARY, Theme.BG_MODAL, boxW - 4, false);
            canvas.drawText(x + 2, y + 7, "Enter 保存生效 | 留空回车恢复自动识别 | Backspace 删除 | Esc 返回",
                    Theme.FG_MUTED, Theme.BG_MODAL, boxW - 4, false);
        } else if (modal == AppState.ModalType.INPUT_CODE_PATHS) {
            canvas.drawBox(x, y, boxW, boxH, "设置反编译代码路径（JAR/目录，多个用逗号分隔）", true);
            String buf = state.getInputBuffer();
            int maxChars = Math.max(10, boxW - 8);
            String visible = buf.length() > maxChars ? "…" + buf.substring(buf.length() - maxChars + 1) : buf;
            canvas.drawText(x + 2, y + 3, "> " + visible + "_",
                    Theme.FG_ACCENT, Theme.BG_BASE, boxW - 4, true);
            canvas.drawText(x + 2, y + 5, "示例：/opt/app/pay-service.jar,/opt/app/lib（支持 Spring Boot Fat JAR）",
                    Theme.FG_PRIMARY, Theme.BG_MODAL, boxW - 4, false);
            canvas.drawText(x + 2, y + 7, "Enter 保存（留空时仅分析遥测） | Backspace 删除 | Esc 返回",
                    Theme.FG_MUTED, Theme.BG_MODAL, boxW - 4, false);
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
