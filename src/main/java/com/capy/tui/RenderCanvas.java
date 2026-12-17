package com.capy.tui;

import com.googlecode.lanterna.SGR;
import com.googlecode.lanterna.TextColor;
import com.googlecode.lanterna.graphics.TextGraphics;
import com.capy.util.DisplayWidthUtils;

import java.util.List;

/**
 * 封装 Lanterna TextGraphics 的双缓冲安全绘制画布（边界裁剪、CJK 宽度对齐、边框、进度条、Sparkline、表格）。
 */
public class RenderCanvas {

    private static final char[] SPARK_CHARS = new char[]{'.', ':', '-', '=', '+', '*', '#', '@'};

    private final TextGraphics g;
    private final int width;
    private final int height;

    public RenderCanvas(TextGraphics g, int width, int height) {
        this.g = g;
        this.width = width;
        this.height = height;
    }

    public int getWidth() {
        return width;
    }

    public int getHeight() {
        return height;
    }

    public void fillRect(int x, int y, int w, int h, TextColor bg) {
        if (w <= 0 || h <= 0) {
            return;
        }
        int x1 = Math.max(0, x);
        int y1 = Math.max(0, y);
        int x2 = Math.min(width, x + w);
        int y2 = Math.min(height, y + h);
        if (x1 >= x2 || y1 >= y2) {
            return;
        }
        g.setBackgroundColor(Theme.color(bg));
        g.setForegroundColor(Theme.color(Theme.FG_NORMAL));
        String spaces = repeatChar(' ', x2 - x1);
        for (int row = y1; row < y2; row++) {
            g.putString(x1, row, spaces);
        }
    }

    public void drawText(int x, int y, String text, TextColor fg, TextColor bg, int maxCols, boolean bold) {
        if (y < 0 || y >= height || x >= width || maxCols <= 0 || text == null) {
            return;
        }
        int startX = Math.max(0, x);
        int avail = Math.min(maxCols, width - startX);
        if (avail <= 0) {
            return;
        }
        String fitted = DisplayWidthUtils.truncateToWidth(text, avail);
        put(startX, y, fitted, fg, bg, bold);
    }

    public void drawPaddedText(int x, int y, String text, TextColor fg, TextColor bg, int targetCols, boolean bold) {
        if (y < 0 || y >= height || x >= width || targetCols <= 0) {
            return;
        }
        int startX = Math.max(0, x);
        int avail = Math.min(targetCols, width - startX);
        if (avail <= 0) {
            return;
        }
        String fitted = DisplayWidthUtils.padRightToWidth(text == null ? "" : text, avail);
        put(startX, y, fitted, fg, bg, bold);
    }

    private void put(int x, int y, String text, TextColor fg, TextColor bg, boolean bold) {
        boolean selected = Theme.isSelection(bg);
        g.setForegroundColor(selected ? (Theme.isInverse(bg) ? TextColor.ANSI.DEFAULT : TextColor.ANSI.WHITE_BRIGHT)
                : Theme.color(fg));
        g.setBackgroundColor(Theme.color(bg));
        if (Theme.isInverse(bg)) {
            g.putString(x, y, text, SGR.REVERSE);
        } else if (bold) {
            g.putString(x, y, text, SGR.BOLD);
        } else {
            g.putString(x, y, text);
        }
    }

    public void drawPanel(int x, int y, int w, int h, String title, boolean focused) {
        if (w < 4 || h < 3 || x >= width || y >= height) {
            return;
        }
        drawText(x + 1, y, (focused ? "> " : "  ") + title,
                focused ? Theme.FG_ACCENT : Theme.FG_PRIMARY, Theme.BG_BASE, w - 2, true);
    }

