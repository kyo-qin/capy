package com.capy.tui.view;

import com.googlecode.lanterna.TextColor;
import com.capy.model.NetworkAnalysisResult;
import com.capy.model.NetworkConnectionItem;
import com.capy.model.NetworkEndpointAggregate;
import com.capy.model.NetworkHostAggregate;
import com.capy.model.NetworkListenAggregate;
import com.capy.model.NetworkStateAggregate;
import com.capy.tui.AppState;
import com.capy.tui.RenderCanvas;
import com.capy.tui.Theme;
import com.capy.util.DisplayWidthUtils;
import com.capy.util.FormatUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * [8] 网络连接四维聚合视图（远端IP:端口 / 远端IP汇总 / 本地监听端口 / 原始明细 + 状态分布条）。
 */
public final class NetworkView {

    private static final String[] SUB_VIEW_NAMES = new String[]{
            "远端IP:端口(查下游)", "远端IP汇总(查上游打满)", "本地监听端口", "原始连接明细"
    };

    private NetworkView() {
    }

    public static void render(RenderCanvas canvas, AppState state, int x, int y, int w, int h) {
        if (state.getSelectedProcess() == null) {
            ViewUtils.drawEmptyHint(canvas, x, y, w, h, "[8] 网络连接聚合", "请先在 [1] 应用发现 页锁定目标进程");
            return;
        }
        NetworkAnalysisResult net = state.getNetworkResult();
        if (net == null) {
            ViewUtils.drawEmptyHint(canvas, x, y, w, h, "[8] 网络连接聚合", "正在采集网络连接（按 r 刷新）...");
            return;
        }

        // 顶部状态分布与告警
        canvas.drawPanel(x, y, w, 5, "网络连接概览 [" + net.getSourceDescription() + "]", false);
        StringBuilder stateLine = new StringBuilder("总连接:" + net.getTotalRawCount() + "  ");
        for (int i = 0; i < Math.min(5, net.getStateAggregates().size()); i++) {
            NetworkStateAggregate sa = net.getStateAggregates().get(i);
            stateLine.append(sa.getState()).append(":").append(sa.getCount())
                    .append("(").append(FormatUtils.formatPercent(sa.getPercentage())).append(")  ");
        }
        canvas.drawText(x + 2, y + 1, stateLine.toString(), Theme.FG_ACCENT, Theme.BG_BASE, w - 4, true);

        String alertText = net.getAlerts().isEmpty()
                ? "状态: 未发现 CLOSE_WAIT/TIME_WAIT 异常告警"
                : "告警: " + net.getAlerts().get(0);
        canvas.drawText(x + 2, y + 2, alertText,
                net.getAlerts().isEmpty() ? Theme.FG_SUCCESS : Theme.FG_DANGER, Theme.BG_BASE, w - 4, false);

        String portInfo = state.getManualPort() != null ? (" | 过滤端口:" + state.getManualPort()) : "";
        canvas.drawText(x + 2, y + 3,
                "当前视图:[" + SUB_VIEW_NAMES[state.getNetworkSubView()] + "]" + portInfo
                        + (state.getNetworkFilter().isEmpty() ? "" : " | 关键字:" + state.getNetworkFilter())
                        + "   (v:切四维视图  /:过滤  p:指定过滤端口  r:刷新)",
                Theme.FG_MUTED, Theme.BG_BASE, w - 4, false);

        int bodyY = y + 5;
        int bodyH = Math.max(4, h - 5);
        canvas.drawPanel(x, bodyY, w, bodyH, SUB_VIEW_NAMES[state.getNetworkSubView()], true);

        int innerX = x + 1;
        int innerW = w - 2;
        int rows = Math.max(1, bodyH - 3);
        String kw = state.getNetworkFilter().trim().toLowerCase(Locale.ROOT);
        int view = state.getNetworkSubView();

        if (view == 0) {
            renderEndpoints(canvas, state, net, innerX, bodyY, innerW, rows, kw);
        } else if (view == 1) {
            renderHosts(canvas, state, net, innerX, bodyY, innerW, rows, kw);
        } else if (view == 2) {
            renderListens(canvas, state, net, innerX, bodyY, innerW, rows, kw);
        } else {
            renderRaw(canvas, state, net, innerX, bodyY, innerW, rows, kw);
        }
    }

