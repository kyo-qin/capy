package com.systool.parser;

import com.systool.model.NetworkAnalysisResult;
import com.systool.model.NetworkConnectionItem;
import com.systool.model.NetworkEndpointAggregate;
import com.systool.model.NetworkHostAggregate;
import com.systool.model.NetworkListenAggregate;
import com.systool.model.NetworkStateAggregate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 网络连接解析与四维聚合引擎（兼容 lsof、ss -tanp/-uanp、只读 ss -tan/-uan 与 /proc/net）。
 */
public final class NetworkParser {

    public static final int MAX_RAW_DISPLAY_ITEMS = 1000;

    private static final Pattern LSOF_STATE_PATTERN = Pattern.compile("\\(([^)]+)\\)\\s*$");
    private static final Pattern SS_PID_PATTERN = Pattern.compile("pid=(\\d+)");

    private NetworkParser() {
    }

    /**
     * 解析 macOS / Linux lsof -nP -i -a -p <pid> 输出。
     */
    public static List<NetworkConnectionItem> parseLsof(String output) {
        List<NetworkConnectionItem> items = new ArrayList<NetworkConnectionItem>();
        if (output == null || output.trim().isEmpty()) {
            return items;
        }
        String[] lines = output.replace("\r\n", "\n").split("\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty() || line.startsWith("COMMAND ")) {
                continue;
            }
            if (!line.contains(" TCP ") && !line.contains(" UDP ")) {
                continue;
            }
            String proto = line.contains(" UDP ") ? "UDP" : "TCP";
            String state = "UDP".equals(proto) ? "UDP" : "UNKNOWN";
            String body = line;

            Matcher sm = LSOF_STATE_PATTERN.matcher(line);
            if (sm.find()) {
                state = sm.group(1).trim().toUpperCase(Locale.ROOT);
                body = line.substring(0, sm.start()).trim();
            }

            // 取节点列最后一段，如 127.0.0.1:8080->10.0.0.5:54321 或 *:8080
            String[] cols = body.split("\\s+");
            String endpointCol = cols[cols.length - 1];
            String localIp = "*";
            int localPort = -1;
            String remoteIp = "";
            int remotePort = -1;

            int arrow = endpointCol.indexOf("->");
            if (arrow > 0) {
                String[] local = splitHostPort(endpointCol.substring(0, arrow));
                String[] remote = splitHostPort(endpointCol.substring(arrow + 2));
                localIp = local[0];
                localPort = parsePort(local[1]);
                remoteIp = remote[0];
                remotePort = parsePort(remote[1]);
            } else {
                String[] local = splitHostPort(endpointCol);
                localIp = local[0];
                localPort = parsePort(local[1]);
            }
            items.add(new NetworkConnectionItem(proto, localIp, localPort, remoteIp, remotePort, state, line));
        }
        return items;
    }

    /**
     * 解析 Linux ss -tanp / -uanp（当 targetPid > 0 且存在 pid= 时按 PID 过滤；无 pid= 时为 view 只读全量解析）。
     */
    public static List<NetworkConnectionItem> parseSs(String output, String protocol, int filterPid) {
        List<NetworkConnectionItem> items = new ArrayList<NetworkConnectionItem>();
        if (output == null || output.trim().isEmpty()) {
            return items;
        }
        String[] lines = output.replace("\r\n", "\n").split("\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty() || line.startsWith("State ") || line.startsWith("Netid ")) {
                continue;
            }
            if (filterPid > 0) {
                Matcher pm = SS_PID_PATTERN.matcher(line);
                boolean matchedPid = false;
                while (pm.find()) {
                    if (String.valueOf(filterPid).equals(pm.group(1))) {
                        matchedPid = true;
                        break;
                    }
                }
                if (!matchedPid) {
                    continue;
                }
            }
            String[] cols = line.split("\\s+");
            if (cols.length < 5) {
                continue;
            }
            String state = normalizeState(cols[0]);
            String[] local = splitHostPort(cols[3]);
            String[] remote = splitHostPort(cols[4]);
            items.add(new NetworkConnectionItem(
                    protocol,
                    local[0], parsePort(local[1]),
                    remote[0], parsePort(remote[1]),
                    state, line));
        }
        return items;
    }

    /**
     * 按端口过滤连接集合（专供 view 只读降级模式使用）。
     */
    public static List<NetworkConnectionItem> filterByPort(List<NetworkConnectionItem> all, Set<Integer> ports) {
        if (all == null || all.isEmpty() || ports == null || ports.isEmpty()) {
            return all == null ? Collections.<NetworkConnectionItem>emptyList() : all;
        }
        List<NetworkConnectionItem> filtered = new ArrayList<NetworkConnectionItem>();
        for (int i = 0; i < all.size(); i++) {
            NetworkConnectionItem item = all.get(i);
            if (ports.contains(item.getLocalPort()) || ports.contains(item.getRemotePort())) {
                filtered.add(item);
            }
        }
        return filtered;
    }

    /**
     * 对连接列表执行四维聚合统计（状态分布、远端 IP:端口、远端 IP 汇总、本地监听端口）与异常告警。
     */
    public static NetworkAnalysisResult aggregate(
            long sampleTimeMs,
            String sourceDescription,
            boolean degradedMode,
            List<NetworkConnectionItem> allItems) {
        List<NetworkConnectionItem> items = allItems == null
                ? Collections.<NetworkConnectionItem>emptyList()
                : allItems;
        int total = items.size();

        Map<String, Integer> stateMap = new LinkedHashMap<String, Integer>();
        Map<String, EndpointAccumulator> endpointMap = new LinkedHashMap<String, EndpointAccumulator>();
        Map<String, HostAccumulator> hostMap = new LinkedHashMap<String, HostAccumulator>();
        Map<Integer, ListenAccumulator> listenMap = new LinkedHashMap<Integer, ListenAccumulator>();

        for (int i = 0; i < items.size(); i++) {
            NetworkConnectionItem item = items.get(i);
            String st = normalizeState(item.getState());
            stateMap.put(st, (stateMap.containsKey(st) ? stateMap.get(st) : 0) + 1);

            if ("LISTEN".equals(st)) {
                if (item.getLocalPort() > 0) {
                    ListenAccumulator la = listenMap.get(item.getLocalPort());
                    if (la == null) {
                        la = new ListenAccumulator(item.getProtocol(), item.getLocalAddressText(), item.getLocalPort());
                        listenMap.put(item.getLocalPort(), la);
                    }
                }
                continue;
            }

            if (!item.getRemoteIp().isEmpty() && !"*".equals(item.getRemoteIp()) && item.getRemotePort() > 0) {
                String epKey = item.getProtocol() + "|" + item.getRemoteAddressText();
                EndpointAccumulator ea = endpointMap.get(epKey);
                if (ea == null) {
                    ea = new EndpointAccumulator(item.getRemoteAddressText(), item.getProtocol());
                    endpointMap.put(epKey, ea);
                }
                ea.add(st);

                HostAccumulator ha = hostMap.get(item.getRemoteIp());
                if (ha == null) {
                    ha = new HostAccumulator(item.getRemoteIp());
                    hostMap.put(item.getRemoteIp(), ha);
                }
                ha.add(st, item.getRemotePort());
            }
        }

        // 把连向本地监听端口的入向连接统计叠加到 ListenAccumulator 上
        for (int i = 0; i < items.size(); i++) {
            NetworkConnectionItem item = items.get(i);
            String st = normalizeState(item.getState());
            if (!"LISTEN".equals(st) && listenMap.containsKey(item.getLocalPort())) {
                listenMap.get(item.getLocalPort()).addInbound(st);
            }
        }

        List<NetworkStateAggregate> stateAggs = new ArrayList<NetworkStateAggregate>(stateMap.size());
        for (Map.Entry<String, Integer> e : stateMap.entrySet()) {
            double pct = total == 0 ? 0.0 : (e.getValue() * 100.0) / total;
            stateAggs.add(new NetworkStateAggregate(e.getKey(), e.getValue(), pct));
        }
        Collections.sort(stateAggs, new Comparator<NetworkStateAggregate>() {
            @Override
            public int compare(NetworkStateAggregate a, NetworkStateAggregate b) {
                return Integer.compare(b.getCount(), a.getCount());
            }
        });

        List<NetworkEndpointAggregate> endpointAggs = new ArrayList<NetworkEndpointAggregate>(endpointMap.size());
        for (EndpointAccumulator ea : endpointMap.values()) {
            endpointAggs.add(ea.toModel());
        }
        Collections.sort(endpointAggs, new Comparator<NetworkEndpointAggregate>() {
            @Override
            public int compare(NetworkEndpointAggregate a, NetworkEndpointAggregate b) {
                return Integer.compare(b.getTotalCount(), a.getTotalCount());
            }
        });

        List<NetworkHostAggregate> hostAggs = new ArrayList<NetworkHostAggregate>(hostMap.size());
        for (HostAccumulator ha : hostMap.values()) {
            hostAggs.add(ha.toModel());
        }
        Collections.sort(hostAggs, new Comparator<NetworkHostAggregate>() {
            @Override
            public int compare(NetworkHostAggregate a, NetworkHostAggregate b) {
                return Integer.compare(b.getTotalCount(), a.getTotalCount());
            }
        });

        List<NetworkListenAggregate> listenAggs = new ArrayList<NetworkListenAggregate>(listenMap.size());
        for (ListenAccumulator la : listenMap.values()) {
            listenAggs.add(la.toModel());
        }
        Collections.sort(listenAggs, new Comparator<NetworkListenAggregate>() {
            @Override
            public int compare(NetworkListenAggregate a, NetworkListenAggregate b) {
                return Integer.compare(a.getLocalPort(), b.getLocalPort());
            }
        });

        List<String> alerts = new ArrayList<String>();
        int closeWait = stateMap.containsKey("CLOSE_WAIT") ? stateMap.get("CLOSE_WAIT") : 0;
        int timeWait = stateMap.containsKey("TIME_WAIT") ? stateMap.get("TIME_WAIT") : 0;
        if (closeWait >= 50) {
            alerts.add("发现大量 CLOSE_WAIT 连接 (" + closeWait + " 条)，存在严重连接/句柄未关闭泄漏风险！");
        } else if (closeWait >= 10) {
            alerts.add("发现较多 CLOSE_WAIT 连接 (" + closeWait + " 条)，建议排查未正确关闭的 HTTP/DB/RPC 连接");
        }
        if (timeWait >= 500) {
            alerts.add("TIME_WAIT 连接数偏高 (" + timeWait + " 条)，短连接创建频繁，建议开启连接池复用");
        }
        if (!hostAggs.isEmpty() && hostAggs.get(0).getTotalCount() >= 200) {
            NetworkHostAggregate topHost = hostAggs.get(0);
            alerts.add("单个远端 IP " + topHost.getRemoteIp() + " 连接数高达 " + topHost.getTotalCount()
                    + "（涉及 " + topHost.getDistinctPortCount() + " 个端口）");
        }

        boolean truncated = total > MAX_RAW_DISPLAY_ITEMS;
        List<NetworkConnectionItem> displayedRaw = truncated
                ? new ArrayList<NetworkConnectionItem>(items.subList(0, MAX_RAW_DISPLAY_ITEMS))
                : items;

        return new NetworkAnalysisResult(
                sampleTimeMs,
                sourceDescription,
                degradedMode,
                total,
                truncated,
                listenAggs.size(),
                displayedRaw,
                stateAggs,
                endpointAggs,
                hostAggs,
                listenAggs,
                alerts);
    }

    /**
     * 将 /proc/net/tcp 或 tcp6 的十六进制 IP:Port 转为标准文本。
     */
    public static String decodeProcHexAddress(String hexAddrPort, boolean ipv6) {
        if (hexAddrPort == null) {
            return "*:*";
        }
        int colon = hexAddrPort.indexOf(':');
        if (colon <= 0) {
            return hexAddrPort;
        }
        String ipHex = hexAddrPort.substring(0, colon);
        String portHex = hexAddrPort.substring(colon + 1);
        int port = -1;
        try {
            port = Integer.parseInt(portHex, 16);
        } catch (NumberFormatException ignored) {
        }
        String ip = "*";
        if (!ipv6 && ipHex.length() == 8) {
            try {
                long raw = Long.parseLong(ipHex, 16);
                int b1 = (int) (raw & 0xFF);
                int b2 = (int) ((raw >> 8) & 0xFF);
                int b3 = (int) ((raw >> 16) & 0xFF);
                int b4 = (int) ((raw >> 24) & 0xFF);
                ip = b1 + "." + b2 + "." + b3 + "." + b4;
            } catch (NumberFormatException ignored) {
            }
        } else if (ipv6 && ipHex.length() == 32) {
            if (ipHex.equals("00000000000000000000000000000000")) {
                ip = "::";
            } else if (ipHex.equals("00000000000000000000000001000000")) {
                ip = "::1";
            } else if (ipHex.startsWith("0000000000000000FFFF0000")
                    || ipHex.startsWith("0000000000000000ffff0000")) {
                return decodeProcHexAddress(ipHex.substring(24) + ":" + portHex, false);
            } else {
                ip = ipHex;
            }
        }
        return ip + ":" + (port >= 0 ? port : "*");
    }

    public static String decodeProcTcpState(String hexState) {
        if (hexState == null) {
            return "UNKNOWN";
        }
        String s = hexState.trim().toUpperCase(Locale.ROOT);
        if ("01".equals(s)) {
            return "ESTABLISHED";
        } else if ("02".equals(s)) {
            return "SYN_SENT";
        } else if ("03".equals(s)) {
            return "SYN_RECV";
        } else if ("04".equals(s)) {
            return "FIN_WAIT1";
        } else if ("05".equals(s)) {
            return "FIN_WAIT2";
        } else if ("06".equals(s)) {
            return "TIME_WAIT";
        } else if ("07".equals(s)) {
            return "CLOSE";
        } else if ("08".equals(s)) {
            return "CLOSE_WAIT";
        } else if ("09".equals(s)) {
            return "LAST_ACK";
        } else if ("0A".equals(s)) {
            return "LISTEN";
        } else if ("0B".equals(s)) {
            return "CLOSING";
        }
        return "UNKNOWN";
    }

    public static String[] splitHostPort(String addr) {
        if (addr == null || addr.trim().isEmpty()) {
            return new String[]{"*", "*"};
        }
        String s = addr.trim();
        if (s.startsWith("[")) {
            int close = s.indexOf(']');
            if (close > 0 && close + 1 < s.length() && s.charAt(close + 1) == ':') {
                return new String[]{s.substring(1, close), s.substring(close + 2)};
            }
        }
        int lastColon = s.lastIndexOf(':');
        if (lastColon <= 0) {
            return new String[]{s, "*"};
        }
        String ip = s.substring(0, lastColon);
        if (ip.startsWith("::ffff:")) {
            ip = ip.substring("::ffff:".length());
        }
        return new String[]{ip, s.substring(lastColon + 1)};
    }

    private static int parsePort(String p) {
        if (p == null || p.isEmpty() || "*".equals(p)) {
            return -1;
        }
        try {
            return Integer.parseInt(p);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static String normalizeState(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return "UNKNOWN";
        }
        String s = raw.trim().toUpperCase(Locale.ROOT);
        if ("ESTAB".equals(s)) {
            return "ESTABLISHED";
        }
        if ("TIME-WAIT".equals(s)) {
            return "TIME_WAIT";
        }
        if ("CLOSE-WAIT".equals(s)) {
            return "CLOSE_WAIT";
        }
        if ("UNCONN".equals(s)) {
            return "UDP";
        }
        return s;
    }

    private static final class EndpointAccumulator {
        private final String endpoint;
        private final String protocol;
        private int total;
        private int established;
        private int closeWait;
        private int timeWait;
        private int other;

        private EndpointAccumulator(String endpoint, String protocol) {
            this.endpoint = endpoint;
            this.protocol = protocol;
        }

        private void add(String state) {
            total++;
            if ("ESTABLISHED".equals(state)) {
                established++;
            } else if ("CLOSE_WAIT".equals(state)) {
                closeWait++;
            } else if ("TIME_WAIT".equals(state)) {
                timeWait++;
            } else {
                other++;
            }
        }

        private NetworkEndpointAggregate toModel() {
            return new NetworkEndpointAggregate(
                    endpoint, protocol, total, established, closeWait, timeWait, other);
        }
    }

    private static final class HostAccumulator {
        private final String ip;
        private int total;
        private int established;
        private int closeWait;
        private int timeWait;
        private final Set<Integer> ports = new HashSet<Integer>();

        private HostAccumulator(String ip) {
            this.ip = ip;
        }

        private void add(String state, int port) {
            total++;
            if ("ESTABLISHED".equals(state)) {
                established++;
            } else if ("CLOSE_WAIT".equals(state)) {
                closeWait++;
            } else if ("TIME_WAIT".equals(state)) {
                timeWait++;
            }
            if (port > 0) {
                ports.add(port);
            }
        }

        private NetworkHostAggregate toModel() {
            return new NetworkHostAggregate(ip, total, established, closeWait, timeWait, ports.size());
        }
    }

    private static final class ListenAccumulator {
        private final String protocol;
        private final String localAddress;
        private final int localPort;
        private int inboundTotal;
        private int inboundEst;
        private int inboundCw;

        private ListenAccumulator(String protocol, String localAddress, int localPort) {
            this.protocol = protocol;
            this.localAddress = localAddress;
            this.localPort = localPort;
        }

        private void addInbound(String state) {
            inboundTotal++;
            if ("ESTABLISHED".equals(state)) {
                inboundEst++;
            } else if ("CLOSE_WAIT".equals(state)) {
                inboundCw++;
            }
        }

        private NetworkListenAggregate toModel() {
            return new NetworkListenAggregate(
                    protocol, localAddress, localPort, inboundTotal, inboundEst, inboundCw);
        }
    }
}
