package com.systool.tui.view;

import com.systool.model.JavaProcessInfo;
import com.systool.model.ThreadDumpSnapshot;
import com.systool.model.ThreadInfo;
import com.systool.tui.AppState;
import com.systool.tui.RenderCanvas;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * TUI 视图共享辅助计算（过滤、排序、响应式分栏矩形计算）。
 */
public final class ViewUtils {

    public static final class SplitLayout {
        public final int leftX, leftY, leftW, leftH;
        public final int rightX, rightY, rightW, rightH;

        public SplitLayout(int lx, int ly, int lw, int lh, int rx, int ry, int rw, int rh) {
            this.leftX = lx;
            this.leftY = ly;
            this.leftW = lw;
            this.leftH = lh;
            this.rightX = rx;
            this.rightY = ry;
            this.rightW = rw;
            this.rightH = rh;
        }
    }

    private ViewUtils() {
    }

    public static SplitLayout computeSplit(int x, int y, int w, int h) {
        if (w >= 120) {
            int lw = (int) Math.round(w * 0.54);
            int rw = w - lw;
            return new SplitLayout(x, y, lw, h, x + lw, y, rw, h);
        } else {
            int lh = Math.max(8, (int) Math.round(h * 0.52));
            int rh = Math.max(5, h - lh);
            return new SplitLayout(x, y, w, lh, x, y + lh, w, rh);
        }
    }

    public static List<JavaProcessInfo> filterAndSortProcesses(AppState state) {
        List<JavaProcessInfo> raw = state.getProcessList();
        String kw = state.getProcessFilter().trim().toLowerCase(Locale.ROOT);
        List<JavaProcessInfo> filtered = new ArrayList<JavaProcessInfo>();
        for (int i = 0; i < raw.size(); i++) {
            JavaProcessInfo p = raw.get(i);
            if (!kw.isEmpty()) {
                String hay = (p.getPid() + " " + p.getAppName() + " " + p.getMainClass()
                        + " " + p.getOwnerUser() + " " + p.getCommandLine()).toLowerCase(Locale.ROOT);
                if (!hay.contains(kw)) {
                    continue;
                }
            }
            filtered.add(p);
        }

        final AppState.SortMode sort = state.getProcessSortMode();
        Collections.sort(filtered, new Comparator<JavaProcessInfo>() {
            @Override
            public int compare(JavaProcessInfo a, JavaProcessInfo b) {
                if (sort == AppState.SortMode.MEM) {
                    return Long.compare(b.getRssKb(), a.getRssKb());
                }
                if (sort == AppState.SortMode.PID) {
                    return Integer.compare(a.getPid(), b.getPid());
                }
                return Double.compare(b.getCpuPercent(), a.getCpuPercent());
            }
        });
        return filtered;
    }

    public static List<ThreadInfo> filterThreads(AppState state) {
        ThreadDumpSnapshot dump = state.getThreadDump();
        if (dump == null) {
            return Collections.emptyList();
        }
        ThreadInfo.ThreadState stFilter = state.getJstackStateFilter();
        String kw = state.getJstackFilter().trim().toLowerCase(Locale.ROOT);
        List<ThreadInfo> all = dump.getThreads();
        List<ThreadInfo> out = new ArrayList<ThreadInfo>();
        for (int i = 0; i < all.size(); i++) {
            ThreadInfo t = all.get(i);
            if (stFilter != null && t.getState() != stFilter) {
                continue;
            }
            if (!kw.isEmpty()) {
                boolean hit = t.getName().toLowerCase(Locale.ROOT).contains(kw)
                        || t.getNidHex().toLowerCase(Locale.ROOT).contains(kw);
                if (!hit) {
                    for (int f = 0; f < t.getStackFrames().size(); f++) {
                        if (t.getStackFrames().get(f).toLowerCase(Locale.ROOT).contains(kw)) {
                            hit = true;
                            break;
                        }
                    }
                }
                if (!hit) {
                    continue;
                }
            }
            out.add(t);
        }
        return out;
    }

    public static int computeScrollStart(int cursor, int total, int visibleRows) {
        if (total <= visibleRows || visibleRows <= 0) {
            return 0;
        }
        int clamped = Math.max(0, Math.min(cursor, total - 1));
        int half = visibleRows / 2;
        int start = Math.max(0, clamped - half);
        if (start + visibleRows > total) {
            start = total - visibleRows;
        }
        return Math.max(0, start);
    }

    public static void drawEmptyHint(RenderCanvas canvas, int x, int y, int w, int h, String title, String msg) {
        canvas.drawBox(x, y, w, h, title, true);
        if (h > 4 && w > 6) {
            canvas.drawText(x + 2, y + 2, msg, com.systool.tui.Theme.FG_WARN, com.systool.tui.Theme.BG_BASE, w - 4, false);
        }
    }
}
