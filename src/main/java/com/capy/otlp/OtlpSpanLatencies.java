package com.capy.otlp;

import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.trace.v1.ResourceSpans;
import io.opentelemetry.proto.trace.v1.ScopeSpans;
import io.opentelemetry.proto.trace.v1.Span;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

public final class OtlpSpanLatencies {

    private OtlpSpanLatencies() {
    }

    public static final class Sample {
        public final String name;
        public final long endMillis;
        private final long nanos;

        private Sample(String name, Span span) {
            this.name = name;
            this.endMillis = span.getEndTimeUnixNano() / 1000000L;
            this.nanos = span.getEndTimeUnixNano() - span.getStartTimeUnixNano();
        }
    }

    public static final class Row {
        public final String name;
        public final int count;
        public final long p50;
        public final long p95;
        public final long p99;

        private Row(List<Sample> samples, int first, int end) {
            name = samples.get(first).name;
            count = end - first;
            p50 = percentile(samples, first, count, 0.50);
            p95 = percentile(samples, first, count, 0.95);
            p99 = percentile(samples, first, count, 0.99);
        }
    }

    public static List<Sample> collect(ExportTraceServiceRequest batch, boolean routes) {
        List<Sample> samples = new ArrayList<Sample>();
        for (ResourceSpans resource : batch.getResourceSpansList()) {
            String service = attribute(resource.getResource().getAttributesList(), "service.name");
            for (ScopeSpans scope : resource.getScopeSpansList()) {
                for (Span span : scope.getSpansList()) {
                    if (span.getStartTimeUnixNano() <= 0 || span.getEndTimeUnixNano() < span.getStartTimeUnixNano()) {
                        continue;
                    }
                    String route = routeName(span);
                    String name = routes ? route : operationName(span, route);
                    if (!name.isEmpty()) {
                        samples.add(new Sample(service.isEmpty() ? name : service + " · " + name, span));
                    }
                }
            }
        }
        return samples;
    }

    public static String routeName(Span span) {
        if (span.getKind() != Span.SpanKind.SPAN_KIND_SERVER) {
            return "";
        }
        List<KeyValue> attributes = span.getAttributesList();
        String method = attribute(attributes, "http.request.method");
        if (method.isEmpty()) {
            method = attribute(attributes, "http.method");
        }
        if (method.isEmpty()) {
            return "";
        }
        String route = attribute(attributes, "http.route");
        return method + " " + (route.isEmpty() ? "（未标记路由）" : route);
    }

    private static String operationName(Span span, String route) {
        if (!route.isEmpty()) {
            return "";
        }
        List<KeyValue> attributes = span.getAttributesList();
        String database = attribute(attributes, "db.system.name");
        if (database.isEmpty()) {
            database = attribute(attributes, "db.system");
        }
        if (!database.isEmpty()) {
            String operation = attribute(attributes, "db.operation.name");
            if (operation.isEmpty()) {
                operation = attribute(attributes, "db.operation");
            }
            return "数据库 " + database + (operation.isEmpty() ? "" : " " + operation);
        }
        return span.getKind() == Span.SpanKind.SPAN_KIND_INTERNAL ? span.getName() : "";
    }

    public static String attribute(List<KeyValue> attributes, String key) {
        for (KeyValue attribute : attributes) {
            if (key.equals(attribute.getKey())) {
                return attribute.getValue().getStringValue();
            }
        }
        return "";
    }

    public static List<Row> top(List<Sample> samples, int limit) {
        samples.sort(Comparator.comparing((Sample sample) -> sample.name).thenComparingLong(sample -> sample.nanos));
        List<Row> rows = new ArrayList<Row>();
        int first = 0;
        while (first < samples.size()) {
            int end = first + 1;
            while (end < samples.size() && samples.get(end).name.equals(samples.get(first).name)) {
                end++;
            }
            rows.add(new Row(samples, first, end));
            first = end;
        }
        rows.sort(Comparator.comparingLong((Row row) -> row.p95).reversed()
                .thenComparing(Comparator.comparingInt((Row row) -> row.count).reversed())
                .thenComparing(row -> row.name));
        return Collections.unmodifiableList(rows.subList(0, Math.min(limit, rows.size())));
    }

    public static String millis(long nanos) {
        return String.format(Locale.ROOT, "%.2f", nanos / 1000000.0);
    }

    private static long percentile(List<Sample> values, int first, int count, double fraction) {
        return values.get(first + (int) Math.ceil(count * fraction) - 1).nanos;
    }
}