    private static void renderEndpoints(
            RenderCanvas canvas, AppState state, NetworkAnalysisResult net,
            int x, int y, int w, int rows, String kw) {
        List<NetworkEndpointAggregate> list = filterEndpoints(net, kw);
        int epW = Math.max(18, w - 38);
        String hdr = DisplayWidthUtils.padRightToWidth("协议", 5) + " "
                + DisplayWidthUtils.padRightToWidth("远端目标 IP:端口", epW) + " "
                + DisplayWidthUtils.padLeftToWidth("总计", 6) + " "
                + DisplayWidthUtils.padLeftToWidth("ESTAB", 7) + " "
                + DisplayWidthUtils.padLeftToWidth("CL_WAIT", 8) + " "
                + DisplayWidthUtils.padLeftToWidth("TM_WAIT", 8);
        canvas.drawPaddedText(x, y + 1, hdr, Theme.FG_ACCENT, Theme.BG_HEADER, w, true);
        int cursor = Math.min(state.getNetworkCursor(), Math.max(0, list.size() - 1));
        int start = ViewUtils.computeScrollStart(cursor, list.size(), rows);
        for (int i = 0; i < rows && start + i < list.size(); i++) {
            int idx = start + i;
            NetworkEndpointAggregate ea = list.get(idx);
            boolean sel = (idx == cursor);
            String line = DisplayWidthUtils.padRightToWidth(ea.getProtocol(), 5) + " "
                    + DisplayWidthUtils.padRightToWidth(ea.getEndpoint(), epW) + " "
                    + DisplayWidthUtils.padLeftToWidth(String.valueOf(ea.getTotalCount()), 6) + " "
                    + DisplayWidthUtils.padLeftToWidth(String.valueOf(ea.getEstablishedCount()), 7) + " "
                    + DisplayWidthUtils.padLeftToWidth(String.valueOf(ea.getCloseWaitCount()), 8) + " "
                    + DisplayWidthUtils.padLeftToWidth(String.valueOf(ea.getTimeWaitCount()), 8);
            TextColor fg = ea.getCloseWaitCount() >= 10 ? Theme.FG_DANGER : Theme.FG_NORMAL;
            canvas.drawPaddedText(x, y + 2 + i, line, fg, sel ? Theme.BG_SELECTED : Theme.BG_BASE, w, sel);
        }
    }

    private static void renderHosts(
            RenderCanvas canvas, AppState state, NetworkAnalysisResult net,
            int x, int y, int w, int rows, String kw) {
        List<NetworkHostAggregate> list = filterHosts(net, kw);
        int ipW = Math.max(18, w - 38);
        String hdr = DisplayWidthUtils.padRightToWidth("远端 IP 地址", ipW) + " "
                + DisplayWidthUtils.padLeftToWidth("总连接", 7) + " "
                + DisplayWidthUtils.padLeftToWidth("ESTAB", 7) + " "
                + DisplayWidthUtils.padLeftToWidth("CL_WAIT", 8) + " "
                + DisplayWidthUtils.padLeftToWidth("TM_WAIT", 8) + " "
                + DisplayWidthUtils.padLeftToWidth("端口数", 6);
        canvas.drawPaddedText(x, y + 1, hdr, Theme.FG_ACCENT, Theme.BG_HEADER, w, true);
        int cursor = Math.min(state.getNetworkCursor(), Math.max(0, list.size() - 1));
        int start = ViewUtils.computeScrollStart(cursor, list.size(), rows);
        for (int i = 0; i < rows && start + i < list.size(); i++) {
            int idx = start + i;
            NetworkHostAggregate ha = list.get(idx);
            boolean sel = (idx == cursor);
            String line = DisplayWidthUtils.padRightToWidth(ha.getRemoteIp(), ipW) + " "
                    + DisplayWidthUtils.padLeftToWidth(String.valueOf(ha.getTotalCount()), 7) + " "
                    + DisplayWidthUtils.padLeftToWidth(String.valueOf(ha.getEstablishedCount()), 7) + " "
                    + DisplayWidthUtils.padLeftToWidth(String.valueOf(ha.getCloseWaitCount()), 8) + " "
                    + DisplayWidthUtils.padLeftToWidth(String.valueOf(ha.getTimeWaitCount()), 8) + " "
                    + DisplayWidthUtils.padLeftToWidth(String.valueOf(ha.getDistinctPortCount()), 6);
            TextColor fg = ha.getTotalCount() >= 200 ? Theme.FG_WARN : Theme.FG_NORMAL;
            canvas.drawPaddedText(x, y + 2 + i, line, fg, sel ? Theme.BG_SELECTED : Theme.BG_BASE, w, sel);
        }
    }

