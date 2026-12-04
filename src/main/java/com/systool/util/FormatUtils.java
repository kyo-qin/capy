package com.systool.util;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 数值、时间、HTML 转义与文件命名通用格式化工具。
 */
public final class FormatUtils {

    private FormatUtils() {
    }

    public static String formatKb(long kb) {
        if (kb < 0) {
            return "-";
        }
        if (kb < 1024L) {
            return kb + " KB";
        }
        double mb = kb / 1024.0;
        if (mb < 1024.0) {
            return String.format(Locale.ROOT, "%.1f MB", mb);
        }
        double gb = mb / 1024.0;
        return String.format(Locale.ROOT, "%.2f GB", gb);
    }

    public static String formatBytes(long bytes) {
        if (bytes < 0) {
            return "-";
        }
        if (bytes < 1024L) {
            return bytes + " B";
        }
        return formatKb(bytes / 1024L);
    }

    public static String formatPercent(double val) {
        if (Double.isNaN(val) || val < 0) {
            return "-";
        }
        return String.format(Locale.ROOT, "%.1f%%", val);
    }

    public static String formatDouble(double val, int decimals) {
        if (Double.isNaN(val) || val < 0) {
            return "-";
        }
        return String.format(Locale.ROOT, "%." + decimals + "f", val);
    }

    public static String formatTimestamp(long millis) {
        if (millis <= 0) {
            return "-";
        }
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
        return sdf.format(new Date(millis));
    }

    public static String formatShortTime(long millis) {
        if (millis <= 0) {
            return "--:--:--";
        }
        SimpleDateFormat sdf = new SimpleDateFormat("HH:mm:ss", Locale.ROOT);
        return sdf.format(new Date(millis));
    }

    public static String formatFileTimestamp(long millis) {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT);
        return sdf.format(new Date(millis));
    }

    public static String sanitizeFileName(String name) {
        if (name == null || name.trim().isEmpty()) {
            return "java-app";
        }
        String cleaned = name.trim().replaceAll("[^A-Za-z0-9._-]", "_");
        if (cleaned.length() > 40) {
            cleaned = cleaned.substring(0, 40);
        }
        return cleaned.isEmpty() ? "java-app" : cleaned;
    }

    public static String escapeHtml(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '&':
                    sb.append("&amp;");
                    break;
                case '<':
                    sb.append("&lt;");
                    break;
                case '>':
                    sb.append("&gt;");
                    break;
                case '"':
                    sb.append("&quot;");
                    break;
                case '\'':
                    sb.append("&#39;");
                    break;
                default:
                    sb.append(c);
                    break;
            }
        }
        return sb.toString();
    }

    public static String safeString(String s) {
        return s == null ? "" : s;
    }

    public static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }
}
