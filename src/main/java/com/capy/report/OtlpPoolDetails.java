package com.capy.report;

import com.capy.otlp.OtlpSpanLatencies;
import com.capy.otlp.PoolTelemetry;
import com.capy.otlp.PoolTelemetry.Measure;
import com.capy.util.FormatUtils;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.metrics.v1.Metric;
import io.opentelemetry.proto.metrics.v1.NumberDataPoint;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.StringJoiner;

/**
 * OTLP 池级监控指标聚合与 HTML 渲染器。
 */
final class OtlpPoolDetails {

    private static final int DEFAULT_MAX_POINTS = 100000;
    private static final int TREND_SAMPLES = 20;
    private static final long MISSING = Long.MIN_VALUE;
    private static final Thread.State[] DISPLAY_STATES = {
            Thread.State.RUNNABLE,
            Thread.State.BLOCKED,
            Thread.State.WAITING,
            Thread.State.TIMED_WAITING
    };
    private static final String[] STATE_LABELS = {"运行", "阻塞", "等待", "限时等待"};

    private final PriorityQueue<Point> points = new PriorityQueue<Point>(Comparator.comparingLong(point -> point.time));
    private final int maxPoints;
    private final boolean showTrends;
    private boolean limited;

    OtlpPoolDetails() {
        this(DEFAULT_MAX_POINTS, false);
    }

    OtlpPoolDetails(int maxPoints, boolean showTrends) {
        this.maxPoints = maxPoints;
        this.showTrends = showTrends;
    }

    void add(Metric metric, List<KeyValue> resource) {
        if (!metric.hasGauge()) {
            return;
        }
        Measure measure = null;
        for (Measure option : Measure.values()) {
            if (option.metric.equals(metric.getName())) {
                measure = option;
                break;
            }
        }
        if (measure == null) {
            return;
        }
        String service = OtlpSpanLatencies.attribute(resource, "service.name");
        String instance = OtlpSpanLatencies.attribute(resource, "service.instance.id");
        if (instance.isEmpty()) {
            for (KeyValue attribute : resource) {
                if ("process.pid".equals(attribute.getKey())) {
                    instance = Long.toString(attribute.getValue().getIntValue());
                    break;
                }
            }
        }
        for (NumberDataPoint value : metric.getGauge().getDataPointsList()) {
            List<KeyValue> attributes = value.getAttributesList();
            String id = OtlpSpanLatencies.attribute(attributes, PoolTelemetry.POOL_ID);
            String type = OtlpSpanLatencies.attribute(attributes, PoolTelemetry.POOL_TYPE);
            if (!id.isEmpty() && isPoolType(type) && value.hasAsInt()) {
                if (points.size() == maxPoints) {
                    limited = true;
                    if (value.getTimeUnixNano() < points.peek().time) {
                        continue;
                    }
                    points.poll();
                }
                points.add(new Point(service, instance, id, type,
                        OtlpSpanLatencies.attribute(attributes, PoolTelemetry.POOL_NAME),
                        value.getTimeUnixNano(), measure,
                        OtlpSpanLatencies.attribute(attributes, PoolTelemetry.THREAD_STATE), value.getAsInt()));
            }
        }
    }

    Summary summarize() {
        List<Point> ordered = new ArrayList<Point>(points);
        ordered.sort(Comparator.comparing((Point point) -> point.service)
                .thenComparing(point -> point.instance).thenComparing(point -> point.type)
                .thenComparing(point -> point.id).thenComparingLong(point -> point.time));
        List<Pool> result = new ArrayList<Pool>();
        int first = 0;
        while (first < ordered.size()) {
            Point head = ordered.get(first);
            Pool pool = new Pool(head);
            int next = first;
            while (next < ordered.size() && head.samePool(ordered.get(next))) {
                pool.add(ordered.get(next++));
            }
            result.add(pool);
            first = next;
        }
        int executorCount = 0;
        int connectionCount = 0;
        int pressureCount = 0;
        Map<String, Integer> nameCounts = new HashMap<String, Integer>();
        for (Pool pool : result) {
            if (pool.isExecutor()) {
                executorCount++;
            } else {
                connectionCount++;
            }
            if (pool.severity() != Severity.NORMAL) {
                pressureCount++;
            }
            String key = pool.nameKey();
            Integer count = nameCounts.get(key);
            nameCounts.put(key, count == null ? 1 : count + 1);
        }
        return new Summary(result, executorCount, connectionCount, pressureCount, nameCounts);
    }

