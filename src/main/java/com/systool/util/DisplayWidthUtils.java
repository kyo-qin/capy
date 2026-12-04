package com.systool.util;

import com.googlecode.lanterna.TerminalTextUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * 终端宽字符（CJK 中文/全角符号）显示宽度计算、安全截断与对齐工具。
 */
public final class DisplayWidthUtils {

    private DisplayWidthUtils() {
    }

    /**
     * 计算单个字符在终端中占用的列宽（1 或 2）。
     */
    public static int charWidth(char ch) {
        if (ch < 32 || ch == 127) {
            return 0;
        }
        if (ch <= 0x7E) {
            return 1;
        }
        if ((ch >= 0x2500 && ch <= 0x259F) || (ch >= 0x2190 && ch <= 0x21FF)) {
            return 1;
        }
        if (TerminalTextUtils.isCharCJK(ch)) {
            return 2;
        }
        if ((ch >= 0x3000 && ch <= 0x303F)
                || (ch >= 0xFF00 && ch <= 0xFFEF)
                || (ch >= 0x4E00 && ch <= 0x9FFF)) {
            return 2;
        }
        return 1;
    }

    /**
     * 计算字符串的总终端显示列宽。
     */
    public static int displayWidth(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int width = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '\t') {
                width += 2;
            } else {
                width += charWidth(ch);
            }
        }
        return width;
    }

    /**
     * 清理控制字符并将制表符替换为空格。
     */
    public static String sanitizeForTerminal(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '\t') {
                sb.append("  ");
            } else if (ch == '\n' || ch == '\r') {
                sb.append(' ');
            } else if (ch >= 32 && ch != 127) {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    /**
     * 按最大列宽安全截断字符串，保证不会超出目标列宽或切断宽字符。
     */
    public static String truncateToWidth(String text, int maxWidth) {
        if (maxWidth <= 0 || text == null || text.isEmpty()) {
            return "";
        }
        String clean = sanitizeForTerminal(text);
        if (displayWidth(clean) <= maxWidth) {
            return clean;
        }
        if (maxWidth == 1) {
            return ".";
        }
        int limit = maxWidth - 1;
        StringBuilder sb = new StringBuilder();
        int current = 0;
        for (int i = 0; i < clean.length(); i++) {
            char ch = clean.charAt(i);
            int w = charWidth(ch);
            if (current + w > limit) {
                break;
            }
            sb.append(ch);
            current += w;
        }
        sb.append('…');
        return sb.toString();
    }

    /**
     * 截断并右补空格至固定显示列宽。
     */
    public static String padRightToWidth(String text, int targetWidth) {
        if (targetWidth <= 0) {
            return "";
        }
        String truncated = truncateToWidth(text, targetWidth);
        int used = displayWidth(truncated);
        int spaces = targetWidth - used;
        if (spaces <= 0) {
            return truncated;
        }
        StringBuilder sb = new StringBuilder(truncated.length() + spaces);
        sb.append(truncated);
        for (int i = 0; i < spaces; i++) {
            sb.append(' ');
        }
        return sb.toString();
    }

    /**
     * 截断并左补空格至固定显示列宽。
     */
    public static String padLeftToWidth(String text, int targetWidth) {
        if (targetWidth <= 0) {
            return "";
        }
        String truncated = truncateToWidth(text, targetWidth);
        int used = displayWidth(truncated);
        int spaces = targetWidth - used;
        if (spaces <= 0) {
            return truncated;
        }
        StringBuilder sb = new StringBuilder(truncated.length() + spaces);
        for (int i = 0; i < spaces; i++) {
            sb.append(' ');
        }
        sb.append(truncated);
        return sb.toString();
    }

    /**
     * 按指定列宽将长文本拆分为多行（保留原有换行）。
     */
    public static List<String> wrapLines(String text, int maxWidth) {
        List<String> lines = new ArrayList<String>();
        if (text == null || maxWidth <= 0) {
            return lines;
        }
        String[] rawLines = text.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        for (int r = 0; r < rawLines.length; r++) {
            String raw = rawLines[r].replace("\t", "  ");
            if (raw.isEmpty()) {
                lines.add("");
                continue;
            }
            StringBuilder current = new StringBuilder();
            int currentWidth = 0;
            for (int i = 0; i < raw.length(); i++) {
                char ch = raw.charAt(i);
                if (ch < 32 || ch == 127) {
                    continue;
                }
                int w = charWidth(ch);
                if (currentWidth + w > maxWidth && current.length() > 0) {
                    lines.add(current.toString());
                    current.setLength(0);
                    currentWidth = 0;
                }
                current.append(ch);
                currentWidth += w;
            }
            if (current.length() > 0) {
                lines.add(current.toString());
            }
        }
        return lines;
    }
}
