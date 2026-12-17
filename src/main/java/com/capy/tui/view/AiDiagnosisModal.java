package com.capy.tui.view;

import com.googlecode.lanterna.TextColor;
import com.capy.ai.AiDiagnosisSession;
import com.capy.ai.PendingToolApproval;
import com.capy.ai.ToolRiskLevel;
import com.capy.config.AiConfig;
import com.capy.tui.AppState;
import com.capy.tui.RenderCanvas;
import com.capy.tui.Theme;
import com.capy.util.DisplayWidthUtils;
import com.capy.util.FormatUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * AI 辅助流式诊断与多轮咨询弹窗渲染器（支持诊断追问、自由多轮对话、流式输出与底部实时输入）。
 */
public final class AiDiagnosisModal {

    private AiDiagnosisModal() {
    }

    public static void render(RenderCanvas canvas, AppState state) {
        int w = canvas.getWidth();
        int h = canvas.getHeight();
        int boxW = w - 2;
        int boxH = h - 2;
        if (boxW < 36 || boxH < 10) {
            return;
        }
        int x = (w - boxW) / 2;
        int y = (h - boxH) / 2;

        boolean isFreeChat = state.getActiveModal() == AppState.ModalType.AI_CHAT;
        if (isFreeChat && state.isAiChatHistoryView()) {
            renderChatHistoryModal(canvas, state, x, y, boxW, boxH);
            return;
        }
        AiConfig aiConfig = state.getConfig().getAiConfig();
        AiDiagnosisSession session = isFreeChat ? state.getAiChatSession() : state.getAiSession();
        AiDiagnosisSession.Snapshot snap = session == null ? null : session.snapshot();

        String statusTag;
        if (!aiConfig.isConfigured()) {
            statusTag = "未配置Key";
        } else if (snap == null) {
            statusTag = "就绪";
        } else {
            statusTag = snap.getStatus().getLabel();
        }

        int turns = snap == null ? 0 : snap.getTurnCount();
        String title;
        if (isFreeChat) {
            int totalSessions = state.getAiChatSessionCount();
            String sessionTag = "";
            if (snap != null) {
                sessionTag = totalSessions > 1
                        ? " [会话#" + snap.getSequenceNo() + "/共" + totalSessions + "]"
                        : " [会话#" + snap.getSequenceNo() + "]";
            }
            title = "AI 多轮对话" + sessionTag + " [" + aiConfig.getModel() + "] [" + statusTag + "]"
                    + (turns > 0 ? " [第" + turns + "轮]" : "");
        } else {
            String targetDesc;
            if (snap != null) {
                targetDesc = snap.getTargetAppName() + " (PID " + snap.getTargetPid() + ")";
            } else if (state.getSelectedProcess() != null) {
                targetDesc = state.getSelectedProcess().getAppName()
                        + " (PID " + state.getSelectedProcess().getPid() + ")";
            } else {
                targetDesc = "未锁定目标";
            }
            title = "AI 辅助诊断 - " + targetDesc + " [" + statusTag + "]"
                    + (turns > 1 ? " [追问第" + turns + "轮]" : "");
        }

        canvas.drawBox(x, y, boxW, boxH, title, true);
        canvas.fillRect(x + 1, y + 1, boxW - 2, boxH - 2, Theme.BG_MODAL);

        int innerX = x + 2;
        int innerW = boxW - 4;

        // 顶部摘要区（2 行信息 + 1 行分隔线）
        String headerLine1;
        if (isFreeChat) {
            String sessionTitle = snap == null ? "新会话" : DisplayWidthUtils.truncateToWidth(snap.getDisplayTitle(), 24);
            headerLine1 = "会话: " + sessionTitle
                    + " | 模型: " + aiConfig.getModel()
                    + " | 接口: " + aiConfig.getEndpointUrl();
        } else {
            String dimsStr = (snap == null || snap.getCollectedDimensions().isEmpty())
                    ? "待收集（已排除堆直方图）"
                    : joinStrings(snap.getCollectedDimensions(), ", ");
            headerLine1 = "模型: " + aiConfig.getModel()
                    + " | 地址: " + aiConfig.getEndpointUrl()
                    + " | 维度: " + dimsStr;
        }
        canvas.drawText(innerX, y + 1, headerLine1, Theme.FG_ACCENT, Theme.BG_MODAL, innerW, false);

        String stageText = snap == null
                ? (isFreeChat ? "输入问题后按 Enter 发送" : "等待启动")
                : snap.getStatusMessage();
        String elapsedText = snap == null ? "0.0s" : FormatUtils.formatDouble(snap.getElapsedMs() / 1000.0, 1) + "s";
        int charCount = snap == null ? 0 : snap.getCharCount();
        String followText = state.isAiModalAutoFollow() ? "跟随底部:开" : "跟随底部:关";
        String focusText = state.isAiInputFocused() ? "焦点:输入框" : "焦点:浏览区";
        String toolText = state.getAiToolMode().getBadgeText();
        String headerLine2 = "阶段: " + stageText
                + " | 耗时: " + elapsedText
                + " | 输出: " + charCount + " 字"
                + " | " + toolText
                + " | " + followText
                + " | " + focusText;

        TextColor stageColor = Theme.FG_PRIMARY;
        if (snap != null && snap.getStatus() == AiDiagnosisSession.Status.FAILED) {
            stageColor = Theme.FG_DANGER;
        } else if (snap != null && snap.getStatus() == AiDiagnosisSession.Status.COMPLETED) {
            stageColor = Theme.FG_SUCCESS;
        } else if (snap != null && snap.isActive()) {
            stageColor = Theme.FG_WARN;
        }
        canvas.drawText(innerX, y + 2, headerLine2, stageColor, Theme.BG_MODAL, innerW, false);
        canvas.drawText(innerX, y + 3, repeatChar('─', innerW), Theme.FG_BORDER, Theme.BG_MODAL, innerW, false);

        PendingToolApproval pending = snap == null ? null : snap.getPendingApproval();
        boolean awaitingApproval = pending != null && !pending.isResolved();
        boolean inputFocused = state.isAiInputFocused();
        String inputRaw = state.getAiInputBuffer();
        String[] inputLines = inputFocused && !awaitingApproval ? inputRaw.split("\n", -1) : null;
        int inputRows = inputLines == null ? 1 : Math.min(inputLines.length, 4);
        int bottomReserveRows = awaitingApproval ? 7 : inputRows + 3;

        // 中部正文区域（根据是否处于审批挂起动态预留底部区域）
        int contentY = y + 4;
        int contentH = Math.max(2, boxH - 4 - bottomReserveRows);
        List<String> displayLines = buildContentLines(isFreeChat, aiConfig, snap, innerW);

        int maxScroll = Math.max(0, displayLines.size() - contentH);
        state.setAiModalLastMaxScroll(maxScroll);
        int offset;
        if (state.isAiModalAutoFollow()) {
            offset = maxScroll;
            state.setAiModalScroll(maxScroll);
        } else {
            offset = Math.max(0, Math.min(state.getAiModalScroll(), maxScroll));
            if (offset != state.getAiModalScroll()) {
                state.setAiModalScroll(offset);
            }
        }

        for (int r = 0; r < contentH && offset + r < displayLines.size(); r++) {
            String line = displayLines.get(offset + r);
            TextColor fg = pickLineColor(line);
            boolean bold = isHeadingLine(line);
            canvas.drawText(innerX, contentY + r, line, fg, Theme.BG_MODAL, innerW, bold);
        }

        // 右侧滚动进度提示
        if (maxScroll > 0 && innerW > 24) {
            String scrollIndicator = " [" + (offset + 1) + "-" + Math.min(displayLines.size(), offset + contentH)
                    + "/" + displayLines.size() + "]";
            int indW = DisplayWidthUtils.displayWidth(scrollIndicator);
            if (indW < innerW) {
                canvas.drawText(x + boxW - 2 - indW, y + 3, scrollIndicator,
                        Theme.FG_MUTED, Theme.BG_MODAL, indW, false);
            }
        }

        if (awaitingApproval) {
            renderApprovalDock(canvas, state, pending, innerX, y + boxH - 7, innerW);
            return;
        }

        // 底部输入区域：分隔线 + 输入框 + 快捷键提示
        int footerY = y + boxH - 2;
        int inputY = footerY - inputRows;
        int sepY = inputY - 1;

        canvas.drawText(innerX, sepY, repeatChar('─', innerW), Theme.FG_BORDER, Theme.BG_MODAL, innerW, false);

        if (inputFocused) {
            renderPrompt(canvas, innerX, inputY, innerW, inputRows, inputLines, state.getAiPromptEditor().getCursor());
        } else if (!inputRaw.isEmpty()) {
            int maxInputCols = Math.max(4, innerW - 4);
            String visibleTail = tailToDisplayWidth(inputRaw, maxInputCols);
            canvas.drawPaddedText(innerX, inputY, "> " + visibleTail + " (按 Tab/Enter 继续编辑)",
                    Theme.FG_NORMAL, Theme.BG_BASE, innerW, false);
        } else {
            String placeholder = isFreeChat
                    ? "> 按 Tab 或 Enter 输入问题（如：排查 CLOSE_WAIT / G1GC 调优参数）..."
                    : "> 按 Tab 或 Enter 输入追问，携带本次诊断上下文继续多轮分析...";
            canvas.drawPaddedText(innerX, inputY, placeholder, Theme.FG_MUTED, Theme.BG_BASE, innerW, false);
        }

        String footer = inputFocused ? "Enter 发送  Ctrl+G 换行  Tab 浏览  Esc 返回"
                : "↑/↓ 滚动  Tab 输入  u 任务  m 菜单  Esc 返回";
        if (inputFocused && innerW >= 66) {
            footer += "  Ctrl+P 菜单";
        }
        if (innerW >= 95) {
            footer = inputFocused && isFreeChat && innerW >= 104 ? footer + "  Ctrl+N 新会话  Ctrl+L 历史"
                    : !inputFocused && isFreeChat ? footer + "  n 新会话  h 历史"
                    : !inputFocused ? footer + "  w 保存" : footer;
        }
        canvas.drawText(innerX, footerY, footer, Theme.FG_MUTED, Theme.BG_MODAL, innerW, false);
    }

