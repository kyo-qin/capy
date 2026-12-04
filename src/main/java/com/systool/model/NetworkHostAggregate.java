package com.systool.model;

/**
 * 网络连接按远端 IP 主机汇总统计模型（排查单台客户端打满大量随机源端口连入）。
 */
public class NetworkHostAggregate {

    private final String remoteIp;
    private final int totalCount;
    private final int establishedCount;
    private final int closeWaitCount;
    private final int timeWaitCount;
    private final int distinctPortCount;

    public NetworkHostAggregate(
            String remoteIp,
            int totalCount,
            int establishedCount,
            int closeWaitCount,
            int timeWaitCount,
            int distinctPortCount) {
        this.remoteIp = remoteIp == null ? "" : remoteIp;
        this.totalCount = totalCount;
        this.establishedCount = establishedCount;
        this.closeWaitCount = closeWaitCount;
        this.timeWaitCount = timeWaitCount;
        this.distinctPortCount = distinctPortCount;
    }

    public String getRemoteIp() {
        return remoteIp;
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

    public int getDistinctPortCount() {
        return distinctPortCount;
    }
}
