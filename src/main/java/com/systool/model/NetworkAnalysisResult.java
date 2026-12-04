package com.systool.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 网络连接四维聚合分析结果模型（含大连接数明细保护与 view 只读降级信息）。
 */
public class NetworkAnalysisResult {

    private final long sampleTimeMs;
    private final String sourceDescription;
    private final boolean degradedMode;
    private final int totalRawCount;
    private final boolean rawTruncated;
    private final int listenPortCount;
    private final List<NetworkConnectionItem> rawConnections;
    private final List<NetworkStateAggregate> stateAggregates;
    private final List<NetworkEndpointAggregate> endpointAggregates;
    private final List<NetworkHostAggregate> hostAggregates;
    private final List<NetworkListenAggregate> listenAggregates;
    private final List<String> alerts;

    public NetworkAnalysisResult(
            long sampleTimeMs,
            String sourceDescription,
            boolean degradedMode,
            int totalRawCount,
            boolean rawTruncated,
            int listenPortCount,
            List<NetworkConnectionItem> rawConnections,
            List<NetworkStateAggregate> stateAggregates,
            List<NetworkEndpointAggregate> endpointAggregates,
            List<NetworkHostAggregate> hostAggregates,
            List<NetworkListenAggregate> listenAggregates,
            List<String> alerts) {
        this.sampleTimeMs = sampleTimeMs;
        this.sourceDescription = sourceDescription == null ? "" : sourceDescription;
        this.degradedMode = degradedMode;
        this.totalRawCount = totalRawCount;
        this.rawTruncated = rawTruncated;
        this.listenPortCount = listenPortCount;
        this.rawConnections = rawConnections == null
                ? Collections.<NetworkConnectionItem>emptyList()
                : Collections.unmodifiableList(new ArrayList<NetworkConnectionItem>(rawConnections));
        this.stateAggregates = stateAggregates == null
                ? Collections.<NetworkStateAggregate>emptyList()
                : Collections.unmodifiableList(new ArrayList<NetworkStateAggregate>(stateAggregates));
        this.endpointAggregates = endpointAggregates == null
                ? Collections.<NetworkEndpointAggregate>emptyList()
                : Collections.unmodifiableList(new ArrayList<NetworkEndpointAggregate>(endpointAggregates));
        this.hostAggregates = hostAggregates == null
                ? Collections.<NetworkHostAggregate>emptyList()
                : Collections.unmodifiableList(new ArrayList<NetworkHostAggregate>(hostAggregates));
        this.listenAggregates = listenAggregates == null
                ? Collections.<NetworkListenAggregate>emptyList()
                : Collections.unmodifiableList(new ArrayList<NetworkListenAggregate>(listenAggregates));
        this.alerts = alerts == null
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(alerts));
    }

    public long getSampleTimeMs() {
        return sampleTimeMs;
    }

    public String getSourceDescription() {
        return sourceDescription;
    }

    public boolean isDegradedMode() {
        return degradedMode;
    }

    public int getTotalRawCount() {
        return totalRawCount;
    }

    public boolean isRawTruncated() {
        return rawTruncated;
    }

    public int getListenPortCount() {
        return listenPortCount;
    }

    public List<NetworkConnectionItem> getRawConnections() {
        return rawConnections;
    }

    public List<NetworkStateAggregate> getStateAggregates() {
        return stateAggregates;
    }

    public List<NetworkEndpointAggregate> getEndpointAggregates() {
        return endpointAggregates;
    }

    public List<NetworkHostAggregate> getHostAggregates() {
        return hostAggregates;
    }

    public List<NetworkListenAggregate> getListenAggregates() {
        return listenAggregates;
    }

    public List<String> getAlerts() {
        return alerts;
    }

    public int getCountByState(String state) {
        if (state == null) {
            return 0;
        }
        for (int i = 0; i < stateAggregates.size(); i++) {
            NetworkStateAggregate agg = stateAggregates.get(i);
            if (state.equalsIgnoreCase(agg.getState())) {
                return agg.getCount();
            }
        }
        return 0;
    }
}