    void appendTo(StringBuilder html) {
        appendTo(html, summarize());
    }

    void appendTo(StringBuilder html, Summary summary) {
        html.append("<section id=\"pools\" class=\"report-section\">");
        if (summary.totalCount == 0) {
            html.append("<h2>池级监控</h2><p class=\"empty-state\">当前采集没有线程池或连接池指标。</p></section>");
            return;
        }
        html.append("<div class=\"section-head\"><h2>池级监控</h2>")
                .append("<p class=\"pool-summary-inline\">线程池 ").append(summary.executorCount)
                .append(" · 连接池 ").append(summary.connectionCount);
        if (summary.pressureCount > 0) {
            html.append(" · <span class=\"pool-summary-alert\">高压/等待 ").append(summary.pressureCount).append("</span>");
        }
        html.append("</p></div>");
        html.append("<p class=\"section-desc\">当前值取每个池的最后一次采样，峰值取采集窗口内的最大观测值。")
                .append("线程状态按工作线程统计，活跃数由线程池估算。队列深度表示正在等待执行的任务数。</p>");
        if (limited) {
            html.append("<p class=\"trace-footnote\">保留最近 ").append(maxPoints).append(" 个池指标采样点，峰值按保留的数据计算。</p>");
        }
        appendExecutors(html, summary, showTrends);
        appendConnections(html, summary, showTrends);
        html.append("</section>");
    }

    /**
     * 为大模型生成线程池与连接池压力摘要（按严重度优先排序）。
     */
    void appendAiContext(StringBuilder sb, Summary summary) {
        if (summary == null || summary.totalCount == 0) {
            return;
        }
        sb.append("## 池级监控摘要（线程池 ").append(summary.executorCount)
                .append("，连接池 ").append(summary.connectionCount)
                .append("，高压/等待 ").append(summary.pressureCount).append("）\n");
        List<Pool> ordered = new ArrayList<Pool>(summary.pools);
        ordered.sort(Comparator.comparingInt((Pool p) -> severityRank(p.severity())).reversed()
                .thenComparing(p -> p.name == null ? "" : p.name));
        int execShown = 0;
        int connShown = 0;
        for (Pool pool : ordered) {
            if (pool.isExecutor()) {
                if (execShown >= 12) {
                    continue;
                }
                execShown++;
                sb.append("- [线程池/").append(pool.severity().name()).append("] ")
                        .append(pool.service.isEmpty() ? "" : pool.service + " · ")
                        .append(pool.name)
                        .append(" | 核心/当前/最大=").append(pool.value(Measure.CORE))
                        .append("/").append(pool.value(Measure.SIZE))
                        .append("/").append(pool.bound(Measure.MAX))
                        .append(" | 活跃/空闲=").append(pool.value(Measure.ACTIVE))
                        .append("/").append(pool.value(Measure.IDLE))
                        .append(" | 队列/容量=").append(pool.value(Measure.QUEUE))
                        .append("/").append(pool.bound(Measure.CAPACITY))
                        .append(" | 队列峰值=").append(format(pool.peakQueue));
                StringJoiner stateJoiner = new StringJoiner(", ");
                for (int i = 0; i < DISPLAY_STATES.length; i++) {
                    long c = pool.rawState(DISPLAY_STATES[i]);
                    if (c > 0) {
                        stateJoiner.add(DISPLAY_STATES[i].name() + "=" + c);
                    }
                }
                if (stateJoiner.length() > 0) {
                    sb.append(" | 线程状态=").append(stateJoiner);
                }
                sb.append('\n');
            } else {
                if (connShown >= 12) {
                    continue;
                }
                connShown++;
                sb.append("- [").append(PoolTelemetry.REDIS.equals(pool.type) ? "Redis连接池" : "数据库连接池")
                        .append("/").append(pool.severity().name()).append("] ")
                        .append(pool.service.isEmpty() ? "" : pool.service + " · ")
                        .append(pool.name)
                        .append(" | 总连接/上限=").append(pool.value(Measure.SIZE))
                        .append("/").append(pool.bound(Measure.MAX))
                        .append(" | 活跃/空闲=").append(pool.value(Measure.ACTIVE))
                        .append("/").append(pool.value(Measure.IDLE))
                        .append(" | 当前等待=").append(pool.value(Measure.WAITERS))
                        .append(" | 等待峰值=").append(format(pool.peakWaiters))
                        .append('\n');
            }
        }
        sb.append('\n');
    }

