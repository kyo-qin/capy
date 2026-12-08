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
import java.util.concurrent.ConcurrentLinkedQueue;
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

    private static final class RequestStackProcessor implements ExtendedSpanProcessor {
        private static final int INTERVAL_MS = 25;
        private static final int MAX_DEPTH = 24;
        private static final String HTTP_SERVER_SCOPE = "io.opentelemetry.java-http-server";
        private static final AttributeKey<String> HTTP_METHOD = AttributeKey.stringKey("http.request.method");
        private static final AttributeKey<String> LEGACY_HTTP_METHOD = AttributeKey.stringKey("http.method");
        private final ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        private final ConcurrentLinkedQueue<ActiveRequest> active = new ConcurrentLinkedQueue<ActiveRequest>();
        private final Semaphore slots = new Semaphore(64);
        private final ScheduledExecutorService sampler = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "capy-request-stack");
            thread.setDaemon(true);
            return thread;
        });

        private RequestStackProcessor() {
            sampler.scheduleWithFixedDelay(this::sample, INTERVAL_MS, INTERVAL_MS, TimeUnit.MILLISECONDS);
        }

        @Override
        public void onStart(Context parent, ReadWriteSpan span) {
            if (span.getKind() == SpanKind.SERVER && span.getSpanContext().isSampled()
                    && HTTP_SERVER_SCOPE.equals(span.getInstrumentationScopeInfo().getName()) && slots.tryAcquire()) {
                active.add(new ActiveRequest(span, Thread.currentThread().getId()));
            }
        }

        private void sample() {
            long now = System.nanoTime();
            for (ActiveRequest request : active) {
                if (now - request.started < TimeUnit.MILLISECONDS.toNanos(INTERVAL_MS) || !request.canSample()) {
                    continue;
                }
                try {
                    long timestamp = System.currentTimeMillis();
                    ThreadInfo info = threads.getThreadInfo(request.threadId, MAX_DEPTH);
                    if (info != null && info.getStackTrace().length > 0) {
                        request.add(new StackSample(timestamp, info));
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
            for (ActiveRequest request : active) {
                if (request.span == span && active.remove(request)) {
                    try {
                        boolean synchronousHttp = request.threadId == Thread.currentThread().getId()
                                && (span.getAttribute(HTTP_METHOD) != null || span.getAttribute(LEGACY_HTTP_METHOD) != null);
                        request.finish(synchronousHttp);
                    } finally {
                        slots.release();
                    }
                    return;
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
        }

        @Override
        public boolean isEndRequired() {
            return false;
        }

        @Override
        public CompletableResultCode shutdown() {
            sampler.shutdownNow();
            return CompletableResultCode.ofSuccess();
        }
    }

    private static final class ActiveRequest {
        private static final int MAX_SAMPLES = 24;
        private final ReadWriteSpan span;
        private final long threadId;
        private final long started = System.nanoTime();
        private final List<StackSample> samples = new ArrayList<StackSample>();
        private boolean finished;

        private ActiveRequest(ReadWriteSpan span, long threadId) {
            this.span = span;
            this.threadId = threadId;
        }

        private synchronized boolean canSample() {
            return !finished && samples.size() < MAX_SAMPLES;
        }

        private synchronized void add(StackSample sample) {
            if (!finished && samples.size() < MAX_SAMPLES) {
                samples.add(sample);
            }
        }

        private synchronized void finish(boolean synchronousHttp) {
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
        }
    }

    private static final class StackSample {
        private final long timestamp;
        private final String state;
        private final String frames;

        private StackSample(long timestamp, ThreadInfo info) {
            this.timestamp = timestamp;
            state = info.getThreadState().name();
            StringBuilder stack = new StringBuilder();
            for (StackTraceElement frame : info.getStackTrace()) {
                stack.append(frame).append('\n');
            }
            frames = stack.toString();
        }
    }
}
