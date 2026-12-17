package com.capy.tui;

import com.googlecode.lanterna.TextColor;

/**
 * 将工作台的语义样式映射为当前终端可用的颜色。
 */
public final class Theme {

    private static final String TERM = env("TERM");
    private static final String COLORTERM = env("COLORTERM");
    private static final String DEPTH = env("CAPY_TUI_COLOR");
    private static final boolean NO_COLOR = "none".equals(DEPTH) || !env("NO_COLOR").isEmpty();
    private static final boolean RGB = !NO_COLOR && ("truecolor".equals(DEPTH)
            || DEPTH.isEmpty() && ("truecolor".equals(COLORTERM) || "24bit".equals(COLORTERM)));
    private static final boolean INDEXED = !NO_COLOR && !RGB
            && ("256".equals(DEPTH) || DEPTH.isEmpty() && TERM.contains("256color"));
    private static final boolean LIGHT_BACKGROUND = env("COLORFGBG").matches(".*;(7|15)");
    private static final TextColor DEFAULT = TextColor.ANSI.DEFAULT;

    public static final TextColor BG_BASE = DEFAULT;
    public static final TextColor BG_HEADER = DEFAULT;
    public static final TextColor BG_SELECTED = new TextColor.RGB(59, 61, 79);
    public static final TextColor BG_TAB_ACTIVE = new TextColor.RGB(69, 71, 90);
    public static final TextColor BG_MODAL = DEFAULT;

    public static final TextColor FG_PRIMARY = DEFAULT;
    public static final TextColor FG_NORMAL = DEFAULT;
    public static final TextColor FG_MUTED = DEFAULT;
    public static final TextColor FG_ACCENT = LIGHT_BACKGROUND ? TextColor.ANSI.BLUE : TextColor.ANSI.CYAN;
    public static final TextColor FG_SUCCESS = LIGHT_BACKGROUND ? TextColor.ANSI.GREEN : TextColor.ANSI.GREEN_BRIGHT;
    public static final TextColor FG_WARN = LIGHT_BACKGROUND ? DEFAULT : TextColor.ANSI.YELLOW_BRIGHT;
    public static final TextColor FG_DANGER = LIGHT_BACKGROUND ? TextColor.ANSI.RED : TextColor.ANSI.RED_BRIGHT;
    public static final TextColor FG_BORDER = DEFAULT;
    public static final TextColor FG_BORDER_ACTIVE = FG_ACCENT;

    static TextColor color(TextColor color) {
        if (NO_COLOR) {
            return DEFAULT;
        }
        if (color == BG_SELECTED || color == BG_TAB_ACTIVE) {
            if (RGB) {
                return color;
            }
            if (INDEXED) {
                return TextColor.Indexed.fromRGB(color.getRed(), color.getGreen(), color.getBlue());
            }
            return DEFAULT;
        }
        return color;
    }

    static boolean isSelection(TextColor color) {
        return color == BG_SELECTED || color == BG_TAB_ACTIVE;
    }

    static boolean isInverse(TextColor color) {
        return !RGB && !INDEXED && isSelection(color);
    }

    private static String env(String key) {
        String value = System.getenv(key);
        return value == null ? "" : value.toLowerCase(java.util.Locale.ROOT);
    }

    private Theme() {
    }
}
