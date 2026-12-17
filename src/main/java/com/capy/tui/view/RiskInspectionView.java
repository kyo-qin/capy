package com.capy.tui.view;

import com.googlecode.lanterna.TextColor;
import com.capy.model.RiskDiagnosisResult;
import com.capy.model.RiskItem;
import com.capy.tui.AppState;
import com.capy.tui.RenderCanvas;
import com.capy.tui.Theme;
import com.capy.util.DisplayWidthUtils;
import com.capy.util.FormatUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * [2] 一键 VM 巡检与风险点视图（完整模式与 view 只读降级模式均可用）。
 */
public final class RiskInspectionView {

    private RiskInspectionView() {
    }

    public static void render(RenderCanvas canvas, AppState state, int x, int y, int w, int h) {
        if (state.getSelectedProcess() == null) {
            ViewUtils.drawEmptyHint(canvas, x, y, w, h, "[2] 一键 VM 巡检", "请先在 [1] 应用发现 页选中并按 Enter 锁定一个 Java 进程");
            return;
        }
        RiskDiagnosisResult res = state.getRiskResult();
        if (res == null) {
            ViewUtils.drawEmptyHint(canvas, x, y, w, h, "[2] 一键 VM 巡检",
                    "正在执行巡检或尚未扫描（按 r 立即一键诊断全维度风险点）");
            return;
        }

        // 顶部评分与汇总条
        canvas.drawPanel(x, y, w, 4, "VM 一键巡检总览", false);
        TextColor scoreColor = res.getCriticalCount() > 0 ? Theme.FG_DANGER
                : (res.getWarningCount() > 0 ? Theme.FG_WARN : Theme.FG_SUCCESS);
        String summaryLine = "健康评分: " + res.getHealthScore() + "分 [" + res.getHealthLevelLabel() + "]"
                + "  | 严重:" + res.getCriticalCount()
                + "  警告:" + res.getWarningCount()
                + "  提示:" + res.getInfoCount()
                + "  受限跳过:" + res.getSkippedCount()
                + "  | 耗时:" + res.getDurationMs() + "ms"
                + (res.isReadOnlyMode() ? "  [view只读降级]" : "");
        canvas.drawText(x + 2, y + 1, summaryLine, scoreColor, Theme.BG_BASE, w - 4, true);
        canvas.drawText(x + 2, y + 2,
                "已检维度: " + join(res.getCheckedDimensions()) + "   (Enter:直达对应诊断页  r:重新体检  e:导出HTML)",
                Theme.FG_MUTED, Theme.BG_BASE, w - 4, false);

        ViewUtils.SplitLayout layout = ViewUtils.computeSplit(canvas, x, y + 4, w, h - 4, state.isDetailFocus());
        List<RiskItem> items = res.getItems();
        canvas.drawPanel(layout.leftX, layout.leftY, layout.leftW, layout.leftH,
                "风险与巡检清单 (" + items.size() + ")", !state.isDetailFocus());

        int innerX = layout.leftX + 1;
        int innerW = layout.leftW - 2;
        int listRows = Math.max(1, layout.leftH - 3);

        if (items.isEmpty()) {
            canvas.drawText(innerX + 1, layout.leftY + 2, "恭喜！已检维度未发现风险点。", Theme.FG_SUCCESS, Theme.BG_BASE, innerW - 2, true);
        } else {
            int cursor = Math.min(state.getRiskCursor(), items.size() - 1);
            int start = ViewUtils.computeScrollStart(cursor, items.size(), listRows);
            for (int i = 0; i < listRows && start + i < items.size(); i++) {
                int idx = start + i;
                RiskItem item = items.get(idx);
                boolean sel = (idx == cursor);
                String prefix = "[" + item.getSeverity().getLabel() + "][" + item.getCategory() + "] ";
                String row = DisplayWidthUtils.padRightToWidth(prefix + item.getTitle(), innerW);
                TextColor fg = severityColor(item.getSeverity());
                TextColor bg = sel && !state.isDetailFocus() ? Theme.BG_SELECTED : Theme.BG_BASE;
                canvas.drawPaddedText(innerX, layout.leftY + 1 + i, row, fg, bg, innerW, sel);
            }
        }

        // 右侧/下方：选中风险的实测证据与建议
        canvas.drawPanel(layout.rightX, layout.rightY, layout.rightW, layout.rightH, "实测证据与修复建议", state.isDetailFocus());
        if (!items.isEmpty()) {
            RiskItem selItem = items.get(Math.min(state.getRiskCursor(), items.size() - 1));
            List<String> lines = new ArrayList<String>();
            lines.add("级别    : " + selItem.getSeverity().getLabel() + " (" + selItem.getCategory() + ")");
            lines.add("风险标题: " + selItem.getTitle());
            lines.add("");
            lines.add("实测证据:");
            lines.add("  " + selItem.getEvidence());
            lines.add("");
            lines.add("排查与修复建议:");
            lines.add("  " + selItem.getSuggestion());
            lines.add("");
            lines.add("快捷操作: 按 Enter 直接跳转到 " + AppState.TAB_TITLES[selItem.getTargetTabIndex()] + " 查看明细");
            lines.add("扫描时间: " + FormatUtils.formatTimestamp(res.getScanTimeMs()));
            int limit = canvas.drawWrappedLines(
                    layout.rightX + 2, layout.rightY + 1, layout.rightW - 4, layout.rightH - 2,
                    lines, state.getRiskDetailScroll(), Theme.FG_NORMAL);
            if (state.isDetailFocus() && state.getRiskDetailScroll() > limit) {
                state.setRiskDetailScroll(limit);
            }
        }
    }

    private static TextColor severityColor(RiskItem.Severity s) {
        switch (s) {
            case CRITICAL:
                return Theme.FG_DANGER;
            case WARNING:
                return Theme.FG_WARN;
            case SKIPPED:
                return Theme.FG_MUTED;
            default:
                return Theme.FG_ACCENT;
        }
    }

    private static String join(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) {
                sb.append("、");
            }
            sb.append(list.get(i));
        }
        return sb.toString();
    }
}
