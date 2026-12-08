package com.capy.report;

import com.capy.otlp.OtlpSpanLatencies;
import com.capy.util.FormatUtils;
import com.google.protobuf.ByteString;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.trace.v1.ResourceSpans;
import io.opentelemetry.proto.trace.v1.ScopeSpans;
import io.opentelemetry.proto.trace.v1.Span;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.StringJoiner;

final class OtlpTraceDetails {

    private static final int MAX_STEPS = 100000;
    private static final int MAX_ROWS_PER_TRACE = 60;
    private static final char[] HEX = "0123456789abcdef".toCharArray();
    private final List<Step> steps = new ArrayList<Step>();
    private boolean limited;

    void add(ExportTraceServiceRequest batch) {
        for (ResourceSpans resource : batch.getResourceSpansList()) {
            String service = OtlpSpanLatencies.attribute(resource.getResource().getAttributesList(), "service.name");
            for (ScopeSpans scope : resource.getScopeSpansList()) {
                for (Span span : scope.getSpansList()) {
                    if (steps.size() >= MAX_STEPS) {
                        limited = true;
                        return;
                    }
                    if (span.getTraceId().size() == 16 && span.getSpanId().size() == 8
                            && span.getStartTimeUnixNano() > 0 && span.getEndTimeUnixNano() >= span.getStartTimeUnixNano()) {
                        steps.add(new Step(span, service));
                    }
                }
            }
        }
    }

    void appendTo(StringBuilder html, List<OtlpSpanLatencies.Row> routes) {
        html.append("<section id=\"traces\" class=\"report-section\">")
                .append("<div class=\"section-head\"><h2>代表性慢请求调用链与快慢对比</h2>");
        if (routes.isEmpty()) {
            html.append("</div><p class=\"empty-state\">当前采集没有 HTTP 服务端 Span。</p></section>");
            return;
        }
        html.append("<div class=\"segmented-control\" role=\"group\" aria-label=\"调用链展开控制\">")
                .append("<button type=\"button\" data-trace-action=\"expand\" aria-pressed=\"true\">全部展开</button>")
                .append("<button type=\"button\" data-trace-action=\"collapse\" aria-pressed=\"false\">全部折叠</button>")
                .append("</div></div>");
        html.append("<p class=\"section-desc\">同一接口选取 P50 对应的请求与最慢请求。两张瀑布图使用相同时间刻度。")
                .append("子调用覆盖时间取区间并集。未覆盖时间表示现有 Span 无法解释的区间。")
                .append("跨主机时钟偏差可能产生负偏移。</p>");
        if (limited) {
            html.append("<p class=\"trace-footnote\">调用链明细最多索引 ").append(MAX_STEPS).append(" 个 Span。</p>");
        }
        steps.sort(Comparator.comparing((Step step) -> step.traceId).thenComparingLong(step -> step.start));
        for (OtlpSpanLatencies.Row route : routes) {
            List<Step> requests = new ArrayList<Step>();
            for (Step step : steps) {
                if (route.name.equals(step.route)) {
                    requests.add(step);
                }
            }
            if (requests.isEmpty()) {
                continue;
            }
            requests.sort(Comparator.comparingLong(step -> step.duration));
            Step slowest = requests.get(requests.size() - 1);
            RequestSample slow = sample(slowest);
            html.append("<article class=\"route-group\"><h3>").append(FormatUtils.escapeHtml(route.name)).append("</h3>");
            if (requests.size() > 1) {
                RequestSample typical = sample(requests.get((requests.size() - 1) / 2));
                appendComparison(html, typical, slow);
                appendTrace(html, "典型请求（P50）", typical, slowest.duration);
            } else {
                html.append("<p class=\"trace-footnote\">只有一条可展开的请求样本。</p>");
            }
            appendTrace(html, "最慢请求", slow, slowest.duration);
            html.append("</article>");
        }
        html.append("</section>");
    }

