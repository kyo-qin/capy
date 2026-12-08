package com.capy.otelagent;

import com.capy.otlp.PoolTelemetry;
import com.capy.otlp.PoolTelemetry.Measure;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.Meter;
import io.opentelemetry.api.metrics.ObservableLongMeasurement;
import io.opentelemetry.javaagent.extension.AgentListener;
import io.opentelemetry.sdk.autoconfigure.AutoConfiguredOpenTelemetrySdk;

import javax.management.Attribute;
import javax.management.AttributeList;
import javax.management.JMException;
import javax.management.MBeanServer;
import javax.management.MalformedObjectNameException;
import javax.management.ObjectName;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.WeakHashMap;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;

public final class PoolMetricsListener implements AgentListener {

    @Override
    public void afterAgent(AutoConfiguredOpenTelemetrySdk sdk) {
        Meter meter = sdk.getOpenTelemetrySdk().getMeter(PoolTelemetry.SCOPE);
        Source source = new Source(meter);
        meter.batchCallback(source::collect, source.observers[0],
                Arrays.copyOfRange(source.observers, 1, source.observers.length));
    }

    private static final class Source {
        private static final long MISSING = Long.MIN_VALUE;
        private static final AttributeKey<String> ID = AttributeKey.stringKey(PoolTelemetry.POOL_ID);
        private static final AttributeKey<String> NAME = AttributeKey.stringKey(PoolTelemetry.POOL_NAME);
        private static final AttributeKey<String> TYPE = AttributeKey.stringKey(PoolTelemetry.POOL_TYPE);
        private static final AttributeKey<String> STATE = AttributeKey.stringKey(PoolTelemetry.THREAD_STATE);
        private static final Thread.State[] STATES = Thread.State.values();
        private final ObservableLongMeasurement[] observers = new ObservableLongMeasurement[Measure.values().length];
        private final WeakHashMap<ThreadPoolExecutor, PoolIdentity> executorIds = new WeakHashMap<ThreadPoolExecutor, PoolIdentity>();
        private final ObjectName hikari = pattern("com.zaxxer.hikari:*");
        private final ObjectName commonsPool = pattern("org.apache.commons.pool2:type=GenericObjectPool,*");
        private Method listPools;
        private Method listWorkers;
        private long nextId;

        private Source(Meter meter) {
            for (Measure measure : Measure.values()) {
                observers[measure.ordinal()] = meter.gaugeBuilder(measure.metric).ofLongs().buildObserver();
            }
        }

        private void collect() {
            collectExecutors();
            try {
                MBeanServer mbeans = ManagementFactory.getPlatformMBeanServer();
                collectHikari(mbeans);
                collectRedis(mbeans);
            } catch (SecurityException ignored) {
                // 线程池指标仍可在 JMX 访问受限时上报。
            }
        }

        @SuppressWarnings("unchecked")
        private synchronized void collectExecutors() {
            try {
                if (listPools == null) {
                    Class<?> registry = Class.forName("com.capy.otelagent.PoolRegistry", false, null);
                    listWorkers = registry.getMethod("workers", ThreadPoolExecutor.class);
                    listPools = registry.getMethod("pools");
                }
                List<ThreadPoolExecutor> executors = (List<ThreadPoolExecutor>) listPools.invoke(null);
                for (ThreadPoolExecutor executor : executors) {
                    List<Thread> workers = (List<Thread>) listWorkers.invoke(null, executor);
                    PoolIdentity identity = executorIds.computeIfAbsent(executor,
                            pool -> new PoolIdentity(Long.toString(++nextId), pool.getClass().getSimpleName()));
                    if (!workers.isEmpty() && !identity.named) {
                        identity.label = workers.get(0).getName().replaceFirst("[-_]\\d+$", "");
                        identity.named = true;
                    }
                    Attributes attributes = attrs(PoolTelemetry.EXECUTOR, identity.id, identity.label);
                    int size = executor.getPoolSize();
                    int active = executor.getActiveCount();
                    BlockingQueue<Runnable> queue = executor.getQueue();
                    int queued = queue.size();
                    int remaining = queue.remainingCapacity();
                    record(Measure.CORE, executor.getCorePoolSize(), attributes);
                    record(Measure.SIZE, size, attributes);
                    record(Measure.MAX, executor.getMaximumPoolSize(), attributes);
                    record(Measure.ACTIVE, active, attributes);
                    record(Measure.IDLE, Math.max(0, size - active), attributes);
                    record(Measure.QUEUE, queued, attributes);
                    long capacity = (long) queued + remaining;
                    record(Measure.CAPACITY, capacity >= Integer.MAX_VALUE ? -1 : capacity, attributes);
                    int[] counts = new int[STATES.length];
                    for (Thread worker : workers) {
                        counts[worker.getState().ordinal()]++;
                    }
                    for (Thread.State state : STATES) {
                        if ((size == 0 || !workers.isEmpty())
                                && state != Thread.State.NEW && state != Thread.State.TERMINATED) {
                            record(Measure.STATES, counts[state.ordinal()],
                                    attributes.toBuilder().put(STATE, state.name()).build());
                        }
                    }
                }
            } catch (ReflectiveOperationException | SecurityException ignored) {
                // 在线程池引导类还未完成注入时，下一个采样窗口会再次尝试。
            }
        }

