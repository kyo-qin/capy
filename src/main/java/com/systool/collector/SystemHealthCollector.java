package com.systool.collector;

import com.systool.model.JavaProcessInfo;
import com.systool.model.SystemHealthSnapshot;
import com.systool.parser.ProcStatParser;
import com.systool.util.OsDetector;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * OS / 容器与 JVM 配置只读体检采集器（view 只读降级模式下同样可用）。
 */
public class SystemHealthCollector {

    public SystemHealthSnapshot collect(JavaProcessInfo proc) {
        if (proc == null) {
            return null;
        }
        int pid = proc.getPid();
        long vmRssKb = proc.getRssKb();
        long vmSwapKb = -1L;
        long vmPeakKb = -1L;
        int fdUsedCount = -1;
        long fdSoftLimit = -2L;
        long fdHardLimit = -2L;
        int oomScore = -1;
        long cgroupLimitKb = -1L;
        StringBuilder sourceNote = new StringBuilder();

        if (OsDetector.isLinux()) {
            String statusText = readTextSafe("/proc/" + pid + "/status");
            if (!statusText.isEmpty()) {
                Map<String, Long> nums = ProcStatParser.parseProcStatusNumbers(statusText);
                if (nums.containsKey("VmRSS")) {
                    vmRssKb = nums.get("VmRSS");
                }
                if (nums.containsKey("VmSwap")) {
                    vmSwapKb = nums.get("VmSwap");
                }
                if (nums.containsKey("VmPeak")) {
                    vmPeakKb = nums.get("VmPeak");
                }
                sourceNote.append("/proc/status ");
            }
            String limitsText = readTextSafe("/proc/" + pid + "/limits");
            if (!limitsText.isEmpty()) {
                long[] fds = ProcStatParser.parseMaxOpenFilesLimit(limitsText);
                fdSoftLimit = fds[0];
                fdHardLimit = fds[1];
                sourceNote.append("/proc/limits ");
            }
            String oomText = readTextSafe("/proc/" + pid + "/oom_score");
            if (!oomText.isEmpty()) {
                try {
                    oomScore = Integer.parseInt(oomText.trim());
                } catch (NumberFormatException ignored) {
                }
            }
            File fdDir = new File("/proc/" + pid + "/fd");
            if (fdDir.isDirectory() && fdDir.canRead()) {
                String[] entries = fdDir.list();
                if (entries != null) {
                    fdUsedCount = entries.length;
                }
            }
            cgroupLimitKb = readCgroupMemoryLimitKb();
            if (cgroupLimitKb > 0) {
                sourceNote.append("cgroup ");
            }
        } else {
            sourceNote.append("JVM参数与ps资源");
        }

        long xmxKb = parseJvmSizeKb(proc.getXmx());
        long xmsKb = parseJvmSizeKb(proc.getXms());

        String cmd = proc.getCommandLine();
        boolean hasHeapDump = cmd.contains("HeapDumpOnOutOfMemoryError");
        boolean hasGcLog = !proc.getGcLogPath().isEmpty()
                || cmd.contains("-Xloggc")
                || cmd.contains("-Xlog:gc");
        boolean hasGcLogRotation = cmd.contains("UseGCLogFileRotation")
                || cmd.contains("filecount=");
        boolean hasMaxMeta = cmd.contains("MaxMetaspaceSize") || cmd.contains("MaxPermSize");

        List<String> issues = evaluateJvmConfigIssues(
                proc, xmsKb, xmxKb, hasHeapDump, hasGcLog, hasGcLogRotation, hasMaxMeta);

        return new SystemHealthSnapshot(
                vmRssKb,
                vmSwapKb,
                vmPeakKb,
                fdUsedCount,
                fdSoftLimit,
                fdHardLimit,
                oomScore,
                cgroupLimitKb,
                xmxKb,
                xmsKb,
                hasHeapDump,
                hasGcLog,
                hasGcLogRotation,
                hasMaxMeta,
                proc.getGcLogPath(),
                issues,
                sourceNote.toString().trim());
    }

    public static List<String> evaluateJvmConfigIssues(
            JavaProcessInfo proc,
            long xmsKb,
            long xmxKb,
            boolean hasHeapDump,
            boolean hasGcLog,
            boolean hasGcLogRotation,
            boolean hasMaxMeta) {
        List<String> issues = new ArrayList<String>();
        if (!hasHeapDump) {
            issues.add("未配置 -XX:+HeapDumpOnOutOfMemoryError（发生 OOM 时无法保留堆转储现场）");
        }
        if (xmxKb <= 0) {
            issues.add("未显式配置 -Xmx 最大堆内存，可能按宿主机内存比例自动分配导致不可控");
        } else if (xmsKb > 0 && xmsKb != xmxKb) {
            issues.add("建议将 -Xms (" + proc.getXms() + ") 与 -Xmx (" + proc.getXmx()
                    + ") 设为一致，避免运行期堆动态扩缩触发额外 GC");
        }
        if (!hasGcLog) {
            issues.add("未开启 GC 日志（-Xloggc 或 -Xlog:gc*），不利于只读降级排查与事后归因");
        } else if (!hasGcLogRotation) {
            issues.add("已开启 GC 日志但未显式配置日志轮转（UseGCLogFileRotation / filecount），长期运行存在磁盘写满风险");
        }
        if (!hasMaxMeta) {
            issues.add("未设置 -XX:MaxMetaspaceSize 上限，动态生成类泄漏时可能吃满宿主机原生内存");
        }
        return issues;
    }

    public static long parseJvmSizeKb(String sizeText) {
        if (sizeText == null || sizeText.trim().isEmpty()) {
            return -1L;
        }
        String s = sizeText.trim().toLowerCase(Locale.ROOT);
        char unit = s.charAt(s.length() - 1);
        String numPart = Character.isDigit(unit) ? s : s.substring(0, s.length() - 1);
        try {
            long val = Long.parseLong(numPart);
            if (unit == 'g') {
                return val * 1024L * 1024L;
            }
            if (unit == 'm') {
                return val * 1024L;
            }
            if (unit == 'k') {
                return val;
            }
            return val / 1024L;
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    private long readCgroupMemoryLimitKb() {
        // cgroup v2
        String v2 = readTextSafe("/sys/fs/cgroup/memory.max");
        if (!v2.isEmpty() && !"max".equalsIgnoreCase(v2.trim())) {
            try {
                long bytes = Long.parseLong(v2.trim());
                if (bytes > 0 && bytes < (1L << 50)) {
                    return bytes / 1024L;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        // cgroup v1
        String v1 = readTextSafe("/sys/fs/cgroup/memory/memory.limit_in_bytes");
        if (!v1.isEmpty()) {
            try {
                long bytes = Long.parseLong(v1.trim());
                // 过滤未限制的极大值（如 9223372036854771712）
                if (bytes > 0 && bytes < (1L << 50)) {
                    return bytes / 1024L;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return -1L;
    }

    private static String readTextSafe(String path) {
        try {
            File f = new File(path);
            if (!f.isFile() || !f.canRead()) {
                return "";
            }
            byte[] bytes = Files.readAllBytes(Paths.get(path));
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        } catch (SecurityException e) {
            return "";
        }
    }
}
