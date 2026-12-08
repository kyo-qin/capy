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
        int width = Math.min(canvas.getWidth() - 2, 100);
        int height = Math.min(canvas.getHeight() - 2, 22);
        if (width < 24 || height < 6) {
            return;
        }
        int x = (canvas.getWidth() - width) / 2;
        int y = (canvas.getHeight() - height) / 2;
        canvas.drawBox(x, y, width, height, "遥测采集", true);

        OtlpReceiver receiver = state.getOtlpReceiver();
        boolean running = receiver != null && receiver.isRunning();
        List<String> lines = new ArrayList<String>();
        if (!state.getOtlpWebUrl().isEmpty()) {
            lines.add("Web 查看：" + state.getOtlpWebUrl());
        }
        if (receiver == null) {
            lines.add("接收端未启动");
            lines.add("按 Enter 启动后，将 Agent 参数加到被测应用的 JVM 启动命令。");
        } else {
            OtlpReceiver.CaptureStatus capture = receiver.getCaptureStatus();
            lines.add((running ? "采集中" : "已停止") + "  |  Span：" + capture.spanCount + "  指标记录：" + capture.metricCount);
            if (!capture.error.isEmpty()) {
                lines.add(capture.error);
            }
            lines.add("接收地址：" + receiver.getEndpoint());
            lines.add("采集目录：" + receiver.getCaptureDirectory().toAbsolutePath());
            if (state.getOtlpReport() != null) {
                lines.add("报告：" + state.getOtlpReport().getFileName());
            }
            if (running) {
                if (state.isOtlpArgumentsVisible()) {
                    lines.add("在被测应用的 -jar 之前加入以下 JVM 参数");
                    lines.addAll(state.getOtlpAgentArguments());
                } else {
                    appendTopRoutes(lines, receiver.getTopRoutes(), width - 4);
                }
            }
        }
        canvas.drawWrappedLines(x + 2, y + 1, width - 4, height - 3, lines, 0, Theme.FG_PRIMARY);
        String web = state.getOtlpWebUrl().isEmpty() ? "b 开启 Web" : "b 关闭 Web";
        String actions = running ? "Enter 停止 | " + web + " | r 报告 | Tab 参数 | w 保存参数 | Esc 返回"
                : (receiver == null ? "Enter 启动 | " + web + " | Esc 返回"
                : "Enter 启动 | " + web + " | r 报告 | Esc 返回");
        canvas.drawText(x + 2, y + height - 2, actions, Theme.FG_ACCENT, Theme.BG_BASE, width - 4, true);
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
