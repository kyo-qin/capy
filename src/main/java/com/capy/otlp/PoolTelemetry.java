package com.capy.otlp;

public final class PoolTelemetry {

    public static final String SCOPE = "com.capy.pool-monitor";
    public static final String POOL_ID = "capy.pool.id";
    public static final String POOL_NAME = "capy.pool.name";
    public static final String POOL_TYPE = "capy.pool.type";
    public static final String THREAD_STATE = "capy.pool.thread.state";
    public static final String EXECUTOR = "executor";
    public static final String DATABASE = "database";
    public static final String REDIS = "redis";

    public enum Measure {
        CORE("core"), SIZE("size"), MAX("max"), ACTIVE("active"), IDLE("idle"),
        QUEUE("queue"), CAPACITY("queue.capacity"), WAITERS("waiters"), STATES("threads");

        public final String metric;

        Measure(String suffix) {
            metric = "capy.pool." + suffix;
        }
    }

    private PoolTelemetry() {
    }
}
