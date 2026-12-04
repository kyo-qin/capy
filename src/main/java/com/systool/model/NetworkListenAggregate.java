package com.systool.model;

/**
 * 本地监听端口及连入统计模型。
 */
public class NetworkListenAggregate {

    private final String protocol;
    private final String localAddress;
    private final int localPort;
    private final int inboundTotalCount;
    private final int inboundEstablishedCount;
    private final int inboundCloseWaitCount;

    public NetworkListenAggregate(
            String protocol,
            String localAddress,
            int localPort,
            int inboundTotalCount,
            int inboundEstablishedCount,
            int inboundCloseWaitCount) {
        this.protocol = protocol == null ? "" : protocol;
        this.localAddress = localAddress == null ? "" : localAddress;
        this.localPort = localPort;
        this.inboundTotalCount = inboundTotalCount;
        this.inboundEstablishedCount = inboundEstablishedCount;
        this.inboundCloseWaitCount = inboundCloseWaitCount;
    }

    public String getProtocol() {
        return protocol;
    }

    public String getLocalAddress() {
        return localAddress;
    }

    public int getLocalPort() {
        return localPort;
    }

    public int getInboundTotalCount() {
        return inboundTotalCount;
    }

    public int getInboundEstablishedCount() {
        return inboundEstablishedCount;
    }

    public int getInboundCloseWaitCount() {
        return inboundCloseWaitCount;
    }
}