    private static void renderPrompt(RenderCanvas canvas, int x, int y, int width, int rows,
                                     String[] lines, int cursor) {
        int cursorLine = 0;
        int cursorIndex = cursor;
        while (cursorIndex > lines[cursorLine].length()) {
            cursorIndex -= lines[cursorLine].length() + 1;
            cursorLine++;
        }
        int startLine = Math.max(0, cursorLine - rows + 1);
        int textWidth = width - 2;
        for (int row = 0; row < rows; row++) {
            int line = startLine + row;
            String text = lines[line];
            if (line != cursorLine) {
                canvas.drawText(x + 2, y + row, text, Theme.FG_PRIMARY, Theme.BG_MODAL, textWidth, false);
                continue;
            }
            String before = DisplayWidthUtils.sanitizeForTerminal(text.substring(0, cursorIndex));
            String left = tailToDisplayWidth(before, textWidth - 2);
            String right = DisplayWidthUtils.sanitizeForTerminal(text.substring(cursorIndex));
            String caret = right.isEmpty() ? " " : right.substring(0, right.offsetByCodePoints(0, 1));
            String prefix = left.length() < before.length() ? "< " : "> ";
            canvas.drawText(x, y + row, prefix, Theme.FG_ACCENT, Theme.BG_MODAL, 2, true);
            canvas.drawText(x + 2, y + row, left + right, Theme.FG_PRIMARY, Theme.BG_MODAL, textWidth, false);
            canvas.drawText(x + 2 + DisplayWidthUtils.displayWidth(left), y + row, caret,
                    Theme.FG_PRIMARY, Theme.BG_SELECTED, 2, true);
        }
        if (lines.length > rows) {
            String position = " [" + (startLine + 1) + "-" + (startLine + rows) + "/" + lines.length + "]";
            int positionWidth = DisplayWidthUtils.displayWidth(position);
            canvas.drawText(x + width - positionWidth, y - 1, position,
                    Theme.FG_MUTED, Theme.BG_MODAL, positionWidth, false);
        }
    }