    private static void appendComparison(StringBuilder html, RequestSample typical, RequestSample slow) {
        html.append("<div class=\"table-wrap trace-comparison\"><table><thead><tr><th scope=\"col\">对比项</th>")
                .append("<th scope=\"col\">典型请求（P50）</th><th scope=\"col\">最慢请求</th>")
                .append("<th scope=\"col\">变化</th></tr></thead><tbody>");
        comparisonDuration(html, "请求耗时", typical.root.duration, slow.root.duration);
        comparisonDuration(html, "子调用覆盖时间", typical.covered, slow.covered);
        comparisonDuration(html, "未覆盖时间", typical.root.duration - typical.covered, slow.root.duration - slow.covered);
        comparisonCount(html, "数据库调用数", typical.databaseCalls, slow.databaseCalls);
        long dbOffsetDiff = (slow.firstDatabaseStart - slow.root.start) - (typical.firstDatabaseStart - typical.root.start);
        String dbOffsetChange = typical.databaseCalls == 0 || slow.databaseCalls == 0 ? "—" : durationChange(dbOffsetDiff);
        String dbOffsetTrend = typical.databaseCalls == 0 || slow.databaseCalls == 0
                ? "cmp-flat" : trendClass(dbOffsetDiff);
        comparisonRow(html, dbOffsetTrend, "首个数据库调用的开始偏移",
                typical.firstDatabaseOffset(), slow.firstDatabaseOffset(), dbOffsetChange);
        comparisonCount(html, "下游调用数", typical.downstreamCalls, slow.downstreamCalls);
        html.append("</tbody></table></div>");
    }

    private static void comparisonDuration(StringBuilder html, String name, long typical, long slow) {
        long diff = slow - typical;
        comparisonRow(html, trendClass(diff), name, duration(typical), duration(slow), durationChange(diff));
    }

    private static String durationChange(long difference) {
        return (difference > 0 ? "+" : "") + duration(difference);
    }

    private static void comparisonCount(StringBuilder html, String name, int typical, int slow) {
        int difference = slow - typical;
        comparisonRow(html, trendClass(difference), name, Integer.toString(typical), Integer.toString(slow),
                (difference > 0 ? "+" : "") + difference);
    }

    private static String trendClass(long difference) {
        if (difference > 0) {
            return "cmp-up";
        }
        if (difference < 0) {
            return "cmp-down";
        }
        return "cmp-flat";
    }

    private static void comparisonRow(
            StringBuilder html,
            String trendClass,
            String name,
            String typical,
            String slow,
            String change) {
        html.append("<tr class=\"").append(trendClass).append("\"><th scope=\"row\">").append(name)
                .append("</th><td>").append(typical)
                .append("</td><td>").append(slow).append("</td><td>").append(change).append("</td></tr>");
    }

    private static void appendTrace(StringBuilder html, String label, RequestSample sample, long scale) {
        Step root = sample.root;
        html.append("<details class=\"request-trace\" open><summary><span class=\"trace-summary-title\">")
                .append(label).append("</span><span class=\"trace-summary-duration\">")
                .append(duration(root.duration)).append("</span></summary><div class=\"trace-body\">")
                .append("<div class=\"trace-meta\"><p>Trace ID <code class=\"trace-id\">")
                .append(root.traceId).append("</code><button type=\"button\" class=\"copy-trace\" data-copy=\"")
                .append(root.traceId).append("\">复制</button></p>");
        if (sample.longestGap.length() > 0) {
            html.append("<p>最大未覆盖区间 <strong>").append(duration(sample.longestGap.start))
                    .append(" 至 ").append(duration(sample.longestGap.end)).append("</strong>，共 ")
                    .append(duration(sample.longestGap.length())).append("。</p>");
        }
        html.append("</div><div class=\"trace-table\"><table><thead><tr><th>调用 / SQL</th><th>类型</th>")
                .append("<th>开始偏移 (ms)</th><th>耗时 (ms)</th><th>状态</th><th class=\"timeline-column\">")
                .append("<span>0</span><span>").append(duration(scale)).append("</span></th></tr></thead><tbody>");
        html.append("<tr class=\"coverage-summary-row\"><th scope=\"row\" colspan=\"5\">子调用覆盖与未覆盖区间</th><td>");
        html.append("<div class=\"timeline\" aria-hidden=\"true\">");
        appendBar(html, "gap-bar", new Interval(0, root.duration), scale);
        for (int i = 0; i < Math.min(sample.coverage.size(), MAX_ROWS_PER_TRACE); i++) {
            appendBar(html, "observed-bar", sample.coverage.get(i), scale);
        }
        List<StackSample> stacks = sample.uncoveredStacks();
        for (StackSample stack : stacks) {
            if (scale > 0) {
                html.append("<span class=\"stack-point\" style=\"left:")
                        .append(String.format(Locale.ROOT, "%.5f", (stack.timestamp - root.start) * 100.0 / scale))
                        .append("%\"></span>");
            }
        }
        html.append("</div></td></tr>");
        for (int i = 0; i < Math.min(sample.calls.size(), MAX_ROWS_PER_TRACE); i++) {
            appendStep(html, sample.calls.get(i), root, scale);
        }
        html.append("</tbody></table></div>")
                .append("<p class=\"timeline-legend\"><span class=\"request-label\">请求总耗时</span>")
                .append("<span class=\"observed-label\">已覆盖</span>")
                .append("<span class=\"gap-label\">未覆盖</span>");
        if (!stacks.isEmpty()) {
            html.append("<span class=\"stack-label\">线程栈采样点</span>");
        }
        html.append("</p>");
        appendStacks(html, root.start, stacks, sample.longestGap.length() > 0);
        if (sample.calls.size() == 1) {
            html.append("<p class=\"trace-footnote\">这条请求只采集到入口 Span。入口耗时还无法拆分到 SQL、下游调用或业务方法。</p>");
        } else if (sample.calls.size() > MAX_ROWS_PER_TRACE) {
            html.append("<p class=\"trace-footnote\">瀑布图最多展示 ").append(MAX_ROWS_PER_TRACE).append(" 行。对比统计包含已关联的全部调用。</p>");
        }
        html.append("</div></details>");
    }