    private static int severityRank(Severity severity) {
        if (severity == Severity.CRITICAL) {
            return 2;
        }
        if (severity == Severity.WARN) {
            return 1;
        }
        return 0;
    }

    private static void appendExecutors(StringBuilder html, Summary summary, boolean showTrends) {
        html.append("<div class=\"pool-group\"><h3 class=\"pool-group-title\">线程池</h3>");
        if (summary.executorCount == 0) {
            html.append("<p class=\"empty-state\">当前采集没有线程池样本。</p></div>");
            return;
        }
        html.append("<div class=\"table-wrap\"><table class=\"pool-table pool-executor-table\"><thead><tr>")
                .append("<th>服务 · 线程池</th><th>核心 / 当前 / 最大</th><th>活跃 / 空闲</th>")
                .append("<th>队列深度 / 容量</th><th>队列峰值</th><th>线程状态</th><th>最后采样</th>")
                .append("</tr></thead><tbody>");
        for (Pool pool : summary.pools) {
            if (!pool.isExecutor()) {
                continue;
            }
            long queue = pool.raw(Measure.QUEUE);
            long capacity = pool.raw(Measure.CAPACITY);
            appendRowStart(html, pool.severity());
            html.append("<th scope=\"row\">").append(label(pool, summary.isDuplicateName(pool))).append("</th>")
                    .append("<td>").append(pool.value(Measure.CORE)).append(" / ").append(pool.value(Measure.SIZE))
                    .append(" / ").append(pool.bound(Measure.MAX)).append("</td>")
                    .append("<td>").append(pool.value(Measure.ACTIVE)).append(" / ").append(pool.value(Measure.IDLE)).append("</td>")
                    .append("<td>").append(pool.value(Measure.QUEUE)).append(" / ").append(pool.bound(Measure.CAPACITY));
            appendMeter(html, queue, capacity, executorQueueBarClass(queue, capacity));
            html.append("</td>");
            appendPeakQueueCell(html, pool.peakQueue, capacity, showTrends ? pool.queueTrend : null);
            appendThreadStateCell(html, pool);
            html.append("<td>").append(time(pool)).append("</td></tr>");
        }
        html.append("</tbody></table></div></div>");
    }