    private static void renderApprovalDock(
            RenderCanvas canvas,
            AppState state,
            PendingToolApproval pending,
            int innerX,
            int startY,
            int innerW) {
        boolean isHigh = pending.getRiskLevel() == ToolRiskLevel.HIGH;
        TextColor accent = isHigh ? Theme.FG_DANGER : Theme.FG_WARN;
        String headerLabel = isHigh ? "高危运维指令待确认  " : "中危运维指令待确认  ";
        int remainDash = Math.max(2, innerW - DisplayWidthUtils.displayWidth(headerLabel));
        canvas.drawText(innerX, startY, headerLabel + repeatChar('-', remainDash),
                accent, Theme.BG_MODAL, innerW, true);

        canvas.drawPaddedText(innerX, startY + 1,
                "指令: " + pending.getCommandSummary(),
                Theme.FG_PRIMARY, Theme.BG_MODAL, innerW, true);
        canvas.drawPaddedText(innerX, startY + 2,
                "原因: " + pending.getReason(),
                Theme.FG_ACCENT, Theme.BG_MODAL, innerW, false);
        canvas.drawPaddedText(innerX, startY + 3,
                "策略: [" + pending.getRiskLevel().getLabel() + "] " + pending.getPolicyHint(),
                accent, Theme.BG_MODAL, innerW, false);

        if (isHigh) {
            String typed = tailToDisplayWidth(state.getAiApprovalInputBuffer(), Math.max(4, innerW - 36));
            canvas.drawPaddedText(innerX, startY + 4,
                    "高危确认> " + typed + "_  输入大写 YES 回车执行，Esc 拒绝",
                    Theme.FG_PRIMARY, Theme.BG_SELECTED, innerW, true);
            canvas.drawText(innerX, startY + 5,
                    "YES+Enter 允许  Esc 拒绝  ↑/↓ 滚动  Ctrl+U 清空",
                    Theme.FG_MUTED, Theme.BG_MODAL, innerW, false);
        } else {
            canvas.drawPaddedText(innerX, startY + 4,
                    "是否允许执行?  [y] 允许本次执行   [n / Esc] 拒绝并让 AI 改给替代方案",
                    accent, Theme.BG_BASE, innerW, true);
            canvas.drawText(innerX, startY + 5,
                    "y 允许  n/Esc 拒绝  ↑/↓ 滚动  s 停止本轮",
                    Theme.FG_MUTED, Theme.BG_MODAL, innerW, false);
        }
    }

