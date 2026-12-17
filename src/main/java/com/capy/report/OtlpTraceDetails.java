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
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.StringJoiner;

final class OtlpTraceDetails {

    private static final int MAX_STEPS = 100000;
    private static final int CANDIDATE_RESERVOIR = 256;
    private static final int MAX_ROWS_PER_TRACE = 60;
    private static final int MAX_AI_SEGMENTS_PER_ROUTE = 6;
    private static final int AI_SEGMENT_CHARS_PER_ROUTE = 1700;
    private static final char[] HEX = "0123456789abcdef".toCharArray();
    private static final String[] FRAMEWORK_PREFIXES = {
            "java.", "javax.", "jakarta.", "sun.", "com.sun.", "jdk.",
            "org.ietf.", "org.omg.", "org.w3c.", "org.xml.",
            "org.apache.catalina.", "org.apache.coyote.", "org.apache.tomcat.", "org.apache.jasper.",
            "org.eclipse.jetty.", "io.undertow.", "org.xnio.", "io.netty.", "reactor.",
            "org.springframework.", "org.aopalliance.", "net.sf.cglib.", "org.objenesis.", "org.aspectj.",
            "org.apache.ibatis.", "org.mybatis.", "com.baomidou.mybatisplus.", "org.hibernate.",
            "com.zaxxer.hikari.", "com.alibaba.druid.", "com.mysql.", "org.postgresql.", "org.h2.", "oracle.jdbc.",
            "redis.clients.", "io.lettuce.", "org.redisson.", "com.fasterxml.jackson.", "com.alibaba.fastjson", "com.google.gson.",
            "org.slf4j.", "ch.qos.logback.", "org.apache.logging.", "io.opentelemetry.", "net.bytebuddy.",
            "org.apache.http.", "okhttp3.", "feign.", "org.apache.dubbo.", "com.alibaba.dubbo.", "io.grpc.",
            "com.google.common.", "org.apache.commons.", "cn.hutool.",
            "com.ctrip.framework.apollo.", "com.alibaba.nacos.", "com.alibaba.csp.sentinel.", "io.seata.",
            "com.github.pagehelper.", "org.apache.kafka.", "org.apache.rocketmq.", "com.rabbitmq.",
            "com.capy.otelagent."
    };
    private static final String[] WRAPPER_SCOPE_PREFIXES = {
            "io.opentelemetry.spring-webmvc",
            "io.opentelemetry.spring-web",
            "io.opentelemetry.servlet",
            "io.opentelemetry.tomcat",
            "io.opentelemetry.jetty",
            "io.opentelemetry.undertow",
            "io.opentelemetry.jaxrs",
            "io.opentelemetry.struts",
            "io.opentelemetry.play",
            "io.opentelemetry.vertx"
    };
    private final List<String> appPackages;
    private final Map<String, RouteCandidates> candidatesByRoute = new HashMap<String, RouteCandidates>();
    private final Map<String, SelectedPair> selectedByRoute = new HashMap<String, SelectedPair>();
    private final Random random = new Random(0x5A17L);
    private final List<Step> steps = new ArrayList<Step>();
    private boolean limited;

    OtlpTraceDetails() {
        this(Collections.<String>emptyList());
    }

    OtlpTraceDetails(List<String> appPackages) {
        if (appPackages == null || appPackages.isEmpty()) {
            this.appPackages = Collections.emptyList();
        } else {
            List<String> normalized = new ArrayList<String>(appPackages.size());
            for (String item : appPackages) {
                if (item == null) {
                    continue;
                }
                String pkg = item.trim();
                while (pkg.endsWith(".")) {
                    pkg = pkg.substring(0, pkg.length() - 1).trim();
                }
                if (!pkg.isEmpty() && !normalized.contains(pkg)) {
                    normalized.add(pkg);
                }
            }
            this.appPackages = normalized.isEmpty()
                    ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(normalized);
        }
    }

    /**
     * 第一遍扫描：按接口记录全局最慢请求与 P50 蓄水池候选样本，不缓存全量 Span。
     */
    void observe(ExportTraceServiceRequest batch) {
        for (ResourceSpans resource : batch.getResourceSpansList()) {
            String service = OtlpSpanLatencies.attribute(resource.getResource().getAttributesList(), "service.name");
            for (ScopeSpans scope : resource.getScopeSpansList()) {
                for (Span span : scope.getSpansList()) {
                    if (!isValidSpan(span)) {
                        continue;
                    }
                    String httpRoute = OtlpSpanLatencies.routeName(span);
                    if (httpRoute.isEmpty()) {
                        continue;
                    }
                    String route = service.isEmpty() ? httpRoute : service + " · " + httpRoute;
                    long duration = span.getEndTimeUnixNano() - span.getStartTimeUnixNano();
                    Candidate candidate = new Candidate(hex(span.getTraceId()), hex(span.getSpanId()), duration);
                    RouteCandidates bucket = candidatesByRoute.get(route);
                    if (bucket == null) {
                        bucket = new RouteCandidates();
                        candidatesByRoute.put(route, bucket);
                    }
                    bucket.offer(candidate, random);
                }
            }
        }
    }

    /**
     * 从第一遍扫描结果中选出各 Top 接口的 P50 典型请求与全局最慢请求，返回目标 Trace ID 集合。
     */
    Set<String> selectTargetTraces(List<OtlpSpanLatencies.Row> routes) {
        selectedByRoute.clear();
        Set<String> targetTraceIds = new HashSet<String>();
        for (OtlpSpanLatencies.Row route : routes) {
            RouteCandidates bucket = candidatesByRoute.get(route.name);
            if (bucket == null || bucket.slowest == null) {
                continue;
            }
            Candidate slowest = bucket.slowest;
            Candidate typical = null;
            if (bucket.count > 1 && !bucket.reservoir.isEmpty()) {
                List<Candidate> sorted = new ArrayList<Candidate>(bucket.reservoir);
                sorted.sort(Comparator.comparingLong(c -> c.duration));
                typical = sorted.get((sorted.size() - 1) / 2);
                targetTraceIds.add(typical.traceId);
            }
            targetTraceIds.add(slowest.traceId);
            selectedByRoute.put(route.name, new SelectedPair(typical, slowest, bucket.count));
        }
        return targetTraceIds;
    }

    /**
     * 第二遍扫描：仅加载命中的目标 Trace 全部关联 Span。
     */
    void addMatching(ExportTraceServiceRequest batch, Set<String> targetTraceIds) {
        if (targetTraceIds == null || targetTraceIds.isEmpty()) {
            return;
        }
        for (ResourceSpans resource : batch.getResourceSpansList()) {
            String service = OtlpSpanLatencies.attribute(resource.getResource().getAttributesList(), "service.name");
            for (ScopeSpans scope : resource.getScopeSpansList()) {
                String scopeName = scope.getScope().getName();
                for (Span span : scope.getSpansList()) {
                    if (steps.size() >= MAX_STEPS) {
                        limited = true;
                        return;
                    }
                    if (isValidSpan(span) && targetTraceIds.contains(hex(span.getTraceId()))) {
                        steps.add(new Step(span, service, scopeName));
                    }
                }
            }
        }
    }

    private static boolean isValidSpan(Span span) {
        return span.getTraceId().size() == 16 && span.getSpanId().size() == 8
                && span.getStartTimeUnixNano() > 0 && span.getEndTimeUnixNano() >= span.getStartTimeUnixNano();
    }