    private static void appendConnections(StringBuilder html, Summary summary, boolean showTrends) {
        html.append("<div class=\"pool-group\"><h3 class=\"pool-group-title\">连接池</h3>");
        if (summary.connectionCount == 0) {
            html.append("<p class=\"empty-state\">当前采集没有连接池样本。</p></div>");
            return;
        }
        html.append("<div class=\"table-wrap\"><table class=\"pool-table pool-conn-table\"><thead><tr>")
                .append("<th>服务 · 连接池</th><th>类型</th><th>总连接 / 上限</th>")
                .append("<th>活跃 / 空闲</th><th>等待线程</th><th>等待峰值</th><th>最后采样</th>")
                .append("</tr></thead><tbody>");
        for (Pool pool : summary.pools) {
            if (pool.isExecutor()) {
                continue;
            }
            long active = pool.raw(Measure.ACTIVE);
            long max = pool.raw(Measure.MAX);
            long waiters = pool.raw(Measure.WAITERS);
            appendRowStart(html, pool.severity());
            html.append("<th scope=\"row\">").append(label(pool, summary.isDuplicateName(pool))).append("</th>")
                    .append("<td class=\"pool-kind\">").append(PoolTelemetry.REDIS.equals(pool.type) ? "Redis" : "数据库").append("</td>")
                    .append("<td>").append(pool.value(Measure.SIZE)).append(" / ").append(pool.bound(Measure.MAX)).append("</td>")
                    .append("<td>").append(pool.value(Measure.ACTIVE)).append(" / ").append(pool.value(Measure.IDLE));
            appendMeter(html, active, max, connectionUsageBarClass(active, max, waiters));
            html.append("</td>");
            html.append(waiters > 0 ? "<td class=\"pool-num-bad\">" : "<td>")
                    .append(pool.value(Measure.WAITERS)).append("</td>");
            if (pool.peakWaiters > 0) {
                html.append(waiters > 0 ? "<td class=\"pool-num-bad\">" : "<td class=\"pool-num-warn\">");
            } else {
                html.append("<td>");
            }
            html.append(format(pool.peakWaiters));
            if (showTrends) {
                appendTrend(html, pool.waiterTrend);
            }
            html.append("</td>")
                    .append("<td>").append(time(pool)).append("</td></tr>");
        }
        html.append("</tbody></table></div></div>");
    }

    private static void appendRowStart(StringBuilder html, Severity severity) {
        if (severity == Severity.CRITICAL) {
            html.append("<tr class=\"pool-row-critical\">");
        } else if (severity == Severity.WARN) {
            html.append("<tr class=\"pool-row-warn\">");
        } else {
            html.append("<tr>");
        }
    }

    private static void appendPeakQueueCell(StringBuilder html, long peakQueue, long capacity, Deque<Long> trend) {
        if (isBounded(capacity) && peakQueue >= 0) {
            if (peakQueue >= capacity) {
                html.append("<td class=\"pool-num-bad\">");
            } else if (peakQueue * 100L >= capacity * 70L) {
                html.append("<td class=\"pool-num-warn\">");
            } else {
                html.append("<td>");
            }
        } else {
            html.append("<td>");
        }
        html.append(format(peakQueue));
        if (trend != null) {
            appendTrend(html, trend);
        }
        html.append("</td>");
    }

    private static void appendTrend(StringBuilder html, Deque<Long> values) {
        if (values.size() < 2) {
            return;
        }
        StringJoiner label = new StringJoiner("、");
        long max = 1;
        for (long value : values) {
            max = Math.max(max, value);
            label.add(Long.toString(value));
        }
        html.append("<span class=\"pool-trend\" role=\"img\" aria-label=\"近期样本：")
                .append(label).append("\" title=\"近期样本：").append(label).append("\">");
        for (long value : values) {
            html.append("<i style=\"height:").append(Math.max(8L, (long) (value * 100.0 / max))).append("%\"></i>");
        }
        html.append("</span>");
    }

    private static void appendThreadStateCell(StringBuilder html, Pool pool) {
        boolean hasAnyState = false;
        StringJoiner detail = new StringJoiner(" · ");
        List<String> nonZeroParts = new ArrayList<String>();
        for (int i = 0; i < DISPLAY_STATES.length; i++) {
            long count = pool.rawState(DISPLAY_STATES[i]);
            if (count == MISSING) {
                continue;
            }
            hasAnyState = true;
            detail.add(STATE_LABELS[i] + " " + count);
            if (count > 0) {
                if (DISPLAY_STATES[i] == Thread.State.BLOCKED) {
                    nonZeroParts.add("<span class=\"pool-state-bad\">" + STATE_LABELS[i] + " " + count + "</span>");
                } else {
                    nonZeroParts.add(STATE_LABELS[i] + " " + count);
                }
            }
        }
        if (!hasAnyState) {
            html.append("<td class=\"pool-state-cell\"><span class=\"pool-muted\">—</span></td>");
            return;
        }
        html.append("<td class=\"pool-state-cell\" title=\"").append(FormatUtils.escapeHtml(detail.toString())).append("\">");
        if (nonZeroParts.isEmpty()) {
            html.append("<span class=\"pool-muted\">空闲 0</span>");
        } else {
            html.append(String.join(" · ", nonZeroParts));
        }
        html.append("</td>");
    }

