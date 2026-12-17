package com.capy.otelagent;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.ReadWriteSpan;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class RequestStackExtensionTest {

    @Test
    public void capturesStacksForTomcatServletAndJettyServerSpans() throws Exception {
        RecordingExporter exporter = new RecordingExporter();
        RequestStackExtension.RequestStackProcessor stackProcessor = new RequestStackExtension.RequestStackProcessor();
        SdkTracerProvider provider = SdkTracerProvider.builder()
                .addSpanProcessor(stackProcessor)
                .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                .build();
        try {
            String[] scopes = {
                    "io.opentelemetry.tomcat-10.0",
                    "io.opentelemetry.servlet-3.0",
                    "io.opentelemetry.jetty-11.0"
            };
            for (String scopeName : scopes) {
                Tracer tracer = provider.get(scopeName);
                Span span = tracer.spanBuilder("GET /orders")
                        .setSpanKind(SpanKind.SERVER)
                        .setAttribute("http.request.method", "GET")
                        .startSpan();
                try (Scope ignored = span.makeCurrent()) {
                    Thread.sleep(90L);
                } finally {
                    span.end();
                }
            }
            List<SpanData> exported = exporter.snapshot();
            assertEquals(3, exported.size());
            for (SpanData data : exported) {
                List<EventData> stackEvents = findStackEvents(data);
                assertFalse("应采集到请求线程栈：" + data.getInstrumentationScopeInfo().getName(),
                        stackEvents.isEmpty());
                EventData first = stackEvents.get(0);
                String frames = first.getAttributes().get(AttributeKey.stringKey("capy.stack.frames"));
                String state = first.getAttributes().get(AttributeKey.stringKey("capy.stack.thread.state"));
                assertTrue(frames != null && !frames.isEmpty());
                assertTrue(state != null && !state.isEmpty());
            }
        } finally {
            provider.close();
        }
    }

    @Test
    public void skipsNonHttpRpcServerSpans() throws Exception {
        RecordingExporter exporter = new RecordingExporter();
        RequestStackExtension.RequestStackProcessor stackProcessor = new RequestStackExtension.RequestStackProcessor();
        SdkTracerProvider provider = SdkTracerProvider.builder()
                .addSpanProcessor(stackProcessor)
                .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                .build();
        try {
            Tracer tracer = provider.get("io.opentelemetry.grpc-1.6");
            Span span = tracer.spanBuilder("orders.OrderService/Get")
                    .setSpanKind(SpanKind.SERVER)
                    .setAttribute("rpc.system", "grpc")
                    .startSpan();
            try (Scope ignored = span.makeCurrent()) {
                Thread.sleep(70L);
            } finally {
                span.end();
            }
            List<SpanData> exported = exporter.snapshot();
            assertEquals(1, exported.size());
            assertTrue(findStackEvents(exported.get(0)).isEmpty());
        } finally {
            provider.close();
        }
    }

    @Test
    public void thinsLongRunningRequestSamplesAndDoublesInterval() {
        RecordingExporter exporter = new RecordingExporter();
        SdkTracerProvider provider = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                .build();
        try {
            ReadWriteSpan rwSpan = (ReadWriteSpan) provider.get("io.opentelemetry.tomcat-10.0")
                    .spanBuilder("GET /slow")
                    .setSpanKind(SpanKind.SERVER)
                    .setAttribute("http.request.method", "GET")
                    .startSpan();
            RequestStackExtension.ActiveRequest req =
                    new RequestStackExtension.ActiveRequest(rwSpan, Thread.currentThread().getId());
            long baseNanos = System.nanoTime();
            long initialInterval = req.currentIntervalNanos();
            for (int i = 0; i < 100; i++) {
                req.add(new RequestStackExtension.StackSample(1000L + i * 25L, "RUNNABLE", "App.run(App.java:1)\n"),
                        baseNanos + TimeUnit.MILLISECONDS.toNanos(i * 25L));
            }
            assertTrue(req.sampleCount() <= RequestStackExtension.ActiveRequest.MAX_SAMPLES);
            assertTrue(req.sampleCount() > RequestStackExtension.ActiveRequest.MAX_SAMPLES / 2);
            assertTrue(req.currentIntervalNanos() > initialInterval);
            req.finish(true);
            rwSpan.end();

            List<SpanData> exported = exporter.snapshot();
            assertEquals(1, exported.size());
            assertTrue(findStackEvents(exported.get(0)).size() <= RequestStackExtension.ActiveRequest.MAX_SAMPLES);
        } finally {
            provider.close();
        }
    }

    private static List<EventData> findStackEvents(SpanData data) {
        List<EventData> matched = new ArrayList<EventData>();
        for (EventData event : data.getEvents()) {
            if ("capy.request.stack".equals(event.getName())) {
                matched.add(event);
            }
        }
        return matched;
    }

    private static final class RecordingExporter implements SpanExporter {
        private final List<SpanData> items = Collections.synchronizedList(new ArrayList<SpanData>());

        @Override
        public CompletableResultCode export(Collection<SpanData> spans) {
            items.addAll(spans);
            return CompletableResultCode.ofSuccess();
        }

        @Override
        public CompletableResultCode flush() {
            return CompletableResultCode.ofSuccess();
        }

        @Override
        public CompletableResultCode shutdown() {
            return CompletableResultCode.ofSuccess();
        }

        private List<SpanData> snapshot() {
            synchronized (items) {
                return new ArrayList<SpanData>(items);
            }
        }
    }
}