    private static void renderListens(
            RenderCanvas canvas, AppState state, NetworkAnalysisResult net,
            int x, int y, int w, int rows, String kw) {
        List<NetworkListenAggregate> list = filterListens(net, kw);
        int addrW = Math.max(18, w - 34);
        String hdr = DisplayWidthUtils.padRightToWidth("协议", 5) + " "
                + DisplayWidthUtils.padRightToWidth("本地监听地址", addrW) + " "
                + DisplayWidthUtils.padLeftToWidth("总连入", 8) + " "
                + DisplayWidthUtils.padLeftToWidth("ESTAB", 8) + " "
                + DisplayWidthUtils.padLeftToWidth("CL_WAIT", 8);
        canvas.drawPaddedText(x, y + 1, hdr, Theme.FG_ACCENT, Theme.BG_HEADER, w, true);
        int cursor = Math.min(state.getNetworkCursor(), Math.max(0, list.size() - 1));
        int start = ViewUtils.computeScrollStart(cursor, list.size(), rows);
        for (int i = 0; i < rows && start + i < list.size(); i++) {
            int idx = start + i;
            NetworkListenAggregate la = list.get(idx);
            boolean sel = (idx == cursor);
            String line = DisplayWidthUtils.padRightToWidth(la.getProtocol(), 5) + " "
                    + DisplayWidthUtils.padRightToWidth(la.getLocalAddress(), addrW) + " "
                    + DisplayWidthUtils.padLeftToWidth(String.valueOf(la.getInboundTotalCount()), 8) + " "
                    + DisplayWidthUtils.padLeftToWidth(String.valueOf(la.getInboundEstablishedCount()), 8) + " "
                    + DisplayWidthUtils.padLeftToWidth(String.valueOf(la.getInboundCloseWaitCount()), 8);
            canvas.drawPaddedText(x, y + 2 + i, line, Theme.FG_NORMAL,
                    sel ? Theme.BG_SELECTED : Theme.BG_BASE, w, sel);
        }
    }

    private static void renderRaw(
            RenderCanvas canvas, AppState state, NetworkAnalysisResult net,
            int x, int y, int w, int rows, String kw) {
        List<NetworkConnectionItem> list = filterRaw(net, kw);
        int halfW = Math.max(14, (w - 22) / 2);
        String hdr = DisplayWidthUtils.padRightToWidth("协议", 5) + " "
                + DisplayWidthUtils.padRightToWidth("本地地址", halfW) + " "
                + DisplayWidthUtils.padRightToWidth("远端地址", halfW) + " "
                + DisplayWidthUtils.padRightToWidth("状态", 13);
        canvas.drawPaddedText(x, y + 1, hdr, Theme.FG_ACCENT, Theme.BG_HEADER, w, true);
        int cursor = Math.min(state.getNetworkCursor(), Math.max(0, list.size() - 1));
        int start = ViewUtils.computeScrollStart(cursor, list.size(), rows);
        for (int i = 0; i < rows && start + i < list.size(); i++) {
            int idx = start + i;
            NetworkConnectionItem c = list.get(idx);
            boolean sel = (idx == cursor);
            String line = DisplayWidthUtils.padRightToWidth(c.getProtocol(), 5) + " "
                    + DisplayWidthUtils.padRightToWidth(c.getLocalAddressText(), halfW) + " "
                    + DisplayWidthUtils.padRightToWidth(c.getRemoteAddressText(), halfW) + " "
                    + DisplayWidthUtils.padRightToWidth(c.getState(), 13);
            TextColor fg = "CLOSE_WAIT".equals(c.getState()) ? Theme.FG_DANGER : Theme.FG_NORMAL;
            canvas.drawPaddedText(x, y + 2 + i, line, fg, sel ? Theme.BG_SELECTED : Theme.BG_BASE, w, sel);
        }
    }
    public static int visibleRowCount(AppState state) {
        return visibleRowKeys(state).size();
    }

