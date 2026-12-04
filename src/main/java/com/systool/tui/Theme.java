package com.systool.tui;

import com.googlecode.lanterna.TextColor;

/**
 * TUI 统一深色高对比主题配色定义。
 */
public final class Theme {

    public static final TextColor BG_BASE = TextColor.ANSI.BLACK;
    public static final TextColor BG_HEADER = new TextColor.RGB(18, 28, 45);
    public static final TextColor BG_SELECTED = new TextColor.RGB(31, 78, 120);
    public static final TextColor BG_TAB_ACTIVE = new TextColor.RGB(24, 112, 168);
    public static final TextColor BG_MODAL = new TextColor.RGB(22, 30, 44);
    public static final TextColor BG_TOAST = new TextColor.RGB(26, 62, 42);

    public static final TextColor FG_PRIMARY = TextColor.ANSI.WHITE_BRIGHT;
    public static final TextColor FG_NORMAL = new TextColor.RGB(205, 214, 224);
    public static final TextColor FG_MUTED = new TextColor.RGB(130, 145, 165);
    public static final TextColor FG_ACCENT = TextColor.ANSI.CYAN_BRIGHT;
    public static final TextColor FG_SUCCESS = TextColor.ANSI.GREEN_BRIGHT;
    public static final TextColor FG_WARN = TextColor.ANSI.YELLOW_BRIGHT;
    public static final TextColor FG_DANGER = TextColor.ANSI.RED_BRIGHT;
    public static final TextColor FG_BORDER = new TextColor.RGB(72, 92, 118);
    public static final TextColor FG_BORDER_ACTIVE = TextColor.ANSI.CYAN_BRIGHT;

    private Theme() {
    }
}
