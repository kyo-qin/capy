package com.capy.tui.view;

import com.capy.otlp.OtlpReceiver;
import com.capy.otlp.OtlpSpanLatencies;
import com.capy.tui.AppState;
import com.capy.tui.RenderCanvas;
import com.capy.tui.Theme;
import com.capy.util.DisplayWidthUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class OtlpCaptureModal {

    private OtlpCaptureModal() {
    }

    public static void render(RenderCanvas canvas, AppState state) {
        int width = canvas.getWidth();
        int height = canvas.getHeight();
        OtlpReceiver receiver = state.getOtlpReceiver();
        boolean running = receiver != null && receiver.isRunning();
        boolean arguments = state.isOtlpArgumentsVisible();
        canvas.fillRect(0, 0, width, 1, Theme.BG_HEADER);
        canvas.drawText(1, 0, arguments ? "Capy  遥测采集 / Agent 参数" : "Capy  遥测采集",
                Theme.FG_PRIMARY, Theme.BG_HEADER, width - 2, true);

        List<String> lines = new ArrayList<String>();
        if (arguments) {
            lines.add("Agent 参数");
            if (state.getOtlpAgentArguments().isEmpty()) {
                lines.add("启动接收端后生成 Agent 参数。");
            } else {
                lines.add("将以下参数放在被测 JVM 的 -jar 之前。");
                lines.addAll(state.getOtlpAgentArguments());
            }
        } else {
            if (receiver == null) {
                lines.add("接收端未启动");
                lines.add("按 Enter 启动接收端，再为被测 JVM 配置 Agent 参数。");
            } else {
                OtlpReceiver.CaptureStatus capture = receiver.getCaptureStatus();
                lines.add((running ? "~ 采集中" : "- 已停止") + "  " + receiver.getEndpoint());
                lines.add("Span  " + capture.spanCount + "    指标记录  " + capture.metricCount
                        + String.format(Locale.ROOT, "    已存  %.1f MiB", capture.savedBytes / (1024.0 * 1024.0)));
                lines.add("");
                appendTopRoutes(lines, receiver.getTopRoutes(), width - 4);
                lines.add("");
                if (capture.evictedTraceBatches > 0) {
                    lines.add("已滚动淘汰 " + capture.evictedTraceBatches + " 批最旧 Trace，指标持续保留");
                }
                if (!capture.error.isEmpty()) {
                    lines.add(capture.error);
                }
                lines.add("采集目录  " + receiver.getCaptureDirectory().toAbsolutePath());
            }
            lines.add("业务包  " + (state.getOtlpAppPackages().isEmpty() ? "自动识别" : String.join(", ", state.getOtlpAppPackages())));
            lines.add("代码路径  " + (state.getOtlpCodePaths().isEmpty() ? "未设置" : String.join(", ", state.getOtlpCodePaths())));
            if (!state.getOtlpWebUrl().isEmpty()) {
                lines.add("Web 查看  " + state.getOtlpWebUrl());
            }
            if (state.getOtlpReport() != null) {
                lines.add("报告  " + state.getOtlpReport().getFileName());
            }
            String status = state.getOtlpAiStatus();
            lines.add("AI 诊断  " + (!state.getConfig().getAiConfig().isConfigured() ? "未配置 CAPY_AI_KEY"
                    : status.isEmpty() ? "就绪" : status));
        }
        int limit = canvas.drawWrappedLines(2, 2, width - 4, height - 4, lines,
                state.getModalScroll(), Theme.FG_PRIMARY);
        state.setModalScrollLimit(limit);
        String message = state.getActiveToast();
        if (message.isEmpty() && limit > 0) {
            message = "滚动位置  " + (state.getModalScroll() + 1) + "/" + (limit + 1);
        }
        canvas.drawPaddedText(1, height - 2, message, Theme.FG_PRIMARY, Theme.BG_HEADER, width - 2, false);
        String actions = arguments ? "w 保存  ↑/↓ 滚动  Esc 返回"
                : (running ? "Enter 停止" : "Enter 启动")
                + "  v Agent 参数  r 报告  u 任务  m 菜单  Esc 返回";
        canvas.drawPaddedText(1, height - 1, actions, Theme.FG_ACCENT, Theme.BG_HEADER, width - 2, false);
    }

    private static void appendTopRoutes(List<String> lines, List<OtlpSpanLatencies.Row> rows, int width) {
        lines.add("最近 60 秒接口 Top 10（按 P95，单位 ms）");
        if (rows.isEmpty()) {
            lines.add("暂未收到 HTTP 请求样本");
            return;
        }
        int nameWidth = width - 34;
        if (nameWidth < 12) {
            for (OtlpSpanLatencies.Row row : rows) {
                lines.add("P95 " + OtlpSpanLatencies.millis(row.p95) + "  " + row.name);
            }
            return;
        }
        lines.add(DisplayWidthUtils.padRightToWidth("接口", nameWidth)
                + DisplayWidthUtils.padRightToWidth("样本", 6)
                + String.format(Locale.ROOT, " %8s %8s %8s", "P50", "P95", "P99"));
        for (OtlpSpanLatencies.Row row : rows) {
            lines.add(DisplayWidthUtils.padRightToWidth(row.name, nameWidth)
                    + String.format(Locale.ROOT, "%6d %8s %8s %8s", row.count,
                    OtlpSpanLatencies.millis(row.p50), OtlpSpanLatencies.millis(row.p95),
                    OtlpSpanLatencies.millis(row.p99)));
        }
    }
}