    private static void appendMeter(StringBuilder html, long current, long bound, String levelClass) {
        if (current < 0 || !isBounded(bound)) {
            return;
        }
        double pct = Math.min(100.0, current * 100.0 / bound);
        html.append("<div class=\"pool-meter\" aria-hidden=\"true\"><span class=\"pool-meter-bar")
                .append(levelClass).append("\" style=\"width:")
                .append(String.format(Locale.ROOT, "%.2f", pct)).append("%\"></span></div>");
    }

    private static String executorQueueBarClass(long queue, long capacity) {
        if (!isBounded(capacity) || queue < 0) {
            return "";
        }
        if (queue >= capacity) {
            return " is-critical";
        }
        if (queue * 100L >= capacity * 70L) {
            return " is-warn";
        }
        return "";
    }

    private static String connectionUsageBarClass(long active, long max, long waiters) {
        if (!isBounded(max) || active < 0) {
            return "";
        }
        if (active >= max && waiters > 0) {
            return " is-critical";
        }
        if (active >= max || active * 100L >= max * 80L) {
            return " is-warn";
        }
        return "";
    }

    private static String label(Pool pool, boolean duplicate) {
        StringBuilder sb = new StringBuilder();
        sb.append("<span title=\"").append(FormatUtils.escapeHtml(pool.instance + " / " + pool.id)).append("\">");
        if (!pool.service.isEmpty()) {
            sb.append("<span class=\"pool-service\">").append(FormatUtils.escapeHtml(pool.service))
                    .append("</span><span class=\"pool-sep\"> · </span>");
        }
        sb.append("<span class=\"pool-name\">").append(FormatUtils.escapeHtml(pool.name)).append("</span>");
        if (duplicate) {
            sb.append("<span class=\"pool-id-hint\">#").append(FormatUtils.escapeHtml(pool.id)).append("</span>");
        }
        sb.append("</span>");
        return sb.toString();
    }

    private static String time(Pool pool) {
        if (pool.latestTime <= 0) {
            return "—";
        }
        long millis = pool.latestTime / 1000000L;
        return "<time title=\"" + FormatUtils.escapeHtml(FormatUtils.formatTimestamp(millis)) + "\">"
                + FormatUtils.escapeHtml(FormatUtils.formatShortTime(millis)) + "</time>";
    }

    private static boolean isPoolType(String type) {
        return PoolTelemetry.EXECUTOR.equals(type) || PoolTelemetry.DATABASE.equals(type)
                || PoolTelemetry.REDIS.equals(type);
    }

    private static boolean isBounded(long bound) {
        return bound > 0 && bound < Integer.MAX_VALUE;
    }

    private static String format(long value) {
        return value == MISSING ? "—" : (value == -1 ? "不限" : Long.toString(value));
    }

    private static String formatBound(long value) {
        return value == MISSING ? "—" : (value == -1 || value >= Integer.MAX_VALUE ? "不限" : Long.toString(value));
    }

    enum Severity {
        NORMAL, WARN, CRITICAL
    }

    static final class Summary {
        final List<Pool> pools;
        final int totalCount;
        final int executorCount;
        final int connectionCount;
        final int pressureCount;
        private final Map<String, Integer> nameCounts;

        private Summary(List<Pool> pools, int executorCount, int connectionCount,
                        int pressureCount, Map<String, Integer> nameCounts) {
            this.pools = pools;
            this.totalCount = pools.size();
            this.executorCount = executorCount;
            this.connectionCount = connectionCount;
            this.pressureCount = pressureCount;
            this.nameCounts = nameCounts;
        }