    public void drawBox(int x, int y, int w, int h, String title, boolean active) {
        if (w < 4 || h < 3 || x >= width || y >= height) {
            return;
        }
        int maxW = Math.min(w, width - x);
        int maxH = Math.min(h, height - y);
        if (maxW < 4 || maxH < 3) {
            return;
        }
        TextColor borderColor = active ? Theme.FG_BORDER_ACTIVE : Theme.FG_BORDER;
        fillRect(x, y, maxW, maxH, Theme.BG_BASE);
        g.setForegroundColor(Theme.color(borderColor));
        g.setBackgroundColor(Theme.color(Theme.BG_BASE));

        String topLine = "+" + repeatChar('-', maxW - 2) + "+";
        String botLine = topLine;
        g.putString(x, y, topLine);
        g.putString(x, y + maxH - 1, botLine);
        for (int r = 1; r < maxH - 1; r++) {
            g.setCharacter(x, y + r, '|');
            g.setCharacter(x + maxW - 1, y + r, '|');
        }
        if (title != null && !title.isEmpty() && maxW > 6) {
            String t = " " + DisplayWidthUtils.truncateToWidth(title, maxW - 6) + " ";
            drawText(x + 2, y, t, active ? Theme.FG_ACCENT : Theme.FG_PRIMARY, Theme.BG_BASE, maxW - 4, active);
        }
    }

    public void drawProgressBar(int x, int y, int barWidth, double pct, TextColor fillColor) {
        if (barWidth < 3 || y < 0 || y >= height || x >= width) {
            return;
        }
        int avail = Math.min(barWidth, width - x);
        double clamped = Math.max(0.0, Math.min(100.0, Double.isNaN(pct) ? 0.0 : pct));
        int filled = (int) Math.round((clamped / 100.0) * avail);
        if (filled > 0) {
            drawText(x, y, repeatChar('#', filled), fillColor, Theme.BG_BASE, filled, false);
        }
        if (filled < avail) {
            drawText(x + filled, y, repeatChar('-', avail - filled), Theme.FG_MUTED, Theme.BG_BASE, avail - filled, false);
        }
    }

    public void drawSparkline(int x, int y, int maxCols, List<Double> values, double maxScale, TextColor color) {
        if (values == null || values.isEmpty() || maxCols <= 0 || y < 0 || y >= height) {
            return;
        }
        int start = Math.max(0, values.size() - maxCols);
        StringBuilder sb = new StringBuilder();
        double denom = maxScale > 0 ? maxScale : 100.0;
        for (int i = start; i < values.size(); i++) {
            double v = values.get(i);
            if (v < 0 || Double.isNaN(v)) {
                sb.append(' ');
                continue;
            }
            double ratio = Math.max(0.0, Math.min(1.0, v / denom));
            int idx = (int) Math.round(ratio * (SPARK_CHARS.length - 1));
            sb.append(SPARK_CHARS[idx]);
        }
        drawText(x, y, sb.toString(), color, Theme.BG_BASE, maxCols, false);
    }

    /**
     * 绘制可滚动多行文本区域（自动折行）。
     */
    public int drawWrappedLines(
            int x,
            int y,
            int w,
            int h,
            List<String> rawLines,
            int scrollOffset,
            TextColor defaultFg) {
        if (w <= 0 || h <= 0 || x >= width || y >= height || rawLines == null) {
            return 0;
        }
        List<String> wrapped = new java.util.ArrayList<String>();
        for (int i = 0; i < rawLines.size(); i++) {
            wrapped.addAll(DisplayWidthUtils.wrapLines(rawLines.get(i), w));
        }
        int maxScroll = Math.max(0, wrapped.size() - h);
        int offset = Math.max(0, Math.min(scrollOffset, maxScroll));
        for (int r = 0; r < h && offset + r < wrapped.size(); r++) {
            String line = wrapped.get(offset + r);
            TextColor fg = defaultFg;
            if (line.startsWith("严重") || line.startsWith("DEADLOCK")) {
                fg = Theme.FG_DANGER;
            } else if (line.startsWith("警告") || line.contains("waiting to lock") || line.contains("BLOCKED")) {
                fg = Theme.FG_WARN;
            }
            drawText(x, y + r, line, fg, Theme.BG_BASE, w, false);
        }
        return maxScroll;
    }

    private static String repeatChar(char c, int count) {
        if (count <= 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder(count);
        for (int i = 0; i < count; i++) {
            sb.append(c);
        }
        return sb.toString();
    }
}
