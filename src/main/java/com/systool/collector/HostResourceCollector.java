package com.systool.collector;

import com.systool.model.HostResourceSnapshot;
import com.systool.util.CommandExecutor;
import com.systool.util.CommandResult;
import com.systool.util.OsDetector;

import java.io.File;
import java.lang.management.ManagementFactory;
import java.lang.management.OperatingSystemMXBean;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 宿主机系统资源只读采集器（CPU 核数、物理/有效内存、可用内存、Swap、Load；view 只读降级模式 100% 可用）。
 */
public class HostResourceCollector {

    public HostResourceSnapshot collect() {
        int physicalCores = Math.max(1, Runtime.getRuntime().availableProcessors());
        int effectiveCores = physicalCores;
        long totalPhysKb = -1L;
        long availableKb = -1L;
        long totalSwapKb = -1L;
        long usedSwapKb = 0L;
        double load1m = -1.0;
        StringBuilder source = new StringBuilder();

        OperatingSystemMXBean osBean = ManagementFactory.getOperatingSystemMXBean();
        load1m = osBean.getSystemLoadAverage();

        if (OsDetector.isLinux()) {
            Map<String, Long> memInfo = parseProcMemInfo(readTextSafe("/proc/meminfo"));
            if (memInfo.containsKey("MemTotal")) {
                totalPhysKb = memInfo.get("MemTotal");
                source.append("/proc/meminfo ");
            }
            if (memInfo.containsKey("MemAvailable")) {
                availableKb = memInfo.get("MemAvailable");
            } else if (memInfo.containsKey("MemFree")) {
                availableKb = memInfo.get("MemFree")
                        + safeGet(memInfo, "Buffers")
                        + safeGet(memInfo, "Cached");
            }
            if (memInfo.containsKey("SwapTotal")) {
                totalSwapKb = memInfo.get("SwapTotal");
                long swapFree = safeGet(memInfo, "SwapFree");
                usedSwapKb = Math.max(0L, totalSwapKb - swapFree);
            }
            if (load1m < 0) {
                load1m = parseLinuxLoad1m(readTextSafe("/proc/loadavg"));
            }
            int cgroupCores = readLinuxCgroupCpuQuotaCores();
            if (cgroupCores > 0 && cgroupCores < effectiveCores) {
                effectiveCores = cgroupCores;
                source.append("cgroup-cpu ");
            }
            long cgroupMemKb = readLinuxCgroupMemLimitKb();
            long effectiveMemKb = totalPhysKb;
            if (cgroupMemKb > 0 && (effectiveMemKb <= 0 || cgroupMemKb < effectiveMemKb)) {
                effectiveMemKb = cgroupMemKb;
                source.append("cgroup-mem ");
            }
            return new HostResourceSnapshot(
                    totalPhysKb, effectiveMemKb, availableKb,
                    totalSwapKb, usedSwapKb, physicalCores, effectiveCores, load1m,
                    source.toString().trim());
        }

        // macOS / 其他平台：优先通过 OperatingSystemMXBean 反射安全读取（零进程开销，沙箱内亦可用）
        long totalBytes = invokeLongGetter(osBean, "getTotalPhysicalMemorySize");
        long freeBytes = invokeLongGetter(osBean, "getFreePhysicalMemorySize");
        long totalSwapBytes = invokeLongGetter(osBean, "getTotalSwapSpaceSize");
        long freeSwapBytes = invokeLongGetter(osBean, "getFreeSwapSpaceSize");

        if (totalBytes > 0) {
            totalPhysKb = totalBytes / 1024L;
            source.append("OSMXBean ");
        } else if (OsDetector.isMacOs()) {
            CommandResult sysctlMem = CommandExecutor.execute(2000L, "sysctl", "-n", "hw.memsize");
            if (sysctlMem.isSuccess()) {
                try {
                    totalPhysKb = Long.parseLong(sysctlMem.getStdout().trim()) / 1024L;
                    source.append("sysctl ");
                } catch (NumberFormatException ignored) {
                }
            }
        }
        if (freeBytes >= 0) {
            availableKb = freeBytes / 1024L;
        }
        if (totalSwapBytes >= 0) {
            totalSwapKb = totalSwapBytes / 1024L;
            if (freeSwapBytes >= 0) {
                usedSwapKb = Math.max(0L, (totalSwapBytes - freeSwapBytes) / 1024L);
            }
        }

        return new HostResourceSnapshot(
                totalPhysKb, totalPhysKb, availableKb,
                totalSwapKb, usedSwapKb, physicalCores, effectiveCores, load1m,
                source.toString().trim());
    }

