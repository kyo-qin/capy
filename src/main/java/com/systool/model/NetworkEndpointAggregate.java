package com.systool.model;

/**
 * 网络连接按远端 IP:端口 聚合统计模型（排查下游 DB/Redis/RPC）。
 */
public class NetworkEndpointAggregate {

    private final String endpoint;
    private final String protocol;
    private final int totalCount;
    private final int establishedCount;
    private final int closeWaitCount;
    private final int timeWaitCount;
    private final int otherCount;

    public NetworkEndpointAggregate(
            String endpoint,
            String protocol,
            int totalCount,
            int establishedCount,
            int closeWaitCount,
            int timeWaitCount,
            int otherCount) {
        this.endpoint = endpoint == null ? "" : endpoint;
        this.protocol = protocol == null ? "" : protocol;
        this.totalCount = totalCount;
        this.establishedCount = establishedCount;
        this.closeWaitCount = closeWaitCount;
        this.timeWaitCount = timeWaitCount;
        this.otherCount = otherCount;
    }

    public String getEndpoint() {
        return endpoint;
    }

    public String getProtocol() {
        return protocol;
    }

    public int getTotalCount() {
        return totalCount;
    }

    public int getEstablishedCount() {
        return establishedCount;
    }

    public int getCloseWaitCount() {
        return closeWaitCount;
    }

    public int getTimeWaitCount() {
        return timeWaitCount;
    }

    public int getOtherCount() {
        return otherCount;
    }
}