        private void collectHikari(MBeanServer mbeans) {
            for (ObjectName object : mbeans.queryNames(hikari, null)) {
                String type = object.getKeyProperty("type");
                if (type == null || !(type.equals("Pool") || type.startsWith("Pool (") && type.endsWith(")"))) {
                    continue;
                }
                try {
                    boolean named = type.equals("Pool");
                    String name = named ? object.getKeyProperty("name") : type.substring(6, type.length() - 1);
                    ObjectName config = new ObjectName(object.getDomain() + ":type=PoolConfig"
                            + (named ? ",name=" + name : " (" + name + ")"));
                    Attributes attributes = attrs(PoolTelemetry.DATABASE, object.getCanonicalName(), name);
                    AttributeList values = mbeans.getAttributes(object, new String[]{
                            "ActiveConnections", "IdleConnections", "TotalConnections", "ThreadsAwaitingConnection"});
                    record(Measure.ACTIVE, number(values, "ActiveConnections"), attributes);
                    record(Measure.IDLE, number(values, "IdleConnections"), attributes);
                    record(Measure.SIZE, number(values, "TotalConnections"), attributes);
                    record(Measure.WAITERS, number(values, "ThreadsAwaitingConnection"), attributes);
                    if (mbeans.isRegistered(config)) {
                        AttributeList capacity = mbeans.getAttributes(config, new String[]{"MaximumPoolSize"});
                        record(Measure.MAX, number(capacity, "MaximumPoolSize"), attributes);
                    }
                } catch (JMException ignored) {
                    // 连接池可能在查询过程中关闭。
                }
            }
        }

        private void collectRedis(MBeanServer mbeans) {
            for (ObjectName object : mbeans.queryNames(commonsPool, null)) {
                try {
                    AttributeList values = mbeans.getAttributes(object,
                            new String[]{"FactoryType", "NumActive", "NumIdle", "NumWaiters", "MaxTotal"});
                    Object factory = attribute(values, "FactoryType");
                    String name = object.getKeyProperty("name");
                    if ((factory == null || !factory.toString().contains("redis.clients.jedis"))
                            && (name == null || !name.toLowerCase(Locale.ROOT).contains("jedis"))) {
                        continue;
                    }
                    Attributes attributes = attrs(PoolTelemetry.REDIS, object.getCanonicalName(),
                            name == null ? "Jedis" : name);
                    long active = number(values, "NumActive");
                    long idle = number(values, "NumIdle");
                    record(Measure.ACTIVE, active, attributes);
                    record(Measure.IDLE, idle, attributes);
                    if (active != MISSING && idle != MISSING) {
                        record(Measure.SIZE, active + idle, attributes);
                    }
                    record(Measure.MAX, number(values, "MaxTotal"), attributes);
                    record(Measure.WAITERS, number(values, "NumWaiters"), attributes);
                } catch (JMException ignored) {
                    // 连接池可能在查询过程中关闭。
                }
            }
        }

        private void record(Measure measure, long value, Attributes attributes) {
            if (value != MISSING) {
                observers[measure.ordinal()].record(value, attributes);
            }
        }

        private static Attributes attrs(String type, String id, String name) {
            return Attributes.of(TYPE, type, ID, id, NAME, name);
        }

        private static long number(AttributeList values, String name) {
            Object value = attribute(values, name);
            return value instanceof Number ? ((Number) value).longValue() : MISSING;
        }

        private static Object attribute(AttributeList values, String name) {
            for (Attribute value : values.asList()) {
                if (value.getName().equals(name)) {
                    return value.getValue();
                }
            }
            return null;
        }

        private static ObjectName pattern(String value) {
            try {
                return new ObjectName(value);
            } catch (MalformedObjectNameException e) {
                throw new IllegalArgumentException(value, e);
            }
        }
    }

    private static final class PoolIdentity {
        private final String id;
        private String label;
        private boolean named;

        private PoolIdentity(String id, String label) {
            this.id = id;
            this.label = label;
        }
    }
}
