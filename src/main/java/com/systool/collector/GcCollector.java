package com.systool.collector;

import com.systool.model.GcSamplePoint;
import com.systool.model.JavaProcessInfo;
import com.systool.parser.GcLogParser;
import com.systool.parser.GcStatParser;
import com.systool.util.CommandExecutor;
import com.systool.util.CommandResult;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * GC 采样采集器（优先 jstat -gcutil + -gc；view 只读受限或无工具时自动降级读取 -Xloggc / -Xlog:gc* 日志）。
 */
public class GcCollector {

    private static final long MAX_LOG_TAIL_BYTES = 2L * 1024L * 1024L;

    public static final class GcCollectResult {
        private final GcSamplePoint samplePoint;
        private final List<GcSamplePoint> logSeries;
        private final String sourceNote;
        private final String errorMessage;

        public GcCollectResult(
                GcSamplePoint samplePoint,
                List<GcSamplePoint> logSeries,
                String sourceNote,
                String errorMessage) {
            this.samplePoint = samplePoint;
            this.logSeries = logSeries == null ? Collections.<GcSamplePoint>emptyList() : logSeries;
            this.sourceNote = sourceNote == null ? "" : sourceNote;
            this.errorMessage = errorMessage == null ? "" : errorMessage;
        }

        public boolean isSuccess() {
            return samplePoint != null || !logSeries.isEmpty();
        }

        public GcSamplePoint getSamplePoint() {
            return samplePoint;
        }

        public List<GcSamplePoint> getLogSeries() {
            return logSeries;
        }

        public String getSourceNote() {
            return sourceNote;
        }

        public String getErrorMessage() {
            return errorMessage;
        }
    }

    private final JdkToolLocator toolLocator;

    public GcCollector(JdkToolLocator toolLocator) {
        this.toolLocator = toolLocator;
    }

    public GcCollectResult collectSingle(JavaProcessInfo proc) {
        if (proc == null) {
            return new GcCollectResult(null, null, "", "未指定目标 Java 进程");
        }
        String pidStr = String.valueOf(proc.getPid());
        String owner = proc.getOwnerUser();

        JdkToolLocator.ToolLocateResult jstatTool = toolLocator.locate("jstat", proc);
        String jstatError = "";
        if (jstatTool.isFound()) {
            CommandResult utilRes = CommandExecutor.executeAsUser(
                    owner, Arrays.asList(jstatTool.getExecutablePath(), "-gcutil", pidStr), 5000L);
            CommandResult gcRes = CommandExecutor.executeAsUser(
                    owner, Arrays.asList(jstatTool.getExecutablePath(), "-gc", pidStr), 5000L);
            if (utilRes.isSuccess() || gcRes.isSuccess()) {
                GcSamplePoint pt = GcStatParser.parseCombined(
                        System.currentTimeMillis(),
                        utilRes.isSuccess() ? utilRes.getStdout() : "",
                        gcRes.isSuccess() ? gcRes.getStdout() : "");
                if (pt != null) {
                    return new GcCollectResult(
                            pt, Collections.singletonList(pt),
                            "jstat 实时采集 (" + jstatTool.getSourceNote() + ")", "");
                }
            }
            jstatError = utilRes.isSuccess() ? gcRes.getFailureReason() : utilRes.getFailureReason();
        } else {
            jstatError = "未找到 jstat";
        }

        // 降级方案：从进程启动参数提取 GC 日志路径并只读解析
        String gcLogPath = proc.getGcLogPath();
        if (!gcLogPath.isEmpty()) {
            File logFile = resolveGcLogFile(gcLogPath, proc.getPid());
            if (logFile != null && logFile.isFile() && logFile.canRead()) {
                try {
                    String tail = readTailUtf8(logFile, MAX_LOG_TAIL_BYTES);
                    List<GcSamplePoint> series = GcLogParser.parseLogContent(tail, 60);
                    if (!series.isEmpty()) {
                        GcSamplePoint latest = series.get(series.size() - 1);
                        return new GcCollectResult(
                                latest,
                                series,
                                "只读 GC 日志降级解析 (" + logFile.getName() + ")",
                                "");
                    }
                    jstatError += "；GC 日志存在但尚未匹配到完整 GC 记录 (" + logFile.getAbsolutePath() + ")";
                } catch (IOException e) {
                    jstatError += "；读取 GC 日志失败: " + e.getMessage();
                }
            } else {
                jstatError += "；GC 日志不可读 (" + gcLogPath + ")";
            }
        }

        return new GcCollectResult(null, null, "", "GC 采集失败: " + jstatError);
    }

    private File resolveGcLogFile(String configuredPath, int pid) {
        String expanded = configuredPath.replace("%p", String.valueOf(pid));
        File direct = new File(expanded);
        if (direct.isFile()) {
            return direct;
        }
        // 处理带轮转后缀 .0 / .current 的场景
        String[] suffixes = new String[]{".0", ".0.current", ".current"};
        for (int i = 0; i < suffixes.length; i++) {
            File cand = new File(expanded + suffixes[i]);
            if (cand.isFile()) {
                return cand;
            }
        }
        return direct;
    }

    private static String readTailUtf8(File file, long maxBytes) throws IOException {
        RandomAccessFile raf = new RandomAccessFile(file, "r");
        try {
            long len = raf.length();
            long start = Math.max(0L, len - maxBytes);
            raf.seek(start);
            int toRead = (int) (len - start);
            byte[] buf = new byte[toRead];
            raf.readFully(buf);
            String text = new String(buf, StandardCharsets.UTF_8);
            if (start > 0) {
                int firstNl = text.indexOf('\n');
                if (firstNl >= 0 && firstNl + 1 < text.length()) {
                    text = text.substring(firstNl + 1);
                }
            }
            return text;
        } finally {
            raf.close();
        }
    }
}
