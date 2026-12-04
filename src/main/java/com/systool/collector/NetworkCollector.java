package com.systool.collector;

import com.systool.model.JavaProcessInfo;
import com.systool.model.NetworkAnalysisResult;
import com.systool.model.NetworkConnectionItem;
import com.systool.parser.NetworkParser;
import com.systool.util.CommandExecutor;
import com.systool.util.CommandResult;
import com.systool.util.OsDetector;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 网络连接采集器（macOS lsof；Linux ss -tanp -> lsof -> /proc/net；view 只读降级为按端口过滤/主机参考）。
 */
public class NetworkCollector {

    public NetworkAnalysisResult collect(JavaProcessInfo proc, Integer manualPort) {
        if (proc == null) {
            return NetworkParser.aggregate(
                    System.currentTimeMillis(), "无目标进程", true, new ArrayList<NetworkConnectionItem>());
        }
        int pid = proc.getPid();
        long now = System.currentTimeMillis();

        if (OsDetector.isMacOs()) {
            CommandResult lsofRes = CommandExecutor.execute(
                    6000L, "lsof", "-nP", "-i", "-a", "-p", String.valueOf(pid));
            if (lsofRes.isSuccess() || !lsofRes.getStdout().trim().isEmpty()) {
                List<NetworkConnectionItem> items = NetworkParser.parseLsof(lsofRes.getStdout());
                return NetworkParser.aggregate(now, "macOS lsof -nP -i -a -p " + pid, false, items);
            }
            return NetworkParser.aggregate(
                    now,
                    "macOS lsof 采集受限: " + lsofRes.getFailureReason(),
                    true,
                    new ArrayList<NetworkConnectionItem>());
        }

        // Linux 精准 PID 模式
        boolean readOnly = OsDetector.isReadOnlyFor(proc.getOwnerUser());
        if (!readOnly) {
            CommandResult ssTcp = CommandExecutor.execute(5000L, "ss", "-tanp");
            CommandResult ssUdp = CommandExecutor.execute(5000L, "ss", "-uanp");
            if (ssTcp.isSuccess() || ssUdp.isSuccess()) {
                List<NetworkConnectionItem> items = new ArrayList<NetworkConnectionItem>();
                if (ssTcp.isSuccess()) {
                    items.addAll(NetworkParser.parseSs(ssTcp.getStdout(), "TCP", pid));
                }
                if (ssUdp.isSuccess()) {
                    items.addAll(NetworkParser.parseSs(ssUdp.getStdout(), "UDP", pid));
                }
                if (!items.isEmpty()) {
                    return NetworkParser.aggregate(now, "Linux ss -tanp/-uanp (精准PID)", false, items);
                }
            }

            CommandResult lsofRes = CommandExecutor.execute(
                    5000L, "lsof", "-nP", "-i", "-a", "-p", String.valueOf(pid));
            if (lsofRes.isSuccess() && !lsofRes.getStdout().trim().isEmpty()) {
                List<NetworkConnectionItem> items = NetworkParser.parseLsof(lsofRes.getStdout());
                return NetworkParser.aggregate(now, "Linux lsof -nP -i -a -p " + pid, false, items);
            }

            List<NetworkConnectionItem> procPidNet = readLinuxProcNetForPid(pid);
            if (!procPidNet.isEmpty()) {
                return NetworkParser.aggregate(now, "Linux /proc/" + pid + "/fd + /proc/net", false, procPidNet);
            }
        }

        // view 只读降级模式：ss -tan/-uan 或 /proc/net/tcp(6) + 端口过滤
        Set<Integer> targetPorts = new LinkedHashSet<Integer>();
        if (manualPort != null && manualPort.intValue() > 0) {
            targetPorts.add(manualPort);
        } else if (proc.getHintedPort() != null && proc.getHintedPort().intValue() > 0) {
            targetPorts.add(proc.getHintedPort());
        }

        List<NetworkConnectionItem> hostAll = new ArrayList<NetworkConnectionItem>();
        CommandResult ssRoTcp = CommandExecutor.execute(5000L, "ss", "-tan");
        CommandResult ssRoUdp = CommandExecutor.execute(5000L, "ss", "-uan");
        String srcMethod = "";
        if (ssRoTcp.isSuccess() || ssRoUdp.isSuccess()) {
            if (ssRoTcp.isSuccess()) {
                hostAll.addAll(NetworkParser.parseSs(ssRoTcp.getStdout(), "TCP", -1));
            }
            if (ssRoUdp.isSuccess()) {
                hostAll.addAll(NetworkParser.parseSs(ssRoUdp.getStdout(), "UDP", -1));
            }
            srcMethod = "ss -tan/-uan";
        } else {
            hostAll.addAll(readProcNetAll());
            srcMethod = "/proc/net/tcp(6)";
        }

        if (!targetPorts.isEmpty()) {
            List<NetworkConnectionItem> portFiltered = NetworkParser.filterByPort(hostAll, targetPorts);
            return NetworkParser.aggregate(
                    now,
                    "只读降级(" + srcMethod + " 按端口 " + targetPorts + " 过滤)",
                    true,
                    portFiltered);
        }

        return NetworkParser.aggregate(
                now,
                "只读降级(" + srcMethod + " 主机级连接参考，按 p 可指定端口过滤)",
                true,
                hostAll);
    }

