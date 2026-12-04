package com.systool.report;

import com.systool.model.DiagnosticReport;
import com.systool.model.HostCapacityTuningReport;
import com.systool.model.JavaProcessInfo;
import com.systool.util.FormatUtils;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 单文件离线 HTML 诊断与容量调优报告写入器。
 */
public final class ReportExporter {

    private ReportExporter() {
    }

    public static File exportHtml(DiagnosticReport report, String outputDir) throws IOException {
        File dir = new File((outputDir == null || outputDir.trim().isEmpty()) ? "./reports" : outputDir.trim());
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("无法创建报告输出目录: " + dir.getAbsolutePath());
        }
        JavaProcessInfo proc = report.getProcessInfo();
        int pid = proc == null ? 0 : proc.getPid();
        String safeApp = FormatUtils.sanitizeFileName(proc == null ? "jvm" : proc.getAppName());
        String ts = FormatUtils.formatFileTimestamp(report.getGeneratedAtMs());
        String fileName = "diag-pid" + pid + "-" + safeApp + "-" + ts + ".html";
        File target = new File(dir, fileName);

        String html = HtmlReportRenderer.render(report);
        Files.write(target.toPath(), html.getBytes(StandardCharsets.UTF_8));
        return target.getAbsoluteFile();
    }

    public static File exportHostTuningHtml(HostCapacityTuningReport report, String outputDir) throws IOException {
        File dir = new File((outputDir == null || outputDir.trim().isEmpty()) ? "./reports" : outputDir.trim());
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("无法创建报告输出目录: " + dir.getAbsolutePath());
        }
        String ts = FormatUtils.formatFileTimestamp(report.getGeneratedAtMs());
        String fileName = "tuning-host-" + ts + ".html";
        File target = new File(dir, fileName);

        String html = HtmlReportRenderer.renderHostTuningReport(report);
        Files.write(target.toPath(), html.getBytes(StandardCharsets.UTF_8));
        return target.getAbsoluteFile();
    }
}
