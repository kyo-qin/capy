package com.systool.util;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * 操作系统、CPU 架构与当前登录用户/权限检测工具。
 */
public final class OsDetector {

    public enum OsType {
        LINUX("Linux"),
        MACOS("macOS"),
        OTHER("其他系统");

        private final String displayName;

        OsType(String displayName) {
            this.displayName = displayName;
        }

        public String getDisplayName() {
            return displayName;
        }
    }

    private static final OsType OS_TYPE = detectOsType();
    private static final String OS_NAME = safeProp("os.name", "Unknown");
    private static final String OS_VERSION = safeProp("os.version", "");
    private static final String OS_ARCH = safeProp("os.arch", "Unknown");
    private static final String CURRENT_USER = detectCurrentUser();
    private static final boolean ROOT_USER = detectRoot(CURRENT_USER);
    private static final String HOST_NAME = detectHostName();
    private static final long LINUX_CLK_TCK = detectLinuxClkTck();

    private OsDetector() {
    }

    public static OsType getOsType() {
        return OS_TYPE;
    }

    public static boolean isLinux() {
        return OS_TYPE == OsType.LINUX;
    }

    public static boolean isMacOs() {
        return OS_TYPE == OsType.MACOS;
    }

    public static String getOsName() {
        return OS_NAME;
    }

    public static String getOsVersion() {
        return OS_VERSION;
    }

    public static String getOsArch() {
        return OS_ARCH;
    }

    public static String getCurrentUser() {
        return CURRENT_USER;
    }

    public static boolean isRootUser() {
        return ROOT_USER;
    }

    public static String getHostName() {
        return HOST_NAME;
    }

    /**
     * 判断当前登录用户对目标进程属主是否处于只读降级模式（例如 Linux 下 view 用户排查 app 用户进程）。
     */
    public static boolean isReadOnlyFor(String targetOwner) {
        if (ROOT_USER) {
            return false;
        }
        if (targetOwner == null || targetOwner.trim().isEmpty()) {
            return false;
        }
        return !targetOwner.trim().equals(CURRENT_USER);
    }

    /**
     * 判断是否需要以 root 身份切换属主执行 JDK Attach 工具。
     */
    public static boolean shouldSwitchUser(String targetOwner) {
        if (!ROOT_USER) {
            return false;
        }
        if (targetOwner == null || targetOwner.trim().isEmpty()) {
            return false;
        }
        return !"root".equals(targetOwner.trim());
    }

    public static String describeEnvironment() {
        return OS_TYPE.getDisplayName() + " (" + OS_NAME + " " + OS_VERSION + ", " + OS_ARCH
                + ") | 用户: " + CURRENT_USER + (ROOT_USER ? " [root]" : "");
    }

    public static long getLinuxClkTck() {
        return LINUX_CLK_TCK;
    }

    private static long detectLinuxClkTck() {
        if (OS_TYPE != OsType.LINUX) {
            return 100L;
        }
        Process proc = null;
        try {
            proc = new ProcessBuilder("getconf", "CLK_TCK").start();
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8));
            String line = reader.readLine();
            proc.waitFor();
            if (line != null && !line.trim().isEmpty()) {
                long hz = Long.parseLong(line.trim());
                if (hz > 0 && hz <= 10000L) {
                    return hz;
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (proc != null) {
                proc.destroy();
            }
        }
        return 100L;
    }

    private static OsType detectOsType() {
        String name = safeProp("os.name", "").toLowerCase(Locale.ROOT);
        if (name.contains("linux")) {
            return OsType.LINUX;
        }
        if (name.contains("mac") || name.contains("darwin")) {
            return OsType.MACOS;
        }
        return OsType.OTHER;
    }

    private static String detectCurrentUser() {
        String propUser = System.getProperty("user.name");
        if (propUser != null && !propUser.trim().isEmpty()) {
            return propUser.trim();
        }
        String envUser = System.getenv("USER");
        return envUser == null ? "unknown" : envUser.trim();
    }

    private static boolean detectRoot(String user) {
        if ("root".equals(user)) {
            return true;
        }
        if (OS_TYPE == OsType.LINUX || OS_TYPE == OsType.MACOS) {
            Process proc = null;
            try {
                proc = new ProcessBuilder("id", "-u").start();
                BufferedReader reader = new BufferedReader(
                        new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8));
                String line = reader.readLine();
                proc.waitFor();
                return line != null && "0".equals(line.trim());
            } catch (Exception ignored) {
                return false;
            } finally {
                if (proc != null) {
                    proc.destroy();
                }
            }
        }
        return false;
    }

    private static String detectHostName() {
        try {
            String host = InetAddress.getLocalHost().getHostName();
            if (host != null && !host.trim().isEmpty()) {
                return host.trim();
            }
        } catch (Exception ignored) {
        }
        String envHost = System.getenv("HOSTNAME");
        if (envHost != null && !envHost.trim().isEmpty()) {
            return envHost.trim();
        }
        return "localhost";
    }

    private static String safeProp(String key, String fallback) {
        String val = System.getProperty(key);
        return val == null ? fallback : val.trim();
    }
}