    private List<NetworkConnectionItem> readLinuxProcNetForPid(int pid) {
        Set<String> socketInodes = new HashSet<String>();
        File fdDir = new File("/proc/" + pid + "/fd");
        if (!fdDir.isDirectory() || !fdDir.canRead()) {
            return new ArrayList<NetworkConnectionItem>();
        }
        File[] fds = fdDir.listFiles();
        if (fds == null) {
            return new ArrayList<NetworkConnectionItem>();
        }
        for (int i = 0; i < fds.length; i++) {
            try {
                String target = Files.readSymbolicLink(fds[i].toPath()).toString();
                if (target.startsWith("socket:[") && target.endsWith("]")) {
                    socketInodes.add(target.substring("socket:[".length(), target.length() - 1));
                }
            } catch (Exception ignored) {
            }
        }
        if (socketInodes.isEmpty()) {
            return new ArrayList<NetworkConnectionItem>();
        }
        List<NetworkConnectionItem> result = new ArrayList<NetworkConnectionItem>();
        parseProcNetFile("/proc/net/tcp", "TCP", false, socketInodes, result);
        parseProcNetFile("/proc/net/tcp6", "TCP", true, socketInodes, result);
        parseProcNetFile("/proc/net/udp", "UDP", false, socketInodes, result);
        parseProcNetFile("/proc/net/udp6", "UDP", true, socketInodes, result);
        return result;
    }

    private List<NetworkConnectionItem> readProcNetAll() {
        List<NetworkConnectionItem> result = new ArrayList<NetworkConnectionItem>();
        parseProcNetFile("/proc/net/tcp", "TCP", false, null, result);
        parseProcNetFile("/proc/net/tcp6", "TCP", true, null, result);
        parseProcNetFile("/proc/net/udp", "UDP", false, null, result);
        parseProcNetFile("/proc/net/udp6", "UDP", true, null, result);
        return result;
    }

    private void parseProcNetFile(
            String path,
            String proto,
            boolean ipv6,
            Set<String> filterInodes,
            List<NetworkConnectionItem> out) {
        try {
            File f = new File(path);
            if (!f.isFile() || !f.canRead()) {
                return;
            }
            List<String> lines = Files.readAllLines(Paths.get(path), StandardCharsets.UTF_8);
            for (int i = 1; i < lines.size(); i++) {
                String line = lines.get(i).trim();
                if (line.isEmpty()) {
                    continue;
                }
                String[] cols = line.split("\\s+");
                if (cols.length < 10) {
                    continue;
                }
                String inode = cols[9];
                if (filterInodes != null && !filterInodes.contains(inode)) {
                    continue;
                }
                String local = NetworkParser.decodeProcHexAddress(cols[1], ipv6);
                String remote = NetworkParser.decodeProcHexAddress(cols[2], ipv6);
                String state = "UDP".equals(proto) ? "UDP" : NetworkParser.decodeProcTcpState(cols[3]);
                String[] lp = NetworkParser.splitHostPort(local);
                String[] rp = NetworkParser.splitHostPort(remote);
                out.add(new NetworkConnectionItem(
                        proto,
                        lp[0], parseIntSafe(lp[1]),
                        rp[0], parseIntSafe(rp[1]),
                        state, line));
            }
        } catch (IOException ignored) {
        }
    }

    private static int parseIntSafe(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
