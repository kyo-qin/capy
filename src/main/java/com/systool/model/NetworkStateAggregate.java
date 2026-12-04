package com.systool.model;

/**
 * 网络连接按状态聚合统计模型。
 */
public class NetworkStateAggregate {

    private final String state;
    private final int count;
    private final double percentage;

    public NetworkStateAggregate(String state, int count, double percentage) {
        this.state = state == null ? "UNKNOWN" : state;
        this.count = count;
        this.percentage = percentage;
    }

    public String getState() {
        return state;
    }

    public int getCount() {
        return count;
    }

    public double getPercentage() {
        return percentage;
    }
}