    private static void renderChatHistoryModal(
            RenderCanvas canvas, AppState state, int x, int y, int boxW, int boxH) {
        List<AiDiagnosisSession> sessions = state.getAiChatSessionsCopy();
        int total = sessions.size();
        List<AiDiagnosisSession.Snapshot> snaps = new ArrayList<AiDiagnosisSession.Snapshot>(total);
        for (int i = 0; i < total; i++) {
            snaps.add(sessions.get(i).snapshot());
        }

        int activeIdx = state.getActiveAiChatSessionIndex();
        int cursor = total == 0 ? 0 : Math.max(0, Math.min(state.getAiChatHistoryCursor(), total - 1));
        if (cursor != state.getAiChatHistoryCursor()) {
            state.setAiChatHistoryCursor(cursor);
        }

        String title = "AI 多轮对话 - 历史会话 [共 " + total + " 个]";
        canvas.drawBox(x, y, boxW, boxH, title, true);
        canvas.fillRect(x + 1, y + 1, boxW - 2, boxH - 2, Theme.BG_MODAL);

        int innerX = x + 2;
        int innerW = boxW - 4;

        AiDiagnosisSession.Snapshot activeSnap = (activeIdx >= 0 && activeIdx < snaps.size())
                ? snaps.get(activeIdx) : null;
        String activeDesc = activeSnap == null
                ? "无"
                : "#" + activeSnap.getSequenceNo() + " " + DisplayWidthUtils.truncateToWidth(activeSnap.getDisplayTitle(), 24);
        canvas.drawText(innerX, y + 1,
                "当前会话: " + activeDesc + " | 仅本次运行内存保存（按 w 可在对话页导出 Markdown）",
                Theme.FG_ACCENT, Theme.BG_MODAL, innerW, false);
        canvas.drawText(innerX, y + 2,
                "按 Enter 切回选中会话继续多轮追问；按 n 新建会话；按 d 删除选中会话；Esc/h 返回当前对话",
                Theme.FG_MUTED, Theme.BG_MODAL, innerW, false);
        canvas.drawText(innerX, y + 3, repeatChar('─', innerW), Theme.FG_BORDER, Theme.BG_MODAL, innerW, false);

        int contentY = y + 4;
        int contentH = Math.max(1, boxH - 8);
        boolean showPreview = contentH >= 9 && total > 0;
        int previewRows = showPreview ? 4 : 0; // 1 行分隔线 + 3 行详情预览
        int listAreaH = Math.max(2, contentH - previewRows);
        int listBodyH = Math.max(1, listAreaH - 1);

        int titleColW = Math.max(12, innerW - 35);
        String headerRow = DisplayWidthUtils.padRightToWidth("标识/编号", 10)
                + DisplayWidthUtils.padRightToWidth("状态", 8)
                + DisplayWidthUtils.padRightToWidth("轮次", 6)
                + DisplayWidthUtils.padRightToWidth("最近活跃", 10)
                + DisplayWidthUtils.padRightToWidth("会话主题", titleColW);
        canvas.drawText(innerX, contentY, headerRow, Theme.FG_MUTED, Theme.BG_MODAL, innerW, true);

        if (total == 0) {
            canvas.drawText(innerX, contentY + 2, "暂无历史对话，按 n 创建新的多轮会话。",
                    Theme.FG_NORMAL, Theme.BG_MODAL, innerW, false);
        } else {
            int offset = 0;
            if (cursor >= listBodyH) {
                offset = cursor - listBodyH + 1;
            }
            int maxOffset = Math.max(0, total - listBodyH);
            if (offset > maxOffset) {
                offset = maxOffset;
            }

            if (total > listBodyH && innerW > 24) {
                String scrollIndicator = " [" + (offset + 1) + "-" + Math.min(total, offset + listBodyH)
                        + "/" + total + "]";
                int indW = DisplayWidthUtils.displayWidth(scrollIndicator);
                if (indW < innerW) {
                    canvas.drawText(x + boxW - 2 - indW, y + 3, scrollIndicator,
                            Theme.FG_MUTED, Theme.BG_MODAL, indW, false);
                }
            }

            for (int r = 0; r < listBodyH && offset + r < total; r++) {
                int idx = offset + r;
                AiDiagnosisSession.Snapshot item = snaps.get(idx);
                boolean isSelected = (idx == cursor);
                boolean isCurrent = (idx == activeIdx);
                String marker = (isSelected ? ">" : " ") + (isCurrent ? "*" : " ") + "#" + item.getSequenceNo();
                String statusStr = item.getStatus().getLabel();
                String turnStr = item.getTurnCount() + "轮";
                String timeStr = FormatUtils.formatShortTime(item.getLastActiveAtMs());
                String rowText = DisplayWidthUtils.padRightToWidth(marker, 10)
                        + DisplayWidthUtils.padRightToWidth(statusStr, 8)
                        + DisplayWidthUtils.padRightToWidth(turnStr, 6)
                        + DisplayWidthUtils.padRightToWidth(timeStr, 10)
                        + DisplayWidthUtils.padRightToWidth(item.getDisplayTitle(), titleColW);

                if (isSelected) {
                    canvas.drawPaddedText(innerX, contentY + 1 + r, rowText,
                            Theme.FG_PRIMARY, Theme.BG_SELECTED, innerW, true);
                } else {
                    TextColor fg = isCurrent ? Theme.FG_SUCCESS : Theme.FG_NORMAL;
                    canvas.drawPaddedText(innerX, contentY + 1 + r, rowText,
                            fg, Theme.BG_MODAL, innerW, isCurrent);
                }
            }

            if (showPreview) {
                AiDiagnosisSession.Snapshot selectedSnap = snaps.get(cursor);
                int previewY = contentY + listAreaH;
                canvas.drawText(innerX, previewY, repeatChar('─', innerW),
                        Theme.FG_BORDER, Theme.BG_MODAL, innerW, false);
                String metaLine = "选中: #" + selectedSnap.getSequenceNo()
                        + (cursor == activeIdx ? " (当前活跃)" : "")
                        + " | 创建: " + FormatUtils.formatShortTime(selectedSnap.getCreatedAtMs())
                        + " | 最近活跃: " + FormatUtils.formatShortTime(selectedSnap.getLastActiveAtMs())
                        + " | 对话: " + selectedSnap.getTurnCount() + " 轮"
                        + " | 状态: " + selectedSnap.getStatus().getLabel();
                canvas.drawText(innerX, previewY + 1, metaLine, Theme.FG_ACCENT, Theme.BG_MODAL, innerW, false);
                canvas.drawText(innerX, previewY + 2, "主题: " + selectedSnap.getDisplayTitle(),
                        Theme.FG_PRIMARY, Theme.BG_MODAL, innerW, false);
                String previewText = selectedSnap.getLastPreview().isEmpty()
                        ? "(暂无对话内容)"
                        : selectedSnap.getLastPreview();
                canvas.drawText(innerX, previewY + 3, "摘要: " + previewText,
                        Theme.FG_MUTED, Theme.BG_MODAL, innerW, false);
            }
        }

        int sepY = y + boxH - 4;
        int inputY = y + boxH - 3;
        int footerY = y + boxH - 2;
        canvas.drawText(innerX, sepY, repeatChar('─', innerW), Theme.FG_BORDER, Theme.BG_MODAL, innerW, false);
        String hintLine = total == 0
                ? "当前没有历史会话，按 n 新建多轮对话"
                : "已选会话 #" + snaps.get(cursor).getSequenceNo()
                + " [" + snaps.get(cursor).getDisplayTitle() + "] — 按 Enter 切回此会话";
        canvas.drawPaddedText(innerX, inputY, hintLine, Theme.FG_NORMAL, Theme.BG_BASE, innerW, false);
        canvas.drawText(innerX, footerY,
                "↑/↓/j/k:选择  Enter:切回会话  n:新会话  d:删除  Esc/h:返回当前对话",
                Theme.FG_MUTED, Theme.BG_MODAL, innerW, false);
    }