    private static void appendStacks(StringBuilder html, long requestStart, List<StackSample> stacks, boolean hasGap) {
        if (!hasGap) {
            return;
        }
        html.append("<h4>未覆盖区间的请求线程栈</h4>");
        if (stacks.isEmpty()) {
            html.append("<p class=\"trace-footnote\">这条请求的未覆盖区间内没有采到线程栈。</p>");
            return;
        }
        List<StackGroup> groups = new ArrayList<StackGroup>();
        for (StackSample stack : stacks) {
            StackGroup match = null;
            for (StackGroup group : groups) {
                if (group.sample.threadId == stack.threadId && group.sample.state.equals(stack.state)
                        && group.sample.frames.equals(stack.frames)) {
                    match = group;
                    break;
                }
            }
            if (match == null) {
                match = new StackGroup(stack);
                groups.add(match);
            }
            match.offsets.add(duration(stack.timestamp - requestStart));
            match.count++;
        }
        html.append("<p class=\"trace-footnote\">共 ").append(stacks.size())
                .append(" 个采样点。采样点记录该时刻的线程状态和调用栈。</p>");
        for (StackGroup group : groups) {
            html.append("<p class=\"stack-meta\">线程 ").append(group.sample.threadId).append(" · <code>")
                    .append(FormatUtils.escapeHtml(group.sample.state)).append("</code> · ")
                    .append(group.count).append(" 个样本 · ").append(group.offsets).append("</p>")
                    .append("<pre class=\"stack-trace\"><code>")
                    .append(FormatUtils.escapeHtml(group.sample.frames)).append("</code></pre>");
        }
    }

    private RequestSample sample(Step root) {
        int first = lowerBound(root.traceId);
        int end = first;
        while (end < steps.size() && steps.get(end).traceId.equals(root.traceId)) {
            end++;
        }
        List<Step> trace = new ArrayList<Step>(steps.subList(first, end));
        trace.sort(Comparator.comparing((Step step) -> step.parentId).thenComparingLong(step -> step.start));
        List<TraceCall> calls = new ArrayList<TraceCall>();
        Deque<TraceCall> pending = new ArrayDeque<TraceCall>();
        Set<String> visited = new HashSet<String>();
        pending.push(new TraceCall(root, 0));
        while (!pending.isEmpty()) {
            TraceCall call = pending.pop();
            if (!visited.add(call.step.id)) {
                continue;
            }
            calls.add(call);
            int child = lowerBoundParent(trace, call.step.id);
            int after = child;
            while (after < trace.size() && trace.get(after).parentId.equals(call.step.id)) {
                after++;
            }
            for (int i = after - 1; i >= child; i--) {
                pending.push(new TraceCall(trace.get(i), call.depth + 1));
            }
        }
        return new RequestSample(root, calls);
    }

    private static int lowerBoundParent(List<Step> trace, String id) {
        int low = 0;
        int high = trace.size();
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (trace.get(middle).parentId.compareTo(id) < 0) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return low;
    }

    private int lowerBound(String id) {
        int low = 0;
        int high = steps.size();
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (steps.get(middle).traceId.compareTo(id) < 0) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return low;
    }

    private static void appendStep(StringBuilder html, TraceCall call, Step root, long scale) {
        Step step = call.step;
        html.append("<tr class=\"").append(stepRowClass(step)).append("\"><td style=\"padding-left:")
                .append(Math.min(call.depth, 12) + 1).append("rem\">")
                .append(FormatUtils.escapeHtml(step.name));
        if (!step.sql.isEmpty()) {
            html.append("<code class=\"sql-text\">").append(FormatUtils.escapeHtml(step.sql)).append("</code>");
        } else if ("数据库".equals(step.type)) {
            html.append("<small class=\"sql-text\">未采集 SQL 文本</small>");
        }
        html.append("</td><td>").append(step.type)
                .append("</td><td>").append(OtlpSpanLatencies.millis(step.start - root.start))
                .append("</td><td>").append(OtlpSpanLatencies.millis(step.duration))
                .append("</td><td>").append(FormatUtils.escapeHtml(step.status))
                .append("</td><td><div class=\"timeline\" aria-hidden=\"true\">");
        appendBar(html, call.depth == 0 ? "request-bar" : "observed-bar", Interval.withinRequest(step, root), scale);
        html.append("</div></td></tr>");
    }

