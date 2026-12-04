package com.systool.model;

/**
 * 单条网络连接明细模型。
 */
public class NetworkConnectionItem {

    private final String protocol;
    private final String localIp;
    private final int localPort;
    private final String remoteIp;
    private final int remotePort;
    private final String state;
    private final String rawLine;

    public NetworkConnectionItem(
            String protocol,
            String localIp,
            int localPort,
            String remoteIp,
            int remotePort,
            String state,
            String rawLine) {
        this.protocol = protocol == null ? "" : protocol;
        this.localIp = localIp == null ? "" : localIp;
        this.localPort = localPort;
        this.remoteIp = remoteIp == null ? "" : remoteIp;
        this.remotePort = remotePort;
        this.state = state == null ? "UNKNOWN" : state;
        this.rawLine = rawLine == null ? "" : rawLine;
    }

    public String getProtocol() {
        return protocol;
    }

    public String getLocalIp() {
        return localIp;
    }

    public int getLocalPort() {
        return localPort;
    }

    public String getRemoteIp() {
        return remoteIp;
    }

    public int getRemotePort() {
        return remotePort;
    }

    public String getState() {
        return state;
    }

    public String getRawLine() {
        return rawLine;
    }

    public String getLocalAddressText() {
        return (localIp.isEmpty() ? "*" : localIp) + ":" + (localPort >= 0 ? localPort : "*");
    }

    public String getRemoteAddressText() {
        if (remoteIp.isEmpty() && remotePort < 0) {
            return "*:*";
        }
        return (remoteIp.isEmpty() ? "*" : remoteIp) + ":" + (remotePort >= 0 ? remotePort : "*");
    }
}
