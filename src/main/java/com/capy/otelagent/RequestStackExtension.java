package com.capy.otelagent;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizer;
import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizerProvider;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.ReadWriteSpan;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.internal.ExtendedSpanProcessor;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

public final class RequestStackExtension implements AutoConfigurationCustomizerProvider {

    @Override
    public void customize(AutoConfigurationCustomizer configuration) {
        configuration.addTracerProviderCustomizer((builder, properties) ->
                builder.addSpanProcessor(new RequestStackProcessor()));
    }

    static final class RequestStackProcessor implements ExtendedSpanProcessor {
        private static final int INTERVAL_MS = 15;
        private static final int MAX_INTERVAL_MS = 2000;
        private static final int MAX_DEPTH = 96;
        private static final int DEFAULT_MAX_CONCURRENT = 256;
        private static final long MAX_TRACK_NANOS = TimeUnit.MINUTES.toNanos(10);
        private static final AttributeKey<String> HTTP_METHOD = AttributeKey.stringKey("http.request.method");
        private static final AttributeKey<String> LEGACY_HTTP_METHOD = AttributeKey.stringKey("http.method");
        private static final AttributeKey<String> RPC_SYSTEM = AttributeKey.stringKey("rpc.system");
        private final ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        private final ConcurrentHashMap<String, ActiveRequest> active = new ConcurrentHashMap<String, ActiveRequest>();
        private final Semaphore slots = new Semaphore(resolveMaxConcurrent());
        private final ScheduledExecutorService sampler = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "capy-request-stack");
            thread.setDaemon(true);
            return thread;
        });

        RequestStackProcessor() {
            sampler.scheduleWithFixedDelay(this::sample, INTERVAL_MS, INTERVAL_MS, TimeUnit.MILLISECONDS);
        }

        private static int resolveMaxConcurrent() {
            String value = System.getProperty("capy.request.stack.max.concurrent");
            if (value == null || value.trim().isEmpty()) {
                return DEFAULT_MAX_CONCURRENT;
            }
            try {
                int parsed = Integer.parseInt(value.trim());
                return Math.max(1, Math.min(2048, parsed));
            } catch (NumberFormatException e) {
                return DEFAULT_MAX_CONCURRENT;
            }
        }

        private static boolean hasHttpMethod(ReadableSpan span) {
            return span.getAttribute(HTTP_METHOD) != null || span.getAttribute(LEGACY_HTTP_METHOD) != null;
        }

        @Override
        public void onStart(Context parent, ReadWriteSpan span) {
            if (span.getKind() != SpanKind.SERVER || !span.getSpanContext().isSampled()) {
                return;
            }
            // 明确属于非 HTTP RPC 调用时直接跳过，避免浪费采集槽位。
            if (span.getAttribute(RPC_SYSTEM) != null && !hasHttpMethod(span)) {
                return;
            }
            String spanId = span.getSpanContext().getSpanId();
            if (spanId.isEmpty() || !slots.tryAcquire()) {
                return;
            }
            ActiveRequest request = new ActiveRequest(span, Thread.currentThread().getId());
            if (active.putIfAbsent(spanId, request) != null) {
                slots.release();
            }
        }

        private void sample() {
            long now = System.nanoTime();
            for (Map.Entry<String, ActiveRequest> entry : active.entrySet()) {
                ActiveRequest request = entry.getValue();
                if (now - request.started > MAX_TRACK_NANOS) {
                    if (active.remove(entry.getKey(), request)) {
                        try {
                            request.cancel();
                        } finally {
                            slots.release();
                        }
                    }
                    continue;
                }
                if (!request.shouldSample(now)) {
                    continue;
                }
                try {
                    long timestamp = System.currentTimeMillis();
                    ThreadInfo info = threads.getThreadInfo(request.threadId, MAX_DEPTH);
                    if (info != null && info.getStackTrace().length > 0) {
                        request.add(new StackSample(timestamp, info), now);
                    }
                } catch (SecurityException e) {
                    sampler.shutdown();
                    return;
                }
            }
        }

        @Override
        public void onEnding(ReadWriteSpan span) {
            if (span.getKind() != SpanKind.SERVER) {
                return;
            }
            ActiveRequest request = active.remove(span.getSpanContext().getSpanId());
            if (request != null) {
                try {
                    boolean synchronousHttp = request.threadId == Thread.currentThread().getId()
                            && hasHttpMethod(span);
                    request.finish(synchronousHttp);
                } finally {
                    slots.release();
                }
            }
        }

        @Override
        public boolean isStartRequired() {
            return true;
        }

        @Override
        public boolean isOnEndingRequired() {
            return true;
        }

        @Override
        public void onEnd(ReadableSpan span) {
            if (span.getKind() != SpanKind.SERVER) {
                return;
            }
            ActiveRequest request = active.remove(span.getSpanContext().getSpanId());
            if (request != null) {
                try {
                    request.cancel();
                } finally {
                    slots.release();
                }
            }
        }

        @Override
        public boolean isEndRequired() {
            return true;
        }

        @Override
        public CompletableResultCode shutdown() {
            sampler.shutdownNow();
            for (Map.Entry<String, ActiveRequest> entry : active.entrySet()) {
                ActiveRequest request = entry.getValue();
                if (active.remove(entry.getKey(), request)) {
                    try {
                        request.cancel();
                    } finally {
                        slots.release();
                    }
                }
            }
            return CompletableResultCode.ofSuccess();
        }
    }

    static final class ActiveRequest {
        static final int MAX_SAMPLES = 32;
        private static final long MAX_INTERVAL_NANOS = TimeUnit.MILLISECONDS.toNanos(RequestStackProcessor.MAX_INTERVAL_MS);
        private final ReadWriteSpan span;
        private final long threadId;
        private final long started = System.nanoTime();
        private final List<StackSample> samples = new ArrayList<StackSample>();
        private long intervalNanos = TimeUnit.MILLISECONDS.toNanos(RequestStackProcessor.INTERVAL_MS);
        private long nextSampleNanos = started + intervalNanos;
        private boolean finished;

        ActiveRequest(ReadWriteSpan span, long threadId) {
            this.span = span;
            this.threadId = threadId;
        }

        synchronized boolean shouldSample(long now) {
            return !finished && now >= nextSampleNanos;
        }

        synchronized void add(StackSample sample, long now) {
            if (finished) {
                return;
            }
            // 长慢请求达到采样上限时，折半稀释旧样本并翻倍采样间隔，确保覆盖全生命周期。
            if (samples.size() >= MAX_SAMPLES) {
                List<StackSample> thinned = new ArrayList<StackSample>(MAX_SAMPLES / 2 + 1);
                for (int i = 0; i < samples.size(); i += 2) {
                    thinned.add(samples.get(i));
                }
                samples.clear();
                samples.addAll(thinned);
                intervalNanos = Math.min(intervalNanos * 2L, MAX_INTERVAL_NANOS);
            }
            samples.add(sample);
            nextSampleNanos = now + intervalNanos;
        }

        synchronized int sampleCount() {
            return samples.size();
        }

        synchronized long currentIntervalNanos() {
            return intervalNanos;
        }

        synchronized void cancel() {
            finished = true;
            samples.clear();
        }

        synchronized void finish(boolean synchronousHttp) {
            finished = true;
            if (synchronousHttp) {
                for (StackSample sample : samples) {
                    span.addEvent("capy.request.stack", Attributes.builder()
                            .put("capy.stack.thread.id", threadId)
                            .put("capy.stack.thread.state", sample.state)
                            .put("capy.stack.frames", sample.frames)
                            .build(), sample.timestamp, TimeUnit.MILLISECONDS);
                }
            }
            samples.clear();
        }
    }

    static final class StackSample {
        private final long timestamp;
        private final String state;
        private final String frames;

        StackSample(long timestamp, ThreadInfo info) {
            this(timestamp, info.getThreadState().name(), formatFrames(info.getStackTrace()));
        }

        StackSample(long timestamp, String state, String frames) {
            this.timestamp = timestamp;
            this.state = state;
            this.frames = frames;
        }

        private static String formatFrames(StackTraceElement[] trace) {
            StringBuilder stack = new StringBuilder();
            for (StackTraceElement frame : trace) {
                stack.append(frame).append('\n');
            }
            return stack.toString();
        }
    }
}