    private static String stepRowClass(Step step) {
        String base;
        if ("HTTP 入口".equals(step.type)) {
            base = "step-entry";
        } else if ("数据库".equals(step.type)) {
            base = "step-db";
        } else if ("下游调用".equals(step.type)) {
            base = "step-downstream";
        } else {
            base = "step-app";
        }
        boolean isError = "错误".equals(step.status) || step.status.startsWith("5");
        return isError ? base + " step-error" : base;
    }

    private static void appendBar(StringBuilder html, String cssClass, Interval interval, long scale) {
        if (interval.length() > 0 && scale > 0) {
            html.append("<span class=\"").append(cssClass).append("\" style=\"left:")
                    .append(String.format(Locale.ROOT, "%.5f", interval.start * 100.0 / scale))
                    .append("%;width:").append(String.format(Locale.ROOT, "%.5f", interval.length() * 100.0 / scale))
                    .append("%\"></span>");
        }
    }

    private static String duration(long nanos) {
        return OtlpSpanLatencies.millis(nanos) + " ms";
    }

    private static final class TraceCall {
        private final Step step;
        private final int depth;

        private TraceCall(Step step, int depth) {
            this.step = step;
            this.depth = depth;
        }
    }

    private static final class Interval {
        private final long start;
        private final long end;

        private Interval(long start, long end) {
            this.start = start;
            this.end = end;
        }

        private static Interval withinRequest(Step step, Step root) {
            long offset = step.start - root.start;
            return new Interval(Math.max(0, offset), Math.min(root.duration, offset + step.duration));
        }

        private long length() {
            return Math.max(0, end - start);
        }
    }

    private static final class RequestSample {
        private final Step root;
        private final List<TraceCall> calls;
        private final List<Interval> coverage = new ArrayList<Interval>();
        private long covered;
        private Interval longestGap = new Interval(0, 0);
        private int databaseCalls;
        private int downstreamCalls;
        private long firstDatabaseStart = Long.MAX_VALUE;

        private RequestSample(Step root, List<TraceCall> calls) {
            this.root = root;
            this.calls = calls;
            List<Interval> intervals = new ArrayList<Interval>();
            for (int i = 1; i < calls.size(); i++) {
                Step step = calls.get(i).step;
                Interval interval = Interval.withinRequest(step, root);
                if (interval.length() > 0) {
                    intervals.add(interval);
                }
                if ("数据库".equals(step.type)) {
                    databaseCalls++;
                    firstDatabaseStart = Math.min(firstDatabaseStart, step.start);
                } else if ("下游调用".equals(step.type)) {
                    downstreamCalls++;
                }
            }
            intervals.sort(Comparator.comparingLong(interval -> interval.start));
            for (Interval interval : intervals) {
                int lastIndex = coverage.size() - 1;
                if (lastIndex >= 0 && interval.start <= coverage.get(lastIndex).end) {
                    Interval last = coverage.get(lastIndex);
                    coverage.set(lastIndex, new Interval(last.start, Math.max(last.end, interval.end)));
                } else {
                    coverage.add(interval);
                }
            }
            long previousEnd = 0;
            for (Interval interval : coverage) {
                rememberGap(previousEnd, interval.start);
                covered += interval.length();
                previousEnd = interval.end;
            }
            rememberGap(previousEnd, root.duration);
        }

        private void rememberGap(long start, long end) {
            if (end - start > longestGap.length()) {
                longestGap = new Interval(start, end);
            }
        }

        private String firstDatabaseOffset() {
            return databaseCalls == 0 ? "—" : duration(firstDatabaseStart - root.start);
        }

        private List<StackSample> uncoveredStacks() {
            List<StackSample> result = new ArrayList<StackSample>();
            for (StackSample stack : root.stacks) {
                long offset = stack.timestamp - root.start;
                if (offset >= 0 && offset < root.duration && !coveredAt(offset)) {
                    result.add(stack);
                }
            }
            result.sort(Comparator.comparingLong(stack -> stack.timestamp));
            return result;
        }