        private boolean isDuplicateName(Pool pool) {
            Integer count = nameCounts.get(pool.nameKey());
            return count != null && count > 1;
        }
    }

    private static final class Point {
        private final String service;
        private final String instance;
        private final String id;
        private final String type;
        private final String name;
        private final long time;
        private final Measure measure;
        private final String state;
        private final long value;

        private Point(String service, String instance, String id, String type, String name, long time,
                      Measure measure, String state, long value) {
            this.service = service;
            this.instance = instance;
            this.id = id;
            this.type = type;
            this.name = name;
            this.time = time;
            this.measure = measure;
            this.state = state;
            this.value = value;
        }

        private boolean samePool(Point other) {
            return service.equals(other.service) && instance.equals(other.instance)
                    && id.equals(other.id) && type.equals(other.type);
        }
    }

    private static final class Pool {
        private final String service;
        private final String instance;
        private final String id;
        private final String type;
        private final long[] values = new long[Measure.values().length];
        private final long[] states = new long[Thread.State.values().length];
        private String name;
        private long latestTime = Long.MIN_VALUE;
        private long peakQueue = MISSING;
        private long peakWaiters = MISSING;
        private final Deque<Long> queueTrend = new ArrayDeque<Long>();
        private final Deque<Long> waiterTrend = new ArrayDeque<Long>();

        private Pool(Point point) {
            service = point.service;
            instance = point.instance;
            id = point.id;
            type = point.type;
        }

        private void add(Point point) {
            if (point.time != latestTime) {
                Arrays.fill(values, MISSING);
                Arrays.fill(states, MISSING);
                latestTime = point.time;
            }
            name = point.name.isEmpty() ? id : point.name;
            if (point.measure == Measure.STATES) {
                for (Thread.State state : Thread.State.values()) {
                    if (state.name().equals(point.state)) {
                        states[state.ordinal()] = point.value;
                    }
                }
            } else {
                values[point.measure.ordinal()] = point.value;
                if (point.measure == Measure.QUEUE) {
                    peakQueue = Math.max(peakQueue, point.value);
                    appendRecent(queueTrend, point.value);
                } else if (point.measure == Measure.WAITERS) {
                    peakWaiters = Math.max(peakWaiters, point.value);
                    appendRecent(waiterTrend, point.value);
                }
            }
        }

        private static void appendRecent(Deque<Long> trend, long value) {
            if (trend.size() == TREND_SAMPLES) {
                trend.removeFirst();
            }
            trend.addLast(value);
        }

        private boolean isExecutor() {
            return PoolTelemetry.EXECUTOR.equals(type);
        }

        private String nameKey() {
            return service + "\0" + type + "\0" + (name == null ? "" : name);
        }

        private long raw(Measure measure) {
            return values[measure.ordinal()];
        }

        private long rawState(Thread.State state) {
            return states[state.ordinal()];
        }

        private String value(Measure measure) {
            return format(raw(measure));
        }

        private String bound(Measure measure) {
            return formatBound(raw(measure));
        }

        private Severity severity() {
            if (isExecutor()) {
                long blocked = rawState(Thread.State.BLOCKED);
                long queue = raw(Measure.QUEUE);
                long capacity = raw(Measure.CAPACITY);
                long max = raw(Measure.MAX);
                long active = raw(Measure.ACTIVE);
                if (blocked > 0 || (isBounded(capacity) && queue >= capacity)) {
                    return Severity.CRITICAL;
                }
                if ((isBounded(capacity) && queue >= 0 && queue * 100L >= capacity * 70L)
                        || (isBounded(max) && active >= max && queue > 0)) {
                    return Severity.WARN;
                }
                return Severity.NORMAL;
            }
            long waiters = raw(Measure.WAITERS);
            long max = raw(Measure.MAX);
            long active = raw(Measure.ACTIVE);
            if (waiters > 0) {
                return Severity.CRITICAL;
            }
            if (peakWaiters > 0 || (isBounded(max) && active >= max)) {
                return Severity.WARN;
            }
            return Severity.NORMAL;
        }
    }
}