    public static Map<String, Long> parseProcMemInfo(String content) {
        Map<String, Long> map = new LinkedHashMap<String, Long>();
        if (content == null || content.isEmpty()) {
            return map;
        }
        String[] lines = content.replace("\r\n", "\n").split("\n");
        for (int i = 0; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String key = lines[i].substring(0, colon).trim();
            String val = lines[i].substring(colon + 1).trim();
            String[] parts = val.split("\\s+");
            if (parts.length >= 1) {
                try {
                    map.put(key, Long.parseLong(parts[0]));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return map;
    }

    private static long safeGet(Map<String, Long> map, String key) {
        return map.containsKey(key) ? map.get(key) : 0L;
    }

    private static double parseLinuxLoad1m(String loadavg) {
        if (loadavg == null || loadavg.trim().isEmpty()) {
            return -1.0;
        }
        String[] parts = loadavg.trim().split("\\s+");
        try {
            return Double.parseDouble(parts[0]);
        } catch (NumberFormatException e) {
            return -1.0;
        }
    }

    private static int readLinuxCgroupCpuQuotaCores() {
        String cpuMax = readTextSafe("/sys/fs/cgroup/cpu.max");
        if (!cpuMax.isEmpty()) {
            String[] parts = cpuMax.trim().split("\\s+");
            if (parts.length >= 2 && !"max".equalsIgnoreCase(parts[0])) {
                try {
                    long quota = Long.parseLong(parts[0]);
                    long period = Long.parseLong(parts[1]);
                    if (quota > 0 && period > 0) {
                        return Math.max(1, (int) Math.ceil((double) quota / period));
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        String quotaStr = readTextSafe("/sys/fs/cgroup/cpu/cpu.cfs_quota_us");
        String periodStr = readTextSafe("/sys/fs/cgroup/cpu/cpu.cfs_period_us");
        if (!quotaStr.isEmpty() && !periodStr.isEmpty()) {
            try {
                long quota = Long.parseLong(quotaStr.trim());
                long period = Long.parseLong(periodStr.trim());
                if (quota > 0 && period > 0) {
                    return Math.max(1, (int) Math.ceil((double) quota / period));
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return -1;
    }

    private static long readLinuxCgroupMemLimitKb() {
        String v2 = readTextSafe("/sys/fs/cgroup/memory.max");
        if (!v2.isEmpty() && !"max".equalsIgnoreCase(v2.trim())) {
            try {
                long b = Long.parseLong(v2.trim());
                if (b > 0 && b < (1L << 50)) {
                    return b / 1024L;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        String v1 = readTextSafe("/sys/fs/cgroup/memory/memory.limit_in_bytes");
        if (!v1.isEmpty()) {
            try {
                long b = Long.parseLong(v1.trim());
                if (b > 0 && b < (1L << 50)) {
                    return b / 1024L;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return -1L;
    }

    private static long invokeLongGetter(OperatingSystemMXBean bean, String methodName) {
        try {
            Method m = bean.getClass().getMethod(methodName);
            m.setAccessible(true);
            Object res = m.invoke(bean);
            if (res instanceof Number) {
                return ((Number) res).longValue();
            }
        } catch (Exception ignored) {
        }
        return -1L;
    }

    private static String readTextSafe(String path) {
        try {
            File f = new File(path);
            if (!f.isFile() || !f.canRead()) {
                return "";
            }
            return new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }
}