    /**
     * 按终端显示列宽从字符串右侧截取尾部内容，确保输入长文本时尾部与宽字符不被切断。
     */
    public static String tailToDisplayWidth(String text, int maxCols) {
        if (text == null || text.isEmpty() || maxCols <= 0) {
            return "";
        }
        String clean = DisplayWidthUtils.sanitizeForTerminal(text);
        if (DisplayWidthUtils.displayWidth(clean) <= maxCols) {
            return clean;
        }
        int used = 0;
        int startIdx = clean.length();
        while (startIdx > 0) {
            int previous = clean.offsetByCodePoints(startIdx, -1);
            int cw = DisplayWidthUtils.displayWidth(clean.substring(previous, startIdx));
            if (used + cw > maxCols) {
                break;
            }
            used += cw;
            startIdx = previous;
        }
        return clean.substring(startIdx);
    }

    private static List<String> buildContentLines(
            boolean isFreeChat, AiConfig aiConfig, AiDiagnosisSession.Snapshot snap, int innerW) {
        List<String> lines = new ArrayList<String>();
        if (!aiConfig.isConfigured()) {
            lines.add("未检测到可用的 AI API Key，无法发起会话或诊断请求。");
            lines.add("");
            lines.add("配置方式（推荐）：");
            lines.add("  1. 在项目根目录 .env.local 或 start.sh 中填写 CAPY_AI_KEY（以及可选的 CAPY_AI_URL / CAPY_AI_MODEL）");
            lines.add("     当前接口地址默认为 DeepSeek 公网地址: " + AiConfig.DEFAULT_API_URL);
            lines.add("  2. 保存后通过 ./start.sh 重新启动 Capy。");
            lines.add("");
            lines.add("或使用环境变量 / 命令行参数启动（向下兼容 SYSTOOL_AI_*）：");
            lines.add("  CAPY_AI_KEY=\"sk-...\" ./start.sh");
            lines.add("  java -jar target/capy.jar --ai-url http://内网AI地址/v1/chat/completions --ai-key sk-...");
            return wrapAll(lines, innerW);
        }

        if (snap == null || (isFreeChat && snap.getTurnCount() == 0
                && snap.getFullText().isEmpty()
                && snap.getStatus() == AiDiagnosisSession.Status.IDLE)) {
            if (isFreeChat) {
                lines.add("已就绪：可直接在下方输入框提问并按 Enter 发送（支持多轮上下文与只读本机工具查证）。");
                lines.add("");
                lines.add("适用场景示例：");
                lines.add("  - 直接询问本机状态：如「帮我看看当前机器负载、内存和在跑的 Java 应用」");
                lines.add("  - 粘贴一段 jstack 栈或 GC 日志片段，请 AI 协助定位瓶颈");
                lines.add("  - 咨询 JVM 参数调优或 Linux / macOS 排查命令（如 ss / lsof / jstack）");
                lines.add("");
                lines.add("提示：已默认开启只读自动查证与中高危运维人工审批；按 n / Ctrl+N 新建会话；按 h / Ctrl+L 切换历史；按 w 导出 Markdown。");
            } else {
                lines.add("按 r 立即收集当前目标除堆直方图外的全量运行态数据并开始 AI 诊断。");
            }
            return wrapAll(lines, innerW);
        }

        String dots = animatedDots();
        if (snap.getStatus() == AiDiagnosisSession.Status.COLLECTING) {
            lines.add("正在采集目标 JVM 运行态诊断数据（已自动排除堆直方图，避免触发额外开销）" + dots);
            lines.add("");
            lines.add("采集范围包括：进程与系统资源、一键风险体检、JStack 与线程池、锁竞争/死锁、CPU 热点、多帧堆栈对比、GC 采样、网络聚合、宿主机容量与参数评估。");
            return wrapAll(lines, innerW);
        }

        String text = snap.getFullText();
        if (text.isEmpty()) {
            if (snap.getStatus() == AiDiagnosisSession.Status.STREAMING) {
                lines.add("上下文已就绪（共 " + snap.getPromptChars() + " 字符），正在连接模型并等待流式首字节返回" + dots);
                return wrapAll(lines, innerW);
            }
            if (snap.getStatus() == AiDiagnosisSession.Status.FAILED) {
                lines.add("错误：AI 请求失败");
                lines.add("原因：" + snap.getErrorMessage());
                lines.add("");
                lines.add("请检查 .env.local / start.sh 中的 CAPY_AI_URL、CAPY_AI_KEY、CAPY_AI_MODEL 与网络连通性，确认后按 r 重试。");
                return wrapAll(lines, innerW);
            }
            if (snap.getStatus() == AiDiagnosisSession.Status.CANCELLED) {
                lines.add("已停止当前生成（未收到输出内容）。可重新输入问题或按 r 重试。");
                return wrapAll(lines, innerW);
            }
            lines.add("模型已结束响应，但未返回可显示文本。");
            return wrapAll(lines, innerW);
        }

        List<String> wrapped = DisplayWidthUtils.wrapLines(text, innerW);
        if (snap.getStatus() == AiDiagnosisSession.Status.STREAMING) {
            wrapped.add("▍正在接收流式输出" + dots);
        } else if (snap.getStatus() == AiDiagnosisSession.Status.FAILED && !snap.getErrorMessage().isEmpty()) {
            wrapped.add("");
            wrapped.addAll(DisplayWidthUtils.wrapLines("错误：流式中断 - " + snap.getErrorMessage(), innerW));
        } else if (snap.getStatus() == AiDiagnosisSession.Status.CANCELLED) {
            wrapped.add("");
            wrapped.add("[已手动停止生成，以上为已接收的部分内容]");
        }
        return wrapped;
    }