    void appendTo(StringBuilder html, List<OtlpSpanLatencies.Row> routes) {
        html.append("<section id=\"traces\" class=\"report-section\">")
                .append("<div class=\"section-head\"><h2>代表性慢请求调用链与快慢对比</h2>");
        if (routes.isEmpty()) {
            html.append("</div><p class=\"empty-state\">当前采集没有 HTTP 服务端 Span。</p></section>");
            return;
        }
        html.append("<div class=\"segmented-control\" role=\"group\" aria-label=\"调用链展开控制\">")
                .append("<button type=\"button\" data-trace-action=\"expand\" aria-pressed=\"false\">全部展开</button>")
                .append("<button type=\"button\" data-trace-action=\"collapse\" aria-pressed=\"true\">全部折叠</button>")
                .append("</div></div>");
        html.append("<p class=\"section-desc\">同一接口选取 P50 对应的请求与最慢请求。两张瀑布图使用相同时间刻度。")
                .append("子调用覆盖时间取区间并集。未覆盖时间表示现有 Span 无法解释的区间。")
                .append("跨主机时钟偏差可能产生负偏移。</p>");
        if (limited) {
            html.append("<p class=\"trace-footnote\">调用链明细最多索引 ").append(MAX_STEPS).append(" 个 Span。</p>");
        }
        steps.sort(Comparator.comparing((Step step) -> step.traceId).thenComparingLong(step -> step.start));
        for (OtlpSpanLatencies.Row route : routes) {
            SelectedPair pair = selectedByRoute.get(route.name);
            Step slowest = pair == null ? null : findStep(pair.slowest, route.name);
            Step typicalStep = pair == null ? null : findStep(pair.typical, route.name);
            long sampleCount = pair == null ? 0L : pair.count;
            if (slowest == null) {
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
                slowest = requests.get(requests.size() - 1);
                sampleCount = requests.size();
                if (requests.size() > 1) {
                    typicalStep = requests.get((requests.size() - 1) / 2);
                }
            }
            RequestSample slow = sample(slowest);
            html.append("<article class=\"route-group\"><h3>").append(FormatUtils.escapeHtml(route.name)).append("</h3>");
            if (sampleCount > 1 && typicalStep != null) {
                RequestSample typical = sample(typicalStep);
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

    /**
     * 为大模型生成高密度、可控长度的快慢请求对比、Top SQL 与业务线程栈摘要。
     */
    void appendAiContext(StringBuilder sb, List<OtlpSpanLatencies.Row> routes) {
        if (routes == null || routes.isEmpty()) {
            return;
        }
        steps.sort(Comparator.comparing((Step step) -> step.traceId).thenComparingLong(step -> step.start));
        sb.append("## 代表性慢请求快慢对比、SQL 与业务线程栈（Top ")
                .append(Math.min(5, routes.size())).append(" 接口）\n");
        if (limited) {
            sb.append("- 调用链明细达到索引上限，部分 Trace 可能不完整。\n");
        }
        int routeLimit = Math.min(5, routes.size());
        for (int r = 0; r < routeLimit; r++) {
            OtlpSpanLatencies.Row route = routes.get(r);
            SelectedPair pair = selectedByRoute.get(route.name);
            Step slowest = pair == null ? null : findStep(pair.slowest, route.name);
            Step typicalStep = pair == null ? null : findStep(pair.typical, route.name);
            long sampleCount = pair == null ? 0L : pair.count;
            if (slowest == null) {
                continue;
            }
            RequestSample slow = sample(slowest);
            sb.append("### ").append(r + 1).append(". ").append(OtlpReportExporter.shortAiField(route.name, 110))
                    .append("（样本=").append(route.count)
                    .append(", P50=").append(duration(route.p50))
                    .append(", P95=").append(duration(route.p95))
                    .append(", P99=").append(duration(route.p99)).append("）\n");
            if (sampleCount > 1 && typicalStep != null) {
                RequestSample typical = sample(typicalStep);
                sb.append("- P50典型请求: 总耗时=").append(duration(typical.root.duration))
                        .append(", 子调用覆盖=").append(duration(typical.covered))
                        .append(", 未覆盖=").append(duration(typical.root.duration - typical.covered))
                        .append(", DB调用数=").append(typical.databaseCalls)
                        .append(", 缓存调用数=").append(typical.cacheCalls)
                        .append(", 首DB偏移=").append(typical.firstDatabaseOffset())
                        .append(", 下游数=").append(typical.downstreamCalls).append('\n');
            }
            sb.append("- 最慢请求: TraceID=").append(slow.root.traceId)
                    .append(", 总耗时=").append(duration(slow.root.duration))
                    .append(", 子调用覆盖=").append(duration(slow.covered))
                    .append(", 未覆盖=").append(duration(slow.root.duration - slow.covered))
                    .append(", 最大未覆盖区间=").append(duration(slow.longestGap.length()))
                    .append(", DB调用数=").append(slow.databaseCalls)
                    .append(", 缓存调用数=").append(slow.cacheCalls)
                    .append(", 首DB偏移=").append(slow.firstDatabaseOffset())
                    .append(", 下游数=").append(slow.downstreamCalls).append('\n');

            appendAiTimeline(sb, slow.buildTimelineSegments(appPackages));
            sb.append('\n');
        }
    }

    private static void appendAiTimeline(StringBuilder sb, List<TimelineSegment> segments) {
        int total = segments.size();
        segments.removeIf(TimelineSegment::isTrivialGap);
        segments.sort(Comparator.comparingLong((TimelineSegment segment) -> segment.end - segment.start).reversed());
        List<TimelineSegment> selected = new ArrayList<TimelineSegment>();
        int remaining = AI_SEGMENT_CHARS_PER_ROUTE;
        for (TimelineSegment segment : segments) {
            if (selected.size() == MAX_AI_SEGMENTS_PER_ROUTE) {
                break;
            }
            int length = aiSegmentText(segment).length() + 7;
            if (length > remaining) {
                break;
            }
            remaining -= length;
            selected.add(segment);
        }
        if (selected.isEmpty()) {
            return;
        }
        selected.sort(Comparator.comparingLong(segment -> segment.start));
        sb.append("- 最慢请求共 ").append(total).append(" 段，选取耗时最长的 ")
                .append(selected.size()).append(" 段并按时间排序:\n");
        for (int i = 0; i < selected.size(); i++) {
            sb.append("  ").append(i + 1).append(". ").append(aiSegmentText(selected.get(i))).append('\n');
        }
    }

    private static String aiSegmentText(TimelineSegment segment) {
        StringBuilder line = new StringBuilder("[")
                .append(segment.kind.isGap() ? "未覆盖区间" : segment.kind.label).append("] ")
                .append(OtlpSpanLatencies.millis(segment.start)).append("→")
                .append(OtlpSpanLatencies.millis(segment.end)).append("ms")
                .append(" | 耗时=").append(duration(segment.end - segment.start))
                .append(String.format(Locale.ROOT, " (%.1f%%)", segment.percent));
        if (segment.kind.isGap()) {
            if (!segment.dominantState.isEmpty()) {
                line.append(" | 状态=").append(OtlpReportExporter.shortAiField(segment.dominantState, 32))
                        .append('(').append(explainThreadState(segment.dominantState)).append(')');
            }
            if (!segment.businessPath.isEmpty()) {
                line.append(" | 样本路径=").append(OtlpReportExporter.shortAiField(segment.businessPath, 115));
            }
            if (!segment.topFrame.isEmpty()) {
                line.append(" | 栈顶=").append(OtlpReportExporter.shortAiField(segment.topFrame, 85));
            }
        } else {
            line.append(" | ").append(OtlpReportExporter.shortAiField(segment.title, 90)).append(" | 状态=").append(segment.status);
            if (!segment.callerBusinessFrame.isEmpty()) {
                line.append(" | 附近业务栈帧=").append(OtlpReportExporter.shortAiField(segment.callerBusinessFrame, 80));
            }
            if (!segment.sql.isEmpty()) {
                line.append(" | 命令/SQL=`").append(OtlpReportExporter.shortAiField(segment.sql, 155)).append('`');
            }
        }
        return line.toString();
    }

    /**
     * 从 Top 慢接口的最慢/典型请求中按耗时权重提取待反编译的热点业务类、方法与行号。
     */
    List<OtlpBusinessCodeResolver.HotCodeTarget> extractHotCodeTargets(
            List<OtlpSpanLatencies.Row> routes,
            int maxClasses) {
        if (routes == null || routes.isEmpty() || maxClasses <= 0) {
            return Collections.emptyList();
        }
        steps.sort(Comparator.comparing((Step step) -> step.traceId).thenComparingLong(step -> step.start));
        Map<String, HotTargetAcc> accMap = new LinkedHashMap<String, HotTargetAcc>();
        int routeLimit = Math.min(5, routes.size());
        for (int r = 0; r < routeLimit; r++) {
            OtlpSpanLatencies.Row route = routes.get(r);
            SelectedPair pair = selectedByRoute.get(route.name);
            Step slowest = pair == null ? null : findStep(pair.slowest, route.name);
            if (slowest == null) {
                continue;
            }
            RequestSample slow = sample(slowest);
            collectTargetsFromSample(slow, route.name, accMap);
            Step typicalStep = pair.count > 1 ? findStep(pair.typical, route.name) : null;
            if (typicalStep != null && typicalStep != slowest) {
                collectTargetsFromSample(sample(typicalStep), route.name, accMap);
            }
        }
        if (accMap.isEmpty()) {
            return Collections.emptyList();
        }
        List<HotTargetAcc> ranked = new ArrayList<HotTargetAcc>(accMap.values());
        ranked.sort(Comparator.comparingLong((HotTargetAcc a) -> a.weightNanos).reversed());
        List<OtlpBusinessCodeResolver.HotCodeTarget> result = new ArrayList<OtlpBusinessCodeResolver.HotCodeTarget>();
        int limit = Math.min(maxClasses, ranked.size());
        for (int i = 0; i < limit; i++) {
            HotTargetAcc acc = ranked.get(i);
            result.add(new OtlpBusinessCodeResolver.HotCodeTarget(
                    acc.className,
                    new ArrayList<String>(acc.methods),
                    new ArrayList<Integer>(acc.lines),
                    new ArrayList<String>(acc.contexts),
                    acc.weightNanos));
        }
        return result;
    }

    private void collectTargetsFromSample(RequestSample sample, String routeName, Map<String, HotTargetAcc> accMap) {
        List<TimelineSegment> segments = sample.buildTimelineSegments(appPackages);
        for (TimelineSegment seg : segments) {
            if (seg.kind.isGap()) {
                long weight = Math.max(1L, seg.duration);
                for (StackSample stack : seg.stacks) {
                    List<String> frames = splitFrames(stack.frames);
                    boolean firstBiz = true;
                    for (String frame : frames) {
                        if (!isBusinessFrame(frame, appPackages)) {
                            continue;
                        }
                        // 最深层命中业务帧给更高权重，同时保留调用链上游业务类（Controller/Service）
                        long frameWeight = firstBiz ? weight : Math.max(1L, weight / 3L);
                        recordBusinessFrame(accMap, frame, frameWeight,
                                routeName + " 业务代码段(" + duration(seg.duration) + ")");
                        firstBiz = false;
                    }
                }
            } else if (!seg.callerBusinessFrame.isEmpty()) {
                recordBusinessFrame(accMap, seg.callerBusinessFrame, Math.max(1L, seg.duration),
                        routeName + " " + seg.kind.label + "发起(" + duration(seg.duration) + ")");
            }
        }
        // 兜底：若全部线程栈均落在子调用期间，仍扫描根请求栈中的业务帧
        for (StackSample stack : sample.root.stacks) {
            for (String frame : splitFrames(stack.frames)) {
                if (isBusinessFrame(frame, appPackages)) {
                    recordBusinessFrame(accMap, frame, Math.max(1L, sample.root.duration / 10L),
                            routeName + " 请求线程栈");
                }
            }
        }
    }

    private static void recordBusinessFrame(
            Map<String, HotTargetAcc> accMap,
            String frame,
            long weightNanos,
            String contextLabel) {
        int paren = frame.indexOf('(');
        String head = paren > 0 ? frame.substring(0, paren).trim() : frame.trim();
        int dot = head.lastIndexOf('.');
        if (dot <= 0 || dot >= head.length() - 1) {
            return;
        }
        String rawClass = head.substring(0, dot);
        String method = head.substring(dot + 1);
        String normalizedClass = OtlpBusinessCodeResolver.normalizeClassName(rawClass);
        if (normalizedClass.isEmpty() || !normalizedClass.contains(".")) {
            return;
        }
        int lineNum = parseFrameLineNumber(frame, paren);
        HotTargetAcc acc = accMap.get(normalizedClass);
        if (acc == null) {
            acc = new HotTargetAcc(normalizedClass);
            accMap.put(normalizedClass, acc);
        }
        acc.weightNanos += weightNanos;
        if (!"<init>".equals(method) && !"<clinit>".equals(method) && !method.isEmpty()) {
            acc.methods.add(method);
        }
        if (lineNum > 0) {
            acc.lines.add(lineNum);
        }
        if (acc.contexts.size() < 4) {
            acc.contexts.add(contextLabel);
        }
    }

    private static int parseFrameLineNumber(String frame, int parenIdx) {
        if (parenIdx < 0) {
            return -1;
        }
        int close = frame.indexOf(')', parenIdx + 1);
        String tail = close > parenIdx ? frame.substring(parenIdx + 1, close) : frame.substring(parenIdx + 1);
        int colon = tail.lastIndexOf(':');
        if (colon < 0 || colon >= tail.length() - 1) {
            return -1;
        }
        try {
            return Integer.parseInt(tail.substring(colon + 1).trim());
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static final class HotTargetAcc {
        final String className;
        final java.util.LinkedHashSet<String> methods = new java.util.LinkedHashSet<String>();
        final java.util.LinkedHashSet<Integer> lines = new java.util.LinkedHashSet<Integer>();
        final java.util.LinkedHashSet<String> contexts = new java.util.LinkedHashSet<String>();
        long weightNanos;

        HotTargetAcc(String className) {
            this.className = className;
        }
    }

    private Step findStep(Candidate candidate, String routeName) {
        if (candidate == null) {
            return null;
        }
        int first = lowerBound(candidate.traceId);
        for (int i = first; i < steps.size() && steps.get(i).traceId.equals(candidate.traceId); i++) {
            Step step = steps.get(i);
            if (candidate.spanId.equals(step.id) && routeName.equals(step.route)) {
                return step;
            }
        }
        return null;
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
        if (typical.cacheCalls > 0 || slow.cacheCalls > 0) {
            comparisonCount(html, "缓存调用数", typical.cacheCalls, slow.cacheCalls);
        }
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

    private void appendTrace(StringBuilder html, String label, RequestSample sample, long scale) {
        Step root = sample.root;
        List<StackSample> uncovered = sample.uncoveredStacks();
        boolean fallbackCoveredStacks = uncovered.isEmpty();
        List<StackSample> stacks = fallbackCoveredStacks ? sample.inRequestStacks() : uncovered;
        List<TimelineSegment> segments = sample.buildTimelineSegments(appPackages);
        html.append("<details class=\"request-trace\"><summary><span class=\"trace-summary-title\">")
                .append(label).append(summaryBadges(sample, stacks)).append("</span><span class=\"trace-summary-duration\">")
                .append(duration(root.duration)).append("</span></summary><div class=\"trace-body\">")
                .append("<div class=\"trace-meta\"><p>Trace ID <code class=\"trace-id\">")
                .append(root.traceId).append("</code><button type=\"button\" class=\"copy-trace\" data-copy=\"")
                .append(root.traceId).append("\">复制</button></p>");
        if (!sample.entryController.isEmpty()) {
            html.append("<p>入口控制器 <code>").append(FormatUtils.escapeHtml(sample.entryController)).append("</code></p>");
        }
        if (sample.longestGap.length() > 0) {
            html.append("<p>最大未覆盖区间 <strong>").append(duration(sample.longestGap.start))
                    .append(" 至 ").append(duration(sample.longestGap.end)).append("</strong>，共 ")
                    .append(duration(sample.longestGap.length())).append("。</p>");
        }
        html.append("</div>");

        // ① 耗时构成总览条：一眼看出业务代码 / 数据库 / 缓存 / 下游各占多少耗时与百分比
        appendTimeBreakdown(html, sample);

        // ② 核心主视图：按请求执行先后顺序串联业务代码段、缓存、SQL、下游调用，明确标出每段耗时与占比
        appendOrderedTimeline(html, sample, segments, scale);

        // ③ 原始调用树瀑布图（默认折叠，供精细查看父子 Span 树形缩进）
        html.append("<details class=\"raw-waterfall\"><summary class=\"raw-waterfall-summary\">")
                .append("<span>原始调用树瀑布图</span><span class=\"raw-waterfall-count\">共 ")
                .append(Math.min(sample.calls.size(), MAX_ROWS_PER_TRACE)).append(" 行</span></summary>")
                .append("<div class=\"raw-waterfall-body\"><div class=\"trace-table\"><table><thead><tr><th>调用 / SQL</th><th>类型</th>")
                .append("<th>开始偏移 (ms)</th><th>耗时 (ms)</th><th>状态</th><th class=\"timeline-column\">")
                .append("<span>0</span><span>").append(duration(scale)).append("</span></th></tr></thead><tbody>");
        html.append("<tr class=\"coverage-summary-row\"><th scope=\"row\" colspan=\"5\">子调用覆盖与未覆盖区间</th><td>");
        html.append("<div class=\"timeline\" aria-hidden=\"true\">");
        appendBar(html, "gap-bar", new Interval(0, root.duration), scale);
        for (int i = 0; i < Math.min(sample.coverage.size(), MAX_ROWS_PER_TRACE); i++) {
            appendBar(html, "observed-bar", sample.coverage.get(i), scale);
        }
        for (StackSample stack : stacks) {
            if (scale > 0) {
                long offset = Math.max(0L, Math.min(root.duration, stack.timestamp - root.start));
                html.append("<span class=\"stack-point\" style=\"left:")
                        .append(String.format(Locale.ROOT, "%.5f", offset * 100.0 / scale))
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
        html.append("</p></div></details>");
        appendStacks(html, root.start, stacks, sample.longestGap.length() > 0, fallbackCoveredStacks, appPackages);
        if (sample.calls.size() == 1) {
            html.append("<p class=\"trace-footnote\">这条请求只采集到入口 Span。入口耗时还无法拆分到 SQL、下游调用或业务方法。</p>");
        } else if (sample.calls.size() > MAX_ROWS_PER_TRACE) {
            html.append("<p class=\"trace-footnote\">瀑布图最多展示 ").append(MAX_ROWS_PER_TRACE).append(" 行。对比统计包含已关联的全部调用。</p>");
        }
        html.append("</div></details>");
    }

    private void appendTimeBreakdown(StringBuilder html, RequestSample sample) {
        if (sample.root.duration <= 0) {
            return;
        }
        TimeBreakdown breakdown = sample.computeBreakdown();
        html.append("<div class=\"breakdown-box\"><div class=\"breakdown-head\">")
                .append("<strong>耗时构成</strong><span class=\"breakdown-total\">总计 ")
                .append(duration(sample.root.duration)).append("</span></div>")
                .append("<div class=\"breakdown-bar\" aria-hidden=\"true\">");
        appendBreakdownSlice(html, "bd-biz", breakdown.bizPct);
        appendBreakdownSlice(html, "bd-db", breakdown.dbPct);
        appendBreakdownSlice(html, "bd-cache", breakdown.cachePct);
        appendBreakdownSlice(html, "bd-downstream", breakdown.downstreamPct);
        appendBreakdownSlice(html, "bd-app", breakdown.appPct);
        html.append("</div><div class=\"breakdown-legend\">");
        appendBreakdownLegend(html, "bd-biz", "未覆盖耗时", breakdown.bizNanos, breakdown.bizPct, 0);
        if (breakdown.dbNanos > 0 || sample.databaseCalls > 0) {
            appendBreakdownLegend(html, "bd-db", "数据库 SQL", breakdown.dbNanos, breakdown.dbPct, sample.databaseCalls);
        }
        if (breakdown.cacheNanos > 0 || sample.cacheCalls > 0) {
            appendBreakdownLegend(html, "bd-cache", "缓存", breakdown.cacheNanos, breakdown.cachePct, sample.cacheCalls);
        }
        if (breakdown.downstreamNanos > 0 || sample.downstreamCalls > 0) {
            appendBreakdownLegend(html, "bd-downstream", "下游调用", breakdown.downstreamNanos, breakdown.downstreamPct, sample.downstreamCalls);
        }
        if (breakdown.appNanos > 0) {
            appendBreakdownLegend(html, "bd-app", "其他应用调用", breakdown.appNanos, breakdown.appPct, 0);
        }
        html.append("</div></div>");
    }

    private static void appendBreakdownSlice(StringBuilder html, String cssClass, double pct) {
        if (pct > 0.05) {
            html.append("<span class=\"").append(cssClass).append("\" style=\"width:")
                    .append(String.format(Locale.ROOT, "%.2f", pct)).append("%\"></span>");
        }
    }

    private static void appendBreakdownLegend(
            StringBuilder html,
            String cssClass,
            String label,
            long nanos,
            double pct,
            int count) {
        html.append("<span class=\"breakdown-item\"><i class=\"").append(cssClass).append("\"></i>")
                .append(label);
        if (count > 0) {
            html.append(" ×").append(count);
        }
        html.append(" <strong>").append(duration(nanos)).append("</strong> (")
                .append(String.format(Locale.ROOT, "%.1f%%", pct)).append(")</span>");
    }

    private void appendOrderedTimeline(
            StringBuilder html,
            RequestSample sample,
            List<TimelineSegment> segments,
            long scale) {
        if (segments.isEmpty()) {
            return;
        }
        html.append("<div class=\"story-section\"><div class=\"story-head\">")
                .append("<h4>按时间顺序的执行剖析</h4>")
                .append("<span class=\"story-sub\">0 ms → ").append(duration(sample.root.duration))
                .append(" · 共 ").append(segments.size()).append(" 段（业务代码、缓存、SQL 与下游按真实执行顺序排列）</span></div>")
                .append("<ol class=\"story-list\">");
        int seq = 0;
        int limit = Math.min(segments.size(), 80);
        for (int i = 0; i < limit; i++) {
            TimelineSegment seg = segments.get(i);
            if (seg.isTrivialGap()) {
                html.append("<li class=\"story-gap-mini\"><span class=\"story-mini-range\">")
                        .append(OtlpSpanLatencies.millis(seg.start)).append(" → ")
                        .append(OtlpSpanLatencies.millis(seg.end)).append(" ms</span>")
                        .append("<span class=\"story-mini-desc\">轻量代码 / 框架衔接 · ")
                        .append(duration(seg.duration))
                        .append(String.format(Locale.ROOT, " (%.1f%%)", seg.percent))
                        .append("</span></li>");
                continue;
            }
            seq++;
            boolean hotspot = seg.isHotspot();
            html.append("<li class=\"story-item story-kind-").append(seg.kind.css)
                    .append(hotspot ? " is-hotspot" : "").append("\">")
                    .append("<div class=\"story-row-top\">")
                    .append("<span class=\"story-seq\">#").append(seq).append("</span>")
                    .append("<span class=\"story-badge story-badge-").append(seg.kind.css).append("\">")
                    .append(seg.kind.label).append("</span>")
                    .append("<span class=\"story-range\">")
                    .append(OtlpSpanLatencies.millis(seg.start)).append(" → ")
                    .append(OtlpSpanLatencies.millis(seg.end)).append(" ms</span>");
            if (hotspot) {
                html.append("<span class=\"story-hot-tag\">主要耗时</span>");
            }
            if (!seg.kind.isGap() && !"—".equals(seg.status) && !seg.status.isEmpty()) {
                boolean err = "错误".equals(seg.status) || seg.status.startsWith("5");
                html.append("<span class=\"story-status").append(err ? " is-err" : "").append("\">")
                        .append(FormatUtils.escapeHtml(seg.status)).append("</span>");
            }
            html.append("<span class=\"story-duration\"><strong>").append(duration(seg.duration))
                    .append("</strong><span class=\"story-pct\">")
                    .append(String.format(Locale.ROOT, "占 %.1f%%", seg.percent))
                    .append("</span></span></div>");

            // 迷你时间轴位置条
            if (scale > 0 && seg.end > seg.start) {
                html.append("<div class=\"story-track\" aria-hidden=\"true\"><span class=\"story-bar story-bar-")
                        .append(seg.kind.css).append("\" style=\"left:")
                        .append(String.format(Locale.ROOT, "%.4f", seg.start * 100.0 / scale))
                        .append("%;width:")
                        .append(String.format(Locale.ROOT, "%.4f", (seg.end - seg.start) * 100.0 / scale))
                        .append("%\"></span></div>");
            }

            html.append("<div class=\"story-content\">");
            if (seg.kind.isGap()) {
                appendBizSegmentBody(html, sample.root.start, seg);
            } else {
                html.append("<p class=\"story-title\">").append(FormatUtils.escapeHtml(seg.title));
                if (!seg.callerBusinessFrame.isEmpty()) {
                    html.append("<span class=\"story-caller\"><span class=\"stack-biz-pill\">发起代码</span><code>")
                            .append(FormatUtils.escapeHtml(shortFrame(seg.callerBusinessFrame)))
                            .append("</code></span>");
                }
                html.append("</p>");
                if (!seg.sql.isEmpty()) {
                    String cmdLabel = seg.kind == SegmentKind.CACHE ? "命令" : "SQL";
                    html.append("<details class=\"sql-fold\"><summary class=\"sql-summary\">")
                            .append(cmdLabel).append(" · <span class=\"sql-preview\">")
                            .append(FormatUtils.escapeHtml(sqlPreview(seg.sql)))
                            .append("</span></summary><code class=\"sql-text\">")
                            .append(FormatUtils.escapeHtml(seg.sql))
                            .append("</code></details>");
                } else if (seg.kind == SegmentKind.DATABASE) {
                    html.append("<small class=\"sql-text\">未采集 SQL 文本</small>");
                }
            }
            html.append("</div></li>");
        }
        html.append("</ol>");
        if (segments.size() > limit) {
            html.append("<p class=\"trace-footnote\">按时间顺序最多展示前 ").append(limit).append(" 段执行步骤。</p>");
        }
        html.append("</div>");
    }

    private void appendBizSegmentBody(StringBuilder html, long requestStart, TimelineSegment seg) {
        if (seg.stacks.isEmpty()) {
            html.append("<p class=\"story-muted\">本段未命中线程栈采样。</p>");
            return;
        }
        html.append("<div class=\"story-biz-meta\">");
        if (!seg.dominantState.isEmpty()) {
            boolean isBlocked = "BLOCKED".equals(seg.dominantState);
            html.append("<span class=\"story-state").append(isBlocked ? " is-bad" : "").append("\">")
                    .append(FormatUtils.escapeHtml(explainThreadState(seg.dominantState)))
                    .append(" (<code>").append(FormatUtils.escapeHtml(seg.dominantState)).append("</code>)</span>");
        }
        html.append("<span class=\"story-sample-count\">命中 ").append(seg.stacks.size()).append(" 次采样</span>");
        html.append("</div>");
        if (!seg.businessPath.isEmpty()) {
            html.append("<div class=\"story-path\"><span class=\"story-path-label\">代码执行路径</span><code class=\"story-path-code\">")
                    .append(FormatUtils.escapeHtml(seg.businessPath)).append("</code></div>");
        } else if (!seg.topFrame.isEmpty()) {
            html.append("<div class=\"story-path\"><span class=\"story-path-label\">当前停留在</span><code class=\"story-path-code\">")
                    .append(FormatUtils.escapeHtml(shortFrame(seg.topFrame))).append("</code></div>");
        }
        if (!seg.topFrame.isEmpty() && !seg.businessPath.isEmpty()
                && !isBusinessFrame(seg.topFrame, appPackages)) {
            html.append("<p class=\"story-block-point\">当前卡点：<code>")
                    .append(FormatUtils.escapeHtml(shortFrame(seg.topFrame))).append("</code></p>");
        }
        // 可折叠的该段原始调用栈明细（支持聚焦业务 / 完整栈）
        List<StackGroup> groups = groupStacks(seg.stacks, requestStart);
        html.append("<details class=\"story-stack-fold\"><summary class=\"story-stack-summary\">")
                .append("展开本段代码调用栈（").append(groups.size()).append(" 组）</summary>")
                .append("<div class=\"stack-section-body\" data-stack-mode=\"biz\">");
        for (StackGroup group : groups) {
            List<String> lines = splitFrames(group.sample.frames);
            boolean hasBiz = false;
            for (String line : lines) {
                if (isBusinessFrame(line, appPackages)) {
                    hasBiz = true;
                    break;
                }
            }
            html.append("<p class=\"story-group-head\">线程 ").append(group.sample.threadId)
                    .append(" · <code>").append(FormatUtils.escapeHtml(group.sample.state)).append("</code> · ")
                    .append(group.count).append(" 次采样（").append(group.offsets).append("）</p>");
            appendStackFrames(html, lines, hasBiz, appPackages);
        }
        html.append("</div></details>");
    }

    private static List<StackGroup> groupStacks(List<StackSample> stacks, long requestStart) {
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
        groups.sort(Comparator.comparingInt((StackGroup g) -> g.count).reversed());
        return groups;
    }

    private static String explainThreadState(String state) {
        if ("BLOCKED".equals(state)) {
            return "锁竞争阻塞";
        }
        if ("RUNNABLE".equals(state)) {
            return "可运行，可能在执行或等待系统资源";
        }
        if ("TIMED_WAITING".equals(state)) {
            return "限时等待/阻塞";
        }
        if ("WAITING".equals(state)) {
            return "线程挂起等待";
        }
        return "未知状态";
    }

    /**
     * 将倒序的 Java 堆栈提炼为从入口到最深层业务方法的正序路径：ClassA.m1:12 → ClassB.m2:88。
     */
    private static String buildOrderedBusinessPath(List<String> lines, List<String> appPackages) {
        if (lines == null || lines.isEmpty()) {
            return "";
        }
        List<String> bizOrdered = new ArrayList<String>();
        for (int i = lines.size() - 1; i >= 0; i--) {
            String frame = lines.get(i);
            if (!isBusinessFrame(frame, appPackages)) {
                continue;
            }
            String readable = readableClassMethodLine(frame);
            if (bizOrdered.isEmpty() || !bizOrdered.get(bizOrdered.size() - 1).equals(readable)) {
                bizOrdered.add(readable);
            }
        }
        if (bizOrdered.isEmpty()) {
            return "";
        }
        int startIdx = Math.max(0, bizOrdered.size() - 4);
        StringJoiner joiner = new StringJoiner(" → ");
        if (startIdx > 0) {
            joiner.add("…");
        }
        for (int i = startIdx; i < bizOrdered.size(); i++) {
            joiner.add(bizOrdered.get(i));
        }
        return joiner.toString();
    }

    private static String readableClassMethodLine(String frame) {
        int paren = frame.indexOf('(');
        String head = paren > 0 ? frame.substring(0, paren) : frame;
        String tail = paren > 0 ? frame.substring(paren + 1, frame.endsWith(")") ? frame.length() - 1 : frame.length()) : "";
        int methodDot = head.lastIndexOf('.');
        int classDot = methodDot > 0 ? head.lastIndexOf('.', methodDot - 1) : -1;
        String simpleClassMethod = classDot >= 0 ? head.substring(classDot + 1) : head;
        int colon = tail.lastIndexOf(':');
        if (colon > 0 && colon < tail.length() - 1) {
            return simpleClassMethod + ":" + tail.substring(colon + 1);
        }
        return simpleClassMethod;
    }

    private static String summaryBadges(RequestSample sample, List<StackSample> stacks) {
        int childCount = Math.max(0, sample.calls.size() - 1);
        if (childCount == 0 && sample.databaseCalls == 0 && sample.cacheCalls == 0 && stacks.isEmpty()) {
            return "";
        }
        StringBuilder badges = new StringBuilder("<span class=\"trace-summary-badges\">");
        if (childCount > 0) {
            badges.append("<span class=\"trace-summary-badge\">子调用 ").append(childCount).append("</span>");
        }
        if (sample.databaseCalls > 0) {
            badges.append("<span class=\"trace-summary-badge\">SQL ").append(sample.databaseCalls).append("</span>");
        }
        if (sample.cacheCalls > 0) {
            badges.append("<span class=\"trace-summary-badge\">缓存 ").append(sample.cacheCalls).append("</span>");
        }
        if (!stacks.isEmpty()) {
            badges.append("<span class=\"trace-summary-badge\">线程栈 ").append(stacks.size()).append("</span>");
        }
        return badges.append("</span>").toString();
    }

    private static void appendStacks(
            StringBuilder html,
            long requestStart,
            List<StackSample> stacks,
            boolean hasGap,
            boolean fallbackCoveredStacks,
            List<String> appPackages) {
        if (!hasGap && stacks.isEmpty()) {
            return;
        }
        if (stacks.isEmpty()) {
            html.append("<p class=\"trace-footnote\">未覆盖区间的请求线程栈：本请求未采到线程栈（可能耗时低于 15ms、非同步线程处理，或被测应用未加载 capy-request-stack.jar）。</p>");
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

        Map<String, Integer> bizHotspots = new HashMap<String, Integer>();
        boolean hasMixedGroups = false;
        for (StackGroup group : groups) {
            List<String> lines = splitFrames(group.sample.frames);
            String topBiz = null;
            boolean hasFw = false;
            for (String line : lines) {
                if (isBusinessFrame(line, appPackages)) {
                    if (topBiz == null) {
                        topBiz = line;
                    }
                } else {
                    hasFw = true;
                }
            }
            group.lines = lines;
            group.topBusinessFrame = topBiz;
            if (topBiz != null && hasFw) {
                hasMixedGroups = true;
            }
            if (topBiz != null) {
                Integer prev = bizHotspots.get(topBiz);
                bizHotspots.put(topBiz, (prev == null ? 0 : prev) + group.count);
            }
        }
        String hotspotFrame = null;
        int hotspotHits = 0;
        for (Map.Entry<String, Integer> entry : bizHotspots.entrySet()) {
            if (entry.getValue() > hotspotHits) {
                hotspotHits = entry.getValue();
                hotspotFrame = entry.getKey();
            }
        }

        String sectionTitle = fallbackCoveredStacks ? "请求线程栈（采自子调用期间）" : "未覆盖区间的请求线程栈";
        html.append("<details class=\"stack-section\"><summary class=\"stack-section-summary\">")
                .append(sectionTitle);
        if (hotspotFrame != null) {
            html.append("<span class=\"stack-biz-hotspot\">业务热点：")
                    .append(FormatUtils.escapeHtml(shortFrame(hotspotFrame))).append("</span>");
        }
        html.append("<span class=\"stack-section-count\">共 ")
                .append(stacks.size()).append(" 个采样点 · ").append(groups.size())
                .append(" 组</span></summary>");
        if (hasMixedGroups) {
            html.append("<div class=\"stack-section-body\" data-stack-mode=\"biz\">")
                    .append("<div class=\"stack-toolbar\"><p class=\"trace-footnote\">共 ")
                    .append(stacks.size()).append(" 个采样点。已高亮业务代码，连续框架与代理帧默认折叠。</p>")
                    .append("<div class=\"segmented-control stack-mode-control\" role=\"group\" aria-label=\"线程栈展示模式\">")
                    .append("<button type=\"button\" data-stack-mode-btn=\"biz\" aria-pressed=\"true\">聚焦业务</button>")
                    .append("<button type=\"button\" data-stack-mode-btn=\"full\" aria-pressed=\"false\">完整栈</button>")
                    .append("</div></div>");
        } else {
            html.append("<div class=\"stack-section-body\"><p class=\"trace-footnote\">共 ")
                    .append(stacks.size()).append(" 个采样点。采样点记录该时刻的线程状态和调用栈。</p>");
        }
        for (StackGroup group : groups) {
            html.append("<details class=\"stack-group\"><summary class=\"stack-meta\">线程 ")
                    .append(group.sample.threadId).append(" · <code>")
                    .append(FormatUtils.escapeHtml(group.sample.state)).append("</code> · ")
                    .append(group.count).append(" 个样本 · ").append(group.offsets);
            if (group.topBusinessFrame != null) {
                html.append("<span class=\"stack-biz-summary\"><span class=\"stack-biz-pill\">业务</span><span class=\"stack-biz-frame\">")
                        .append(FormatUtils.escapeHtml(shortFrame(group.topBusinessFrame)))
                        .append("</span></span>");
            } else {
                String topFrame = group.lines.isEmpty() ? "" : shortFrame(group.lines.get(0));
                if (!topFrame.isEmpty()) {
                    html.append("<span class=\"stack-top-frame\">")
                            .append(FormatUtils.escapeHtml(topFrame)).append("</span>");
                }
            }
            html.append("</summary>");
            appendStackFrames(html, group.lines, group.topBusinessFrame != null, appPackages);
            html.append("</details>");
        }
        html.append("</div></details>");
    }

    private static void appendStackFrames(
            StringBuilder html,
            List<String> lines,
            boolean hasBiz,
            List<String> appPackages) {
        html.append("<pre class=\"stack-trace").append(hasBiz ? " has-biz" : "").append("\"><code>");
        if (!hasBiz) {
            for (String line : lines) {
                html.append("<span class=\"stack-frame\">").append(FormatUtils.escapeHtml(line)).append("\n</span>");
            }
            html.append("</code></pre>");
            return;
        }
        int i = 0;
        while (i < lines.size()) {
            String line = lines.get(i);
            boolean biz = isBusinessFrame(line, appPackages);
            if (biz) {
                html.append("<span class=\"stack-frame is-biz\"><span class=\"frame-tag frame-tag-biz\">业务</span>")
                        .append(FormatUtils.escapeHtml(line)).append("\n</span>");
                i++;
            } else if (i == 0) {
                html.append("<span class=\"stack-frame is-top\"><span class=\"frame-tag frame-tag-top\">栈顶</span>")
                        .append(FormatUtils.escapeHtml(line)).append("\n</span>");
                i++;
            } else {
                int end = i + 1;
                while (end < lines.size() && !isBusinessFrame(lines.get(end), appPackages)) {
                    end++;
                }
                int runLength = end - i;
                html.append("<span class=\"stack-fw-group\"><button type=\"button\" class=\"stack-fw-toggle\" data-fw-toggle>")
                        .append("⋯ 已折叠 ").append(runLength).append(" 帧框架/JDK/代理调用</button><span class=\"stack-fw-lines\">");
                for (int j = i; j < end; j++) {
                    html.append("<span class=\"stack-frame is-fw\">")
                            .append(FormatUtils.escapeHtml(lines.get(j))).append("\n</span>");
                }
                html.append("</span></span>");
                i = end;
            }
        }
        html.append("</code></pre>");
    }

    static boolean isBusinessFrame(String frame, List<String> appPackages) {
        if (frame == null || frame.isEmpty() || isProxyOrSyntheticFrame(frame)) {
            return false;
        }
        if (appPackages != null && !appPackages.isEmpty()) {
            for (String pkg : appPackages) {
                if (frame.startsWith(pkg + ".")) {
                    return true;
                }
            }
            return false;
        }
        for (String prefix : FRAMEWORK_PREFIXES) {
            if (frame.startsWith(prefix)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isProxyOrSyntheticFrame(String frame) {
        return frame.contains("$$EnhancerBy")
                || frame.contains("$$FastClassBy")
                || frame.contains("$$SpringCGLIB$$")
                || frame.contains("$$Proxy")
                || frame.startsWith("com.sun.proxy.")
                || frame.startsWith("jdk.proxy")
                || frame.contains("GeneratedMethodAccessor")
                || frame.contains("MethodAccessorImpl");
    }

    private static List<String> splitFrames(String frames) {
        if (frames == null || frames.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> result = new ArrayList<String>();
        int start = 0;
        int len = frames.length();
        while (start < len) {
            int nl = frames.indexOf('\n', start);
            String line = (nl < 0 ? frames.substring(start) : frames.substring(start, nl)).trim();
            if (!line.isEmpty()) {
                result.add(line);
            }
            if (nl < 0) {
                break;
            }
            start = nl + 1;
        }
        return result;
    }

    private static String shortFrame(String frame) {
        if (frame == null || frame.isEmpty()) {
            return "";
        }
        if (frame.length() <= 72) {
            return frame;
        }
        int paren = frame.indexOf('(');
        String head = paren > 0 ? frame.substring(0, paren) : frame;
        String tail = paren > 0 ? frame.substring(paren) : "";
        int methodDot = head.lastIndexOf('.');
        int classDot = methodDot > 0 ? head.lastIndexOf('.', methodDot - 1) : -1;
        if (classDot > 0) {
            String pkg = head.substring(0, classDot);
            String[] parts = pkg.split("\\.");
            StringBuilder compactPkg = new StringBuilder();
            for (String part : parts) {
                if (!part.isEmpty()) {
                    compactPkg.append(part.charAt(0)).append('.');
                }
            }
            String candidate = compactPkg + head.substring(classDot + 1) + tail;
            if (candidate.length() <= 72) {
                return candidate;
            }
            return candidate.substring(0, 72) + "…";
        }
        return frame.substring(0, 72) + "…";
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
            html.append("<details class=\"sql-fold\"><summary class=\"sql-summary\">SQL · <span class=\"sql-preview\">")
                    .append(FormatUtils.escapeHtml(sqlPreview(step.sql)))
                    .append("</span></summary><code class=\"sql-text\">")
                    .append(FormatUtils.escapeHtml(step.sql))
                    .append("</code></details>");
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

    private static String sqlPreview(String sql) {
        String compact = sql.replaceAll("\\s+", " ").trim();
        return compact.length() > 64 ? compact.substring(0, 64) + "…" : compact;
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
        private int cacheCalls;
        private int downstreamCalls;
        private long firstDatabaseStart = Long.MAX_VALUE;
        private String entryController = "";

        private RequestSample(Step root, List<TraceCall> calls) {
            this.root = root;
            this.calls = calls;
            List<Interval> intervals = new ArrayList<Interval>();
            for (int i = 1; i < calls.size(); i++) {
                Step step = calls.get(i).step;
                if (step.isFrameworkWrapper()) {
                    if (entryController.isEmpty() && !step.name.isEmpty()) {
                        entryController = step.name;
                    }
                } else {
                    Interval interval = Interval.withinRequest(step, root);
                    if (interval.length() > 0) {
                        intervals.add(interval);
                    }
                }
                if ("数据库".equals(step.type)) {
                    databaseCalls++;
                    firstDatabaseStart = Math.min(firstDatabaseStart, step.start);
                } else if ("缓存".equals(step.type)) {
                    cacheCalls++;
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
                long rawOffset = stack.timestamp - root.start;
                if (rawOffset >= -1_000_000L && rawOffset <= root.duration + 1_000_000L) {
                    long offset = Math.max(0L, Math.min(root.duration, rawOffset));
                    if (!coveredAt(offset)) {
                        result.add(stack);
                    }
                }
            }
            result.sort(Comparator.comparingLong(stack -> stack.timestamp));
            return result;
        }

        private List<StackSample> inRequestStacks() {
            List<StackSample> result = new ArrayList<StackSample>();
            for (StackSample stack : root.stacks) {
                long rawOffset = stack.timestamp - root.start;
                if (rawOffset >= -1_000_000L && rawOffset <= root.duration + 1_000_000L) {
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

        private TimeBreakdown computeBreakdown() {
            long total = Math.max(1L, root.duration);
            long bizNanos = Math.max(0L, root.duration - covered);
            long rawDb = unionDuration("数据库");
            long rawCache = unionDuration("缓存");
            long rawDown = unionDuration("下游调用");
            long rawApp = unionDuration("应用调用");
            long rawSum = rawDb + rawCache + rawDown + rawApp;
            long dbNanos = 0L;
            long cacheNanos = 0L;
            long downNanos = 0L;
            long appNanos = 0L;
            if (rawSum > 0 && covered > 0) {
                double factor = (double) covered / (double) rawSum;
                dbNanos = Math.round(rawDb * factor);
                cacheNanos = Math.round(rawCache * factor);
                downNanos = Math.round(rawDown * factor);
                appNanos = Math.max(0L, covered - dbNanos - cacheNanos - downNanos);
            }
            return new TimeBreakdown(
                    bizNanos, bizNanos * 100.0 / total,
                    dbNanos, dbNanos * 100.0 / total,
                    cacheNanos, cacheNanos * 100.0 / total,
                    downNanos, downNanos * 100.0 / total,
                    appNanos, appNanos * 100.0 / total);
        }

        private long unionDuration(String stepType) {
            List<Interval> list = new ArrayList<Interval>();
            for (int i = 1; i < calls.size(); i++) {
                Step step = calls.get(i).step;
                if (!step.isFrameworkWrapper() && stepType.equals(step.type)) {
                    Interval interval = Interval.withinRequest(step, root);
                    if (interval.length() > 0) {
                        list.add(interval);
                    }
                }
            }
            if (list.isEmpty()) {
                return 0L;
            }
            list.sort(Comparator.comparingLong(interval -> interval.start));
            long sum = 0L;
            long curStart = list.get(0).start;
            long curEnd = list.get(0).end;
            for (int i = 1; i < list.size(); i++) {
                Interval next = list.get(i);
                if (next.start <= curEnd) {
                    curEnd = Math.max(curEnd, next.end);
                } else {
                    sum += curEnd - curStart;
                    curStart = next.start;
                    curEnd = next.end;
                }
            }
            sum += curEnd - curStart;
            return sum;
        }

        private List<TimelineSegment> buildTimelineSegments(List<String> appPackages) {
            List<TimelineSegment> segments = new ArrayList<TimelineSegment>();
            long total = Math.max(1L, root.duration);
            List<StackSample> allInReq = inRequestStacks();

            // 1) 未覆盖区间 -> 业务代码段（自动关联该时间段内的代码调用栈）
            long prevEnd = 0L;
            for (Interval cov : coverage) {
                if (cov.start > prevEnd) {
                    segments.add(buildBizSegment(prevEnd, cov.start, total, allInReq, appPackages));
                }
                prevEnd = cov.end;
            }
            if (root.duration > prevEnd) {
                segments.add(buildBizSegment(prevEnd, root.duration, total, allInReq, appPackages));
            }

            // 2) 非框架包装的有效子调用 -> 缓存 / 数据库 / 下游调用 / 应用调用
            for (int i = 1; i < calls.size(); i++) {
                Step step = calls.get(i).step;
                if (step.isFrameworkWrapper()) {
                    continue;
                }
                Interval interval = Interval.withinRequest(step, root);
                SegmentKind kind = SegmentKind.fromStepType(step.type);
                String callerBiz = "";
                if (kind == SegmentKind.DATABASE || kind == SegmentKind.CACHE || kind == SegmentKind.DOWNSTREAM) {
                    callerBiz = findCallerBusinessFrame(interval.start, interval.end, allInReq, appPackages);
                }
                double pct = interval.length() * 100.0 / total;
                segments.add(new TimelineSegment(
                        kind, interval.start, interval.end, step.duration, pct,
                        step.name, step.sql, step.status, callerBiz,
                        Collections.<StackSample>emptyList(), "", "", ""));
            }

            segments.sort(Comparator.comparingLong((TimelineSegment s) -> s.start)
                    .thenComparingLong(s -> s.end)
                    .thenComparingInt(s -> s.kind.ordinal()));
            return segments;
        }

        private TimelineSegment buildBizSegment(
                long start,
                long end,
                long total,
                List<StackSample> allInReq,
                List<String> appPackages) {
            List<StackSample> matched = new ArrayList<StackSample>();
            for (StackSample stack : allInReq) {
                long offset = Math.max(0L, Math.min(root.duration, stack.timestamp - root.start));
                if (offset >= start && offset <= end) {
                    matched.add(stack);
                }
            }
            String dominantState = "";
            String businessPath = "";
            String topFrame = "";
            if (!matched.isEmpty()) {
                List<StackGroup> groups = groupStacks(matched, root.start);
                StackGroup primary = groups.get(0);
                dominantState = primary.sample.state;
                List<String> primaryLines = splitFrames(primary.sample.frames);
                if (!primaryLines.isEmpty()) {
                    topFrame = primaryLines.get(0);
                }
                businessPath = buildOrderedBusinessPath(primaryLines, appPackages);
            }
            long dur = end - start;
            double pct = dur * 100.0 / total;
            return new TimelineSegment(
                    matched.isEmpty() ? SegmentKind.UNOBSERVED : SegmentKind.BIZ_CODE, start, end, dur, pct,
                    "未覆盖区间", "", "—", "",
                    matched, dominantState, businessPath, topFrame);
        }

        private String findCallerBusinessFrame(
                long start,
                long end,
                List<StackSample> allInReq,
                List<String> appPackages) {
            for (StackSample stack : allInReq) {
                long offset = Math.max(0L, Math.min(root.duration, stack.timestamp - root.start));
                if (offset >= start && offset <= end) {
                    List<String> lines = splitFrames(stack.frames);
                    for (String line : lines) {
                        if (isBusinessFrame(line, appPackages)) {
                            return line;
                        }
                    }
                }
            }
            return "";
        }
    }

    private enum SegmentKind {
        BIZ_CODE("线程栈采样", "biz"),
        UNOBSERVED("未覆盖区间", "biz"),
        CACHE("缓存", "cache"),
        DATABASE("数据库", "db"),
        DOWNSTREAM("下游调用", "downstream"),
        APP_CALL("应用调用", "app");

        private final String label;
        private final String css;

        SegmentKind(String label, String css) {
            this.label = label;
            this.css = css;
        }

        private boolean isGap() {
            return this == BIZ_CODE || this == UNOBSERVED;
        }

        private static SegmentKind fromStepType(String stepType) {
            if ("缓存".equals(stepType)) {
                return CACHE;
            }
            if ("数据库".equals(stepType)) {
                return DATABASE;
            }
            if ("下游调用".equals(stepType)) {
                return DOWNSTREAM;
            }
            return APP_CALL;
        }
    }

    private static final class TimelineSegment {
        private final SegmentKind kind;
        private final long start;
        private final long end;
        private final long duration;
        private final double percent;
        private final String title;
        private final String sql;
        private final String status;
        private final String callerBusinessFrame;
        private final List<StackSample> stacks;
        private final String dominantState;
        private final String businessPath;
        private final String topFrame;

        private TimelineSegment(
                SegmentKind kind,
                long start,
                long end,
                long duration,
                double percent,
                String title,
                String sql,
                String status,
                String callerBusinessFrame,
                List<StackSample> stacks,
                String dominantState,
                String businessPath,
                String topFrame) {
            this.kind = kind;
            this.start = start;
            this.end = end;
            this.duration = duration;
            this.percent = percent;
            this.title = title;
            this.sql = sql;
            this.status = status;
            this.callerBusinessFrame = callerBusinessFrame;
            this.stacks = stacks;
            this.dominantState = dominantState;
            this.businessPath = businessPath;
            this.topFrame = topFrame;
        }

        private boolean isTrivialGap() {
            return kind == SegmentKind.UNOBSERVED && duration < 5_000_000L && percent < 5.0;
        }

        private boolean isHotspot() {
            return !isTrivialGap() && duration >= 10_000_000L && percent >= 25.0;
        }
    }

    private static final class TimeBreakdown {
        private final long bizNanos;
        private final double bizPct;
        private final long dbNanos;
        private final double dbPct;
        private final long cacheNanos;
        private final double cachePct;
        private final long downstreamNanos;
        private final double downstreamPct;
        private final long appNanos;
        private final double appPct;

        private TimeBreakdown(
                long bizNanos, double bizPct,
                long dbNanos, double dbPct,
                long cacheNanos, double cachePct,
                long downstreamNanos, double downstreamPct,
                long appNanos, double appPct) {
            this.bizNanos = bizNanos;
            this.bizPct = bizPct;
            this.dbNanos = dbNanos;
            this.dbPct = dbPct;
            this.cacheNanos = cacheNanos;
            this.cachePct = cachePct;
            this.downstreamNanos = downstreamNanos;
            this.downstreamPct = downstreamPct;
            this.appNanos = appNanos;
            this.appPct = appPct;
        }
    }

    private static final class StackGroup {
        private final StackSample sample;
        private final StringJoiner offsets = new StringJoiner("、");
        private int count;
        private List<String> lines = Collections.emptyList();
        private String topBusinessFrame;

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
        private final String scopeName;
        private final String name;
        private final String type;
        private final String sql;
        private final String status;
        private final long start;
        private final long duration;
        private final List<StackSample> stacks;

        private Step(Span span, String service, String scopeName) {
            traceId = hex(span.getTraceId());
            id = hex(span.getSpanId());
            parentId = hex(span.getParentSpanId());
            this.scopeName = scopeName == null ? "" : scopeName;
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
                type = isCacheSystem(database) ? "缓存" : "数据库";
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

        private static boolean isCacheSystem(String database) {
            if (database == null || database.isEmpty()) {
                return false;
            }
            String lower = database.toLowerCase(Locale.ROOT);
            return "redis".equals(lower)
                    || "memcached".equals(lower)
                    || "ehcache".equals(lower)
                    || "caffeine".equals(lower)
                    || "hazelcast".equals(lower)
                    || "ignite".equals(lower);
        }

        private boolean isFrameworkWrapper() {
            if (!"应用调用".equals(type) || scopeName.isEmpty()) {
                return false;
            }
            for (String prefix : WRAPPER_SCOPE_PREFIXES) {
                if (scopeName.startsWith(prefix)) {
                    return true;
                }
            }
            return false;
        }
    }

    private static final class Candidate {
        private final String traceId;
        private final String spanId;
        private final long duration;

        private Candidate(String traceId, String spanId, long duration) {
            this.traceId = traceId;
            this.spanId = spanId;
            this.duration = duration;
        }
    }

    private static final class RouteCandidates {
        private long count;
        private Candidate slowest;
        private final List<Candidate> reservoir = new ArrayList<Candidate>();

        private void offer(Candidate candidate, Random random) {
            count++;
            if (slowest == null || candidate.duration > slowest.duration) {
                slowest = candidate;
            }
            if (reservoir.size() < CANDIDATE_RESERVOIR) {
                reservoir.add(candidate);
            } else {
                long index = (random.nextLong() & Long.MAX_VALUE) % count;
                if (index < CANDIDATE_RESERVOIR) {
                    reservoir.set((int) index, candidate);
                }
            }
        }
    }

    private static final class SelectedPair {
        private final Candidate typical;
        private final Candidate slowest;
        private final long count;

        private SelectedPair(Candidate typical, Candidate slowest, long count) {
            this.typical = typical;
            this.slowest = slowest;
            this.count = count;
        }
    }
}