    public static List<String> visibleRowKeys(AppState state) {
        NetworkAnalysisResult result = state.getNetworkResult();
        List<String> keys = new ArrayList<String>();
        if (result == null) {
            return keys;
        }
        String query = state.getNetworkFilter().trim().toLowerCase(Locale.ROOT);
        switch (state.getNetworkSubView()) {
            case 0:
                for (NetworkEndpointAggregate row : filterEndpoints(result, query)) {
                    keys.add(row.getProtocol() + " " + row.getEndpoint());
                }
                break;
            case 1:
                for (NetworkHostAggregate row : filterHosts(result, query)) {
                    keys.add(row.getRemoteIp());
                }
                break;
            case 2:
                for (NetworkListenAggregate row : filterListens(result, query)) {
                    keys.add(row.getProtocol() + " " + row.getLocalAddress());
                }
                break;
            default:
                for (NetworkConnectionItem row : filterRaw(result, query)) {
                    keys.add(row.getProtocol() + " " + row.getLocalAddressText() + " " + row.getRemoteAddressText());
                }
        }
        return keys;
    }

    private static List<NetworkEndpointAggregate> filterEndpoints(NetworkAnalysisResult net, String kw) {
        List<NetworkEndpointAggregate> list = new ArrayList<NetworkEndpointAggregate>();
        for (int i = 0; i < net.getEndpointAggregates().size(); i++) {
            NetworkEndpointAggregate ea = net.getEndpointAggregates().get(i);
            if (kw.isEmpty() || ea.getEndpoint().toLowerCase(Locale.ROOT).contains(kw)) {
                list.add(ea);
            }
        }
        return list;
    }

    private static List<NetworkHostAggregate> filterHosts(NetworkAnalysisResult net, String kw) {
        List<NetworkHostAggregate> list = new ArrayList<NetworkHostAggregate>();
        for (int i = 0; i < net.getHostAggregates().size(); i++) {
            NetworkHostAggregate ha = net.getHostAggregates().get(i);
            if (kw.isEmpty() || ha.getRemoteIp().toLowerCase(Locale.ROOT).contains(kw)) {
                list.add(ha);
            }
        }
        return list;
    }

    private static List<NetworkListenAggregate> filterListens(NetworkAnalysisResult net, String kw) {
        List<NetworkListenAggregate> list = new ArrayList<NetworkListenAggregate>();
        for (int i = 0; i < net.getListenAggregates().size(); i++) {
            NetworkListenAggregate la = net.getListenAggregates().get(i);
            if (kw.isEmpty() || la.getLocalAddress().toLowerCase(Locale.ROOT).contains(kw)) {
                list.add(la);
            }
        }
        return list;
    }

    private static List<NetworkConnectionItem> filterRaw(NetworkAnalysisResult net, String kw) {
        List<NetworkConnectionItem> list = new ArrayList<NetworkConnectionItem>();
        for (int i = 0; i < net.getRawConnections().size(); i++) {
            NetworkConnectionItem item = net.getRawConnections().get(i);
            if (kw.isEmpty()
                    || item.getLocalAddressText().toLowerCase(Locale.ROOT).contains(kw)
                    || item.getRemoteAddressText().toLowerCase(Locale.ROOT).contains(kw)
                    || item.getState().toLowerCase(Locale.ROOT).contains(kw)) {
                list.add(item);
            }
        }
        return list;
    }
}