    private static List<String> wrapAll(List<String> raw, int width) {
        List<String> out = new ArrayList<String>();
        for (int i = 0; i < raw.size(); i++) {
            out.addAll(DisplayWidthUtils.wrapLines(raw.get(i), width));
        }
        return out;
    }

    private static boolean isHeadingLine(String line) {
        String trimmed = line.trim();
        return trimmed.startsWith("#")
                || trimmed.startsWith("【")
                || trimmed.startsWith("[我]")
                || trimmed.startsWith("[工具]")
                || trimmed.startsWith("[运维工具]")
                || trimmed.startsWith("[已拒绝]")
                || "[思考过程]".equals(trimmed)
                || "[诊断结论]".equals(trimmed)
                || "[AI 回答]".equals(trimmed)
                || trimmed.startsWith("[AI]");
    }

    private static TextColor pickLineColor(String line) {
        String trimmed = line.trim();
        if (trimmed.startsWith("[我]")) {
            return Theme.FG_SUCCESS;
        }
        if (trimmed.startsWith("[已拦截]") || trimmed.startsWith("[已拒绝]")) {
            return Theme.FG_WARN;
        }
        if (trimmed.startsWith("[已取消]")) {
            return Theme.FG_MUTED;
        }
        if (trimmed.startsWith("[工具]") || trimmed.startsWith("[运维工具]")) {
            return Theme.FG_ACCENT;
        }
        if (trimmed.startsWith("[系统采样]")) {
            return Theme.FG_MUTED;
        }
        if (trimmed.startsWith("#") || trimmed.startsWith("【")
                || "[诊断结论]".equals(trimmed) || "[AI 回答]".equals(trimmed) || trimmed.startsWith("[AI]")) {
            return Theme.FG_ACCENT;
        }
        if ("[思考过程]".equals(trimmed)) {
            return Theme.FG_MUTED;
        }
        if (line.contains("严重") || line.contains("死锁") || line.contains("DEADLOCK")
                || line.contains("高危") || line.contains("P0") || line.startsWith("错误：")) {
            return Theme.FG_DANGER;
        }
        if (line.contains("警告") || line.contains("BLOCKED") || line.contains("阻塞")
                || line.contains("P1") || line.contains("失败")) {
            return Theme.FG_WARN;
        }
        if (line.contains("建议") || line.contains("优化") || line.contains("推荐") || line.contains("P2")) {
            return Theme.FG_SUCCESS;
        }
        return Theme.FG_NORMAL;
    }

    private static String animatedDots() {
        int step = (int) ((System.currentTimeMillis() / 350L) % 4L);
        if (step == 0) {
            return "";
        }
        if (step == 1) {
            return ".";
        }
        if (step == 2) {
            return "..";
        }
        return "...";
    }

    private static String joinStrings(List<String> list, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) {
                sb.append(sep);
            }
            sb.append(list.get(i));
        }
        return sb.toString();
    }

    private static String repeatChar(char c, int count) {
        if (count <= 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder(count);
        for (int i = 0; i < count; i++) {
            sb.append(c);
        }
        return sb.toString();
    }
}