        private boolean coveredAt(long offset) {
            for (Interval interval : coverage) {
                if (offset < interval.start) {
                    return false;
                }
                if (offset < interval.end) {
                    return true;
                }
            }
            return false;
        }
    }

    private static final class StackGroup {
        private final StackSample sample;
        private final StringJoiner offsets = new StringJoiner("、");
        private int count;

        private StackGroup(StackSample sample) {
            this.sample = sample;
        }
    }

    private static final class StackSample {
        private final long timestamp;
        private final long threadId;
        private final String state;
        private final String frames;

        private StackSample(Span.Event event) {
            timestamp = event.getTimeUnixNano();
            state = OtlpSpanLatencies.attribute(event.getAttributesList(), "capy.stack.thread.state");
            frames = OtlpSpanLatencies.attribute(event.getAttributesList(), "capy.stack.frames");
            long id = 0L;
            for (KeyValue attribute : event.getAttributesList()) {
                if ("capy.stack.thread.id".equals(attribute.getKey())) {
                    id = attribute.getValue().getIntValue();
                    break;
                }
            }
            threadId = id;
        }

        private static List<StackSample> read(Span span) {
            if (span.getEventsCount() == 0) {
                return Collections.emptyList();
            }
            List<StackSample> result = new ArrayList<StackSample>();
            for (Span.Event event : span.getEventsList()) {
                if ("capy.request.stack".equals(event.getName())) {
                    StackSample sample = new StackSample(event);
                    if (!sample.frames.isEmpty()) {
                        result.add(sample);
                    }
                }
            }
            return result;
        }
    }

    private static String hex(ByteString value) {
        StringBuilder text = new StringBuilder(value.size() * 2);
        for (byte b : value.toByteArray()) {
            text.append(HEX[(b & 0xff) >>> 4]).append(HEX[b & 0xf]);
        }
        return text.toString();
    }

    private static final class Step {
        private final String traceId;
        private final String id;
        private final String parentId;
        private final String route;
        private final String name;
        private final String type;
        private final String sql;
        private final String status;
        private final long start;
        private final long duration;
        private final List<StackSample> stacks;

        private Step(Span span, String service) {
            traceId = hex(span.getTraceId());
            id = hex(span.getSpanId());
            parentId = hex(span.getParentSpanId());
            start = span.getStartTimeUnixNano();
            duration = span.getEndTimeUnixNano() - start;
            String httpRoute = OtlpSpanLatencies.routeName(span);
            route = httpRoute.isEmpty() || service.isEmpty() ? httpRoute : service + " · " + httpRoute;
            stacks = route.isEmpty() ? Collections.emptyList() : StackSample.read(span);
            List<KeyValue> attributes = span.getAttributesList();
            String database = OtlpSpanLatencies.attribute(attributes, "db.system.name");
            if (database.isEmpty()) {
                database = OtlpSpanLatencies.attribute(attributes, "db.system");
            }
            String statement = OtlpSpanLatencies.attribute(attributes, "db.query.text");
            if (statement.isEmpty()) {
                statement = OtlpSpanLatencies.attribute(attributes, "db.statement");
            }
            sql = statement;
            String server = OtlpSpanLatencies.attribute(attributes, "server.address");
            if (!database.isEmpty() || !sql.isEmpty()) {
                String summary = OtlpSpanLatencies.attribute(attributes, "db.query.summary");
                if (summary.isEmpty()) {
                    summary = OtlpSpanLatencies.attribute(attributes, "db.operation.name");
                }
                if (summary.isEmpty()) {
                    summary = OtlpSpanLatencies.attribute(attributes, "db.operation");
                }
                name = database.isEmpty() ? (summary.isEmpty() ? span.getName() : summary)
                        : (summary.isEmpty() ? database : database + " · " + summary);
                type = "数据库";
            } else if (span.getKind() == Span.SpanKind.SPAN_KIND_CLIENT) {
                name = server.isEmpty() ? span.getName() : span.getName() + " · " + server;
                type = "下游调用";
            } else {
                name = httpRoute.isEmpty() ? span.getName() : httpRoute;
                type = httpRoute.isEmpty() ? "应用调用" : "HTTP 入口";
            }
            status = status(span);
        }

        private static String status(Span span) {
            for (KeyValue attribute : span.getAttributesList()) {
                if ("http.response.status_code".equals(attribute.getKey()) || "http.status_code".equals(attribute.getKey())) {
                    long code = attribute.getValue().getIntValue();
                    if (code > 0) {
                        return Long.toString(code);
                    }
                }
            }
            return span.getStatus().getCodeValue() == 2 ? "错误" : "—";
        }
    }
}
