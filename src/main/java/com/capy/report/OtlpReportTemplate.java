package com.capy.report;

import com.capy.otlp.OtlpSpanLatencies;
import com.capy.util.FormatUtils;

/**
 * Capy 遥测分析单文件离线 HTML 模板与样式脚本生成器。
 */
final class OtlpReportTemplate {

    private OtlpReportTemplate() {
    }

    static void appendDocumentStart(StringBuilder html) {
        appendDocumentStart(html, false);
    }

    static void appendDocumentStart(StringBuilder html, boolean poolFirst) {
        html.append("<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
                .append("<title>Capy 遥测分析</title>")
                .append("<style>");
        appendCss(html);
        html.append("</style></head><body id=\"top\">");
        appendTopbar(html, poolFirst);
    }

    static void appendOverview(
            StringBuilder html,
            String generatedAt,
            int batchCount,
            boolean limited,
            int maxSamples,
            int routeCount,
            int totalRouteSamples,
            long maxRouteP95Nanos,
            int metricCount,
            int poolCount,
            int executorCount,
            int connectionCount,
            int pressurePoolCount) {
        boolean poolOnly = routeCount == 0 && totalRouteSamples == 0 && poolCount > 0;
        html.append("<main class=\"report-shell\">")
                .append("<header class=\"masthead\">")
                .append("<h1>Capy 遥测分析报告</h1>")
                .append("<p class=\"masthead-meta\">生成时间 <span>").append(FormatUtils.escapeHtml(generatedAt))
                .append("</span> · 已读取 <span>").append(batchCount).append("</span> 个采集批次</p>");
        if (poolOnly) {
            html.append("<p class=\"masthead-note\">当前采集以池级与运行指标为主，未包含 HTTP 服务端 Span。</p>");
        } else {
            html.append("<p class=\"masthead-note\">耗时按已采集的 Span 计算。样本数受 Agent 的 Trace 采样配置影响。</p>");
        }
        if (limited) {
            html.append("<p class=\"masthead-note\">报告对接口和操作各保留最多 ").append(maxSamples).append(" 个样本。</p>");
        }
        String maxP95Text = maxRouteP95Nanos > 0 ? OtlpSpanLatencies.millis(maxRouteP95Nanos) + " ms" : "—";
        html.append("<dl class=\"overview-strip\">");
        if (poolOnly) {
            appendOverviewItem(html, "监控池数", Integer.toString(poolCount), null);
            appendOverviewItem(html, "高压 / 等待池", Integer.toString(pressurePoolCount),
                    pressurePoolCount > 0 ? "overview-value-alert" : null);
            appendOverviewItem(html, "线程池 / 连接池", executorCount + " / " + connectionCount, null);
            appendOverviewItem(html, "已采集指标数", Integer.toString(metricCount), null);
        } else if (poolCount > 0) {
            appendOverviewItem(html, "HTTP 接口数", Integer.toString(routeCount), null);
            appendOverviewItem(html, "最高 P95 耗时", maxP95Text, null);
            String poolSummaryValue = pressurePoolCount > 0
                    ? poolCount + " / <span class=\"overview-value-alert\">" + pressurePoolCount + "</span>"
                    : Integer.toString(poolCount);
            appendOverviewItem(html, "监控池 / 高压", poolSummaryValue, null);
            appendOverviewItem(html, "已采集指标数", Integer.toString(metricCount), null);
        } else {
            appendOverviewItem(html, "HTTP 接口数", Integer.toString(routeCount), null);
            appendOverviewItem(html, "采集总样本", Integer.toString(totalRouteSamples), null);
            appendOverviewItem(html, "最高 P95 耗时", maxP95Text, null);
            appendOverviewItem(html, "已采集指标数", Integer.toString(metricCount), null);
        }
        html.append("</dl>")
                .append("</header>");
    }

    private static void appendOverviewItem(StringBuilder html, String label, String valueHtml, String ddClass) {
        html.append("<div class=\"overview-item\"><dt>").append(label).append("</dt><dd");
        if (ddClass != null && !ddClass.isEmpty()) {
            html.append(" class=\"").append(ddClass).append("\"");
        }
        html.append(">").append(valueHtml).append("</dd></div>");
    }

    static void appendDocumentEnd(StringBuilder html) {
        html.append("<footer class=\"report-footer\">由 Capy 离线遥测分析生成器构建</footer>")
                .append("</main><script>");
        appendScript(html);
        html.append("</script></body></html>");
    }

    private static void appendTopbar(StringBuilder html, boolean poolFirst) {
        html.append("<header class=\"topbar\" id=\"topbar\">")
                .append("<div class=\"topbar-inner\">")
                .append("<a class=\"brand\" href=\"#top\" aria-label=\"Capy 遥测分析首页\">")
                .append("<svg class=\"brand-mark\" viewBox=\"0 0 64 60\" width=\"30\" height=\"28\" aria-hidden=\"true\">")
                .append("<circle cx=\"30\" cy=\"11\" r=\"6.5\" fill=\"#D97706\"/>")
                .append("<path d=\"M30 4.5 C32 1.5, 36.5 1.5, 38 4 C35.5 6, 32 6, 30 4.5 Z\" fill=\"#0F766E\"/>")
                .append("<path d=\"M18 22 C16 14, 23 13, 25 19 Z\" fill=\"#0F766E\"/>")
                .append("<path d=\"M10 46 C10 27, 17 18, 32 18 L43 18 C52 18, 56 23, 56 32 C56 41, 50 47, 40 47 L28 47 L28 57 L10 57 Z\" fill=\"#0F766E\"/>")
                .append("<rect x=\"27\" y=\"27\" width=\"8\" height=\"2.6\" rx=\"1.3\" fill=\"#F7F9FB\"/>")
                .append("<circle cx=\"50\" cy=\"27.5\" r=\"2.2\" fill=\"#F7F9FB\"/>")
                .append("<path d=\"M47 36 Q51 39 54 36\" fill=\"none\" stroke=\"#F7F9FB\" stroke-width=\"2.2\" stroke-linecap=\"round\"/>")
                .append("</svg>")
                .append("<span class=\"brand-wordmark\">CAPY</span>")
                .append("</a>")
                .append("<nav class=\"topbar-nav\" aria-label=\"报告章节导航\">");
        if (poolFirst) {
            html.append("<a href=\"#pools\">池级监控</a>")
                    .append("<a href=\"#metrics\">指标</a>")
                    .append("<a href=\"#endpoints\">接口耗时</a>")
                    .append("<a href=\"#traces\">调用链</a>")
                    .append("<a href=\"#operations\">操作耗时</a>");
        } else {
            html.append("<a href=\"#endpoints\">接口耗时</a>")
                    .append("<a href=\"#traces\">调用链</a>")
                    .append("<a href=\"#operations\">操作耗时</a>")
                    .append("<a href=\"#pools\">池级监控</a>")
                    .append("<a href=\"#metrics\">指标</a>");
        }
        html.append("</nav>")
                .append("</div></header>");
    }

    static void appendCss(StringBuilder html) {
        html.append(":root{")
                .append("--bg-page:#F7F9FB;--bg-surface:#FFFFFF;--bg-subtle:#EFF4F7;--bg-code:#F3F6F9;")
                .append("--border:#D9E2EC;--border-subtle:#E8EEF4;")
                .append("--text-primary:#102030;--text-secondary:#334E68;--text-muted:#52677C;")
                .append("--accent:#0F766E;--accent-hover:#0B5D57;--accent-soft:#EBF7F5;")
                .append("--bar-request:#334E68;--bar-observed:#0F766E;--bar-gap:#E5A00D;")
                .append("--status-bad:#B91C1C;--status-bad-bg:#FEF2F2;")
                .append("--status-warn:#9A5B00;--status-warn-bg:#FFFBEB;")
                .append("--status-good:#0F766E;--status-good-bg:#ECFDF5;")
                .append("--font-sans:'Inter','PingFang SC','Hiragino Sans GB','Microsoft YaHei',-apple-system,BlinkMacSystemFont,'Segoe UI',sans-serif;")
                .append("--font-mono:'JetBrains Mono','SFMono-Regular',ui-monospace,Menlo,Consolas,monospace;")
                .append("--text-heading:1.375rem;--text-body:0.9375rem;--text-sm:0.8125rem;")
                .append("--ease:cubic-bezier(0.22,1,0.36,1);")
                .append("}")
                .append("*,*::before,*::after{box-sizing:border-box}")
                .append("html{scroll-behavior:smooth;scroll-padding-top:4.5rem}")
                .append("body{margin:0;background:var(--bg-page);color:var(--text-primary);font-family:var(--font-sans);font-size:var(--text-body);line-height:1.6;-webkit-font-smoothing:antialiased}")
                .append("code{font-family:var(--font-mono);font-size:var(--text-sm)}")
                .append(".sr-only{position:absolute;width:1px;height:1px;padding:0;margin:-1px;overflow:hidden;clip:rect(0,0,0,0);white-space:nowrap;border:0}")
                .append(".topbar{position:sticky;top:0;z-index:20;background:rgba(247,249,251,0.88);backdrop-filter:blur(10px);border-bottom:1px solid transparent;transition:border-color 180ms var(--ease),background-color 180ms var(--ease),box-shadow 180ms var(--ease)}")
                .append(".topbar.is-scrolled{background:rgba(255,255,255,0.95);border-bottom-color:var(--border);box-shadow:0 1px 10px rgba(16,32,48,0.05)}")
                .append(".topbar-inner{max-width:74rem;margin:0 auto;padding:0.75rem 1.5rem;display:flex;align-items:center;justify-content:space-between;gap:1.5rem}")
                .append(".brand{display:inline-flex;align-items:center;gap:0.55rem;text-decoration:none;color:var(--text-primary);flex-shrink:0}")
                .append(".brand-mark{display:block;flex-shrink:0}")
                .append(".brand-wordmark{font-size:1.125rem;font-weight:800;letter-spacing:0.16em;line-height:1;color:var(--text-primary)}")
                .append(".topbar-nav{display:flex;align-items:center;gap:0.25rem;overflow-x:auto;scrollbar-width:none}")
                .append(".topbar-nav::-webkit-scrollbar{display:none}")
                .append(".topbar-nav a{color:var(--text-secondary);text-decoration:none;font-size:var(--text-sm);font-weight:500;padding:0.35rem 0.7rem;border-radius:0.375rem;white-space:nowrap;transition:color 160ms var(--ease),background-color 160ms var(--ease)}")
                .append(".topbar-nav a:hover,.topbar-nav a:focus-visible{color:var(--accent);background:var(--accent-soft);outline:none}")
                .append(".report-shell{max-width:74rem;margin:0 auto;padding:1.75rem 1.5rem 4rem}")
                .append(".masthead{padding-bottom:1.5rem}")
                .append(".masthead h1{margin:0 0 0.5rem;font-size:clamp(1.875rem,3vw,2.375rem);font-weight:700;letter-spacing:-0.03em;line-height:1.15;color:var(--text-primary)}")
                .append(".masthead-meta{margin:0 0 0.35rem;font-size:var(--text-body);color:var(--text-secondary);font-variant-numeric:tabular-nums}")
                .append(".masthead-note{margin:0.25rem 0 0;max-width:65ch;font-size:var(--text-sm);color:var(--text-muted)}")
                .append(".overview-strip{margin:1.35rem 0 0;padding:0;display:grid;grid-template-columns:repeat(4,minmax(0,1fr));background:var(--bg-surface);border-top:1px solid var(--border);border-bottom:1px solid var(--border)}")
                .append(".overview-item{padding:1rem 1.15rem;border-right:1px solid var(--border-subtle)}")
                .append(".overview-item:last-child{border-right:none}")
                .append(".overview-item dt{margin:0;font-size:var(--text-sm);font-weight:500;color:var(--text-muted)}")
                .append(".overview-item dd{margin:0.2rem 0 0;font-size:var(--text-heading);font-weight:700;line-height:1.2;letter-spacing:-0.02em;color:var(--text-primary);font-variant-numeric:tabular-nums}")
                .append(".overview-value-alert{color:var(--status-bad)}")
                .append(".report-section{padding-top:2.25rem;margin-top:0.5rem;border-top:1px solid var(--border-subtle)}")
                .append(".report-section:first-of-type{border-top:none;padding-top:1.25rem}")
                .append(".report-section-empty{padding-top:1.15rem;margin-top:0.25rem}")
                .append(".report-section-empty h2{font-size:var(--text-body);font-weight:600;color:var(--text-secondary);margin:0 0 0.25rem}")
                .append(".section-head{display:flex;align-items:center;justify-content:space-between;gap:1rem;flex-wrap:wrap;margin-bottom:0.85rem}")
                .append(".report-section h2{margin:0 0 0.85rem;font-size:var(--text-heading);font-weight:650;letter-spacing:-0.02em;line-height:1.3;color:var(--text-primary)}")
                .append(".section-head h2{margin:0}")
                .append(".section-desc{margin:0 0 1.25rem;max-width:65ch;font-size:var(--text-body);color:var(--text-secondary)}")
                .append(".empty-state{margin:0.5rem 0;font-size:var(--text-body);color:var(--text-muted)}")
                .append(".table-wrap{background:var(--bg-surface);border:1px solid var(--border);border-radius:0.5rem;overflow-x:auto}")
                .append("table{border-collapse:collapse;width:100%;font-size:var(--text-body);font-variant-numeric:tabular-nums}")
                .append("caption{caption-side:top;padding:0.75rem 1rem 0.5rem;text-align:left;font-size:var(--text-sm);color:var(--text-muted);background:var(--bg-surface);border-bottom:1px solid var(--border-subtle)}")
                .append("thead th{padding:0.65rem 1rem;text-align:left;font-size:var(--text-sm);font-weight:600;color:var(--text-secondary);background:var(--bg-subtle);border-bottom:1px solid var(--border);white-space:nowrap}")
                .append("tbody td,tbody th{padding:0.7rem 1rem;text-align:left;border-bottom:1px solid var(--border-subtle);vertical-align:top}")
                .append("tbody tr:last-child td,tbody tr:last-child th{border-bottom:none}")
                .append(".latency-table{min-width:40rem}")
                .append(".latency-table tbody tr{transition:background-color 140ms var(--ease)}")
                .append(".latency-table tbody tr:hover{background:#F9FBFD}")
                .append(".latency-table td:first-child{min-width:14rem;font-weight:500;color:var(--text-primary);overflow-wrap:break-word}")
                .append(".latency-table th:nth-child(2),.latency-table td:nth-child(2),")
                .append(".latency-table th:nth-child(3),.latency-table td:nth-child(3),")
                .append(".latency-table th:nth-child(4),.latency-table td:nth-child(4),")
                .append(".latency-table th:nth-child(5),.latency-table td:nth-child(5){text-align:right;white-space:nowrap}")
                .append(".latency-table td:nth-child(4){font-weight:600;color:var(--text-primary)}")
                .append(".latency-dist-col{min-width:9rem;width:18%}")
                .append(".latency-track{position:relative;height:0.5rem;margin-top:0.45rem;border-radius:999px;background:var(--bg-subtle);overflow:hidden}")
                .append(".latency-bar{display:block;height:100%;border-radius:999px;background:var(--accent);min-width:3px}")
                .append(".segmented-control{display:inline-flex;padding:0.2rem;background:var(--bg-subtle);border:1px solid var(--border);border-radius:0.45rem;gap:0.15rem}")
                .append(".segmented-control button{appearance:none;border:0;background:transparent;color:var(--text-secondary);font-family:var(--font-sans);font-size:var(--text-sm);font-weight:500;padding:0.3rem 0.75rem;border-radius:0.32rem;cursor:pointer;transition:background-color 160ms var(--ease),color 160ms var(--ease),box-shadow 160ms var(--ease)}")
                .append(".segmented-control button[aria-pressed='true']{background:var(--bg-surface);color:var(--text-primary);font-weight:600;box-shadow:0 1px 2px rgba(16,32,48,0.08)}")
                .append(".segmented-control button:hover:not([aria-pressed='true']){color:var(--text-primary)}")
                .append(".route-group{margin:1.75rem 0 2.25rem;padding-top:1.5rem;border-top:1px solid var(--border-subtle)}")
                .append(".route-group:first-of-type{margin-top:0.75rem;padding-top:0;border-top:none}")
                .append(".route-group h3{margin:0 0 0.9rem;padding-left:0.75rem;border-left:3px solid var(--accent);font-size:var(--text-body);font-weight:650;color:var(--text-primary);overflow-wrap:anywhere}")
                .append(".trace-comparison{background:var(--bg-surface);border:1px solid var(--border);border-radius:0.5rem;overflow-x:auto;margin-bottom:1rem}")
                .append(".trace-comparison table{min-width:28rem}")
                .append(".trace-comparison th:nth-child(n+2),.trace-comparison td:nth-child(n+2){text-align:right;white-space:nowrap}")
                .append(".trace-comparison tbody th{font-weight:500;color:var(--text-secondary)}")
                .append(".trace-comparison tr.cmp-up td:last-child{color:var(--status-bad);font-weight:600}")
                .append(".trace-comparison tr.cmp-down td:last-child{color:var(--status-good);font-weight:600}")
                .append(".trace-comparison tr.cmp-flat td:last-child{color:var(--text-muted)}")
                .append(".request-trace{margin:0.85rem 0;background:var(--bg-surface);border:1px solid var(--border);border-radius:0.5rem;overflow:hidden}")
                .append(".request-trace summary{list-style:none;display:flex;align-items:center;justify-content:space-between;gap:0.75rem;padding:0.8rem 1rem;cursor:pointer;font-weight:600;font-size:var(--text-body);color:var(--text-primary);background:var(--bg-surface);transition:background-color 160ms var(--ease)}")
                .append(".request-trace summary::-webkit-details-marker{display:none}")
                .append(".request-trace summary:hover{background:#F9FBFD}")
                .append(".request-trace[open] summary{border-bottom:1px solid var(--border-subtle);background:#FAFBFD}")
                .append(".trace-summary-title{display:inline-flex;align-items:center;gap:0.5rem}")
                .append(".trace-summary-title::before{content:'';display:inline-block;width:0.45rem;height:0.45rem;border-right:2px solid var(--text-muted);border-bottom:2px solid var(--text-muted);transform:rotate(-45deg);transition:transform 180ms var(--ease);margin-right:0.15rem}")
                .append(".request-trace[open] .trace-summary-title::before{transform:rotate(45deg) translateY(-1px)}")
                .append(".trace-summary-duration{font-variant-numeric:tabular-nums;color:var(--accent);font-weight:650}")
                .append(".trace-body{padding:0.9rem 1rem 1rem}")
                .append(".trace-meta{display:flex;flex-wrap:wrap;align-items:center;gap:0.65rem 1.5rem;margin-bottom:0.85rem;font-size:var(--text-sm);color:var(--text-secondary)}")
                .append(".trace-meta p{margin:0}")
                .append(".trace-id{background:var(--bg-code);border:1px solid var(--border-subtle);padding:0.12rem 0.42rem;border-radius:0.25rem;color:var(--text-primary);word-break:break-all}")
                .append(".copy-trace{appearance:none;border:1px solid var(--border);background:var(--bg-surface);color:var(--text-secondary);font-family:var(--font-sans);font-size:var(--text-sm);padding:0.12rem 0.5rem;border-radius:0.25rem;cursor:pointer;margin-left:0.35rem;transition:border-color 160ms var(--ease),color 160ms var(--ease),background-color 160ms var(--ease)}")
                .append(".copy-trace:hover{border-color:var(--accent);color:var(--accent);background:var(--accent-soft)}")
                .append(".copy-trace.is-copied{border-color:var(--accent);color:var(--accent);background:var(--accent-soft)}")
                .append(".trace-table{overflow-x:auto;border:1px solid var(--border-subtle);border-radius:0.4rem}")
                .append(".trace-table table{min-width:52rem}")
                .append(".trace-table th:first-child,.trace-table td:first-child{min-width:17rem;overflow-wrap:anywhere}")
                .append(".trace-table th:nth-child(2),.trace-table td:nth-child(2){white-space:nowrap}")
                .append(".trace-table th:nth-child(3),.trace-table td:nth-child(3),")
                .append(".trace-table th:nth-child(4),.trace-table td:nth-child(4){text-align:right;white-space:nowrap}")
                .append(".trace-table th:nth-child(5),.trace-table td:nth-child(5){text-align:center;white-space:nowrap}")
                .append(".coverage-summary-row{background:#FAFBFD}")
                .append(".coverage-summary-row th{font-size:var(--text-sm);font-weight:600;color:var(--text-secondary)}")
                .append(".step-db td:nth-child(2){color:var(--accent);font-weight:500}")
                .append(".step-downstream td:nth-child(2){color:var(--text-secondary);font-weight:500}")
                .append(".step-error{background:var(--status-bad-bg)}")
                .append(".step-error td:nth-child(5){color:var(--status-bad);font-weight:600}")
                .append(".sql-text{display:block;margin-top:0.35rem;padding:0.4rem 0.6rem;background:var(--bg-code);border-left:2px solid var(--border);border-radius:0 0.25rem 0.25rem 0;white-space:pre-wrap;word-break:break-word;font-family:var(--font-mono);font-size:var(--text-sm);line-height:1.45;color:var(--text-secondary)}")
                .append("small.sql-text{font-family:var(--font-sans);color:var(--text-muted);border-left-color:var(--border-subtle)}")
                .append(".timeline-column{min-width:13.5rem;width:28%}")
                .append(".timeline-column span:last-child{float:right}")
                .append(".timeline{position:relative;height:0.875rem;margin-top:0.2rem;overflow:hidden;border-radius:0.2rem;background-color:var(--bg-subtle);background-image:linear-gradient(to right,transparent calc(25% - 1px),rgba(16,32,48,0.08) 25%,transparent calc(25% + 1px),transparent calc(50% - 1px),rgba(16,32,48,0.12) 50%,transparent calc(50% + 1px),transparent calc(75% - 1px),rgba(16,32,48,0.08) 75%,transparent calc(75% + 1px))}")
                .append(".timeline span{position:absolute;top:0;height:100%;min-width:2px}")
                .append(".request-bar{background:var(--bar-request)}")
                .append(".observed-bar{background:var(--bar-observed);min-width:3px;box-shadow:0 0 0 1px rgba(255,255,255,0.45)}")
                .append(".gap-bar{background:var(--bar-gap);opacity:0.9}")
                .append(".stack-point{background:#48266f;width:2px}")
                .append(".stack-label::before{background:#48266f}")
                .append(".stack-meta{font-size:var(--text-sm);margin:.75rem 0 .2rem}")
                .append(".stack-trace{margin:.25rem 0 .75rem;padding:.65rem;border:1px solid var(--border-subtle);")
                .append("border-radius:.35rem;background:var(--bg-code);overflow:auto;font-size:var(--text-sm)}")
                .append(".timeline-legend{margin:0.75rem 0 0;font-size:var(--text-sm);color:var(--text-secondary);display:flex;flex-wrap:wrap;gap:0.45rem 1.25rem}")
                .append(".timeline-legend span{display:inline-flex;align-items:center}")
                .append(".timeline-legend span::before{display:inline-block;width:0.75rem;height:0.75rem;margin-right:0.4rem;border-radius:0.15rem;content:''}")
                .append(".request-label::before{background:var(--bar-request)}")
                .append(".observed-label::before{background:var(--bar-observed)}")
                .append(".gap-label::before{background:var(--bar-gap)}")
                .append(".trace-footnote{margin:0.65rem 0 0;font-size:var(--text-sm);color:var(--text-muted)}")
                .append(".pool-summary-inline{margin:0;font-size:var(--text-sm);font-weight:500;color:var(--text-secondary);font-variant-numeric:tabular-nums}")
                .append(".pool-summary-alert{color:var(--status-bad);font-weight:600}")
                .append(".pool-group{margin:1.5rem 0 0}")
                .append(".pool-group:first-of-type{margin-top:0.5rem}")
                .append(".pool-group-title{margin:0 0 0.75rem;padding-left:0.75rem;border-left:3px solid var(--accent);font-size:var(--text-body);font-weight:650;color:var(--text-primary)}")
                .append(".pool-table{min-width:46rem}")
                .append(".pool-table tbody tr{transition:background-color 140ms var(--ease)}")
                .append(".pool-table tbody tr:hover{background:#F9FBFD}")
                .append(".pool-table tbody th{font-weight:500;color:var(--text-primary);min-width:13rem;overflow-wrap:anywhere}")
                .append(".pool-service{color:var(--text-muted);font-weight:400}")
                .append(".pool-sep{color:var(--text-muted)}")
                .append(".pool-name{font-weight:600;color:var(--text-primary)}")
                .append(".pool-id-hint{margin-left:0.35rem;font-size:var(--text-sm);color:var(--text-muted);font-weight:400}")
                .append(".pool-kind{white-space:nowrap;color:var(--text-secondary)}")
                .append(".pool-executor-table th:nth-child(n+2):nth-child(-n+5),.pool-executor-table td:nth-child(n+2):nth-child(-n+5),")
                .append(".pool-executor-table th:nth-child(7),.pool-executor-table td:nth-child(7){text-align:right;white-space:nowrap}")
                .append(".pool-conn-table th:nth-child(n+3),.pool-conn-table td:nth-child(n+3){text-align:right;white-space:nowrap}")
                .append(".pool-state-cell{white-space:nowrap;font-size:var(--text-sm);color:var(--text-secondary)}")
                .append(".pool-state-bad{color:var(--status-bad);font-weight:600}")
                .append(".pool-muted{color:var(--text-muted)}")
                .append(".pool-num-warn{color:var(--status-warn);font-weight:600}")
                .append(".pool-num-bad{color:var(--status-bad);font-weight:600}")
                .append(".pool-meter{height:0.25rem;margin-top:0.35rem;border-radius:999px;background:var(--bg-subtle);overflow:hidden;min-width:4.5rem;margin-left:auto}")
                .append(".pool-meter-bar{display:block;height:100%;border-radius:999px;background:var(--accent);min-width:2px}")
                .append(".pool-meter-bar.is-warn{background:var(--bar-gap)}")
                .append(".pool-meter-bar.is-critical{background:var(--status-bad)}")
                .append(".pool-table tbody tr.pool-row-warn{background:var(--status-warn-bg);box-shadow:inset 3px 0 0 var(--bar-gap)}")
                .append(".pool-table tbody tr.pool-row-warn:hover{background:#FEF6D8}")
                .append(".pool-table tbody tr.pool-row-critical{background:var(--status-bad-bg);box-shadow:inset 3px 0 0 var(--status-bad)}")
                .append(".pool-table tbody tr.pool-row-critical:hover{background:#FEE2E2}")
                .append(".metric-toolbar{display:flex;align-items:center;gap:0.75rem;flex-wrap:wrap}")
                .append(".metric-search{appearance:none;width:16rem;max-width:100%;padding:0.42rem 0.75rem;font-family:var(--font-sans);font-size:var(--text-sm);color:var(--text-primary);background:var(--bg-surface);border:1px solid var(--border);border-radius:0.375rem;transition:border-color 160ms var(--ease),box-shadow 160ms var(--ease)}")
                .append(".metric-search:focus{outline:none;border-color:var(--accent);box-shadow:0 0 0 3px rgba(15,118,110,0.14)}")
                .append(".metric-count{font-size:var(--text-sm);color:var(--text-muted);font-variant-numeric:tabular-nums}")
                .append(".metrics-grid{list-style:none;margin:0;padding:0;display:grid;grid-template-columns:repeat(auto-fill,minmax(16.5rem,1fr));gap:0.55rem}")
                .append(".metrics-grid li{background:var(--bg-surface);border:1px solid var(--border-subtle);border-radius:0.375rem;padding:0.55rem 0.8rem;overflow-wrap:anywhere}")
                .append(".metrics-grid li[hidden]{display:none}")
                .append(".metrics-grid code{color:var(--text-primary)}")
                .append(".report-footer{margin-top:3rem;padding-top:1.25rem;border-top:1px solid var(--border-subtle);font-size:var(--text-sm);color:var(--text-muted)}")
                .append("@media (max-width:768px){")
                .append(".topbar-inner{padding:0.65rem 0.85rem;gap:0.5rem}")
                .append(".brand{gap:0.35rem}")
                .append(".brand-mark{width:24px;height:22px}")
                .append(".brand-wordmark{font-size:0.9375rem;letter-spacing:0.08em}")
                .append(".topbar-nav{gap:0.1rem;flex-shrink:1;min-width:0}")
                .append(".topbar-nav a{padding:0.28rem 0.3rem}")
                .append(".report-shell{padding:1.25rem 1rem 3rem}")
                .append(".overview-strip{grid-template-columns:repeat(2,minmax(0,1fr))}")
                .append(".overview-item{border-bottom:1px solid var(--border-subtle)}")
                .append(".overview-item:nth-child(2n){border-right:none}")
                .append(".overview-item:nth-last-child(-n+2){border-bottom:none}")
                .append(".metric-search{width:100%}")
                .append(".trace-body{padding:0.75rem}")
                .append("}")
                .append("@media (prefers-reduced-motion:reduce){")
                .append("html{scroll-behavior:auto}")
                .append("*{transition-duration:0.01ms !important;animation-duration:0.01ms !important}")
                .append("}")
                .append("@media print{")
                .append(".topbar,.segmented-control,.copy-trace,.metric-toolbar{display:none !important}")
                .append("body{background:#FFFFFF}")
                .append(".report-shell{max-width:none;padding:0}")
                .append(".request-trace{break-inside:avoid}")
                .append("}");
    }

    private static void appendScript(StringBuilder html) {
        html.append("(function(){")
                .append("var topbar=document.getElementById('topbar');")
                .append("if(topbar){")
                .append("var onScroll=function(){topbar.classList.toggle('is-scrolled',window.scrollY>8);};")
                .append("onScroll();")
                .append("window.addEventListener('scroll',onScroll,{passive:true});")
                .append("}")
                .append("var actions=document.querySelectorAll('[data-trace-action]');")
                .append("if(actions.length){")
                .append("var traces=document.querySelectorAll('details.request-trace');")
                .append("for(var i=0;i<actions.length;i++){")
                .append("actions[i].addEventListener('click',function(){")
                .append("var expand=this.getAttribute('data-trace-action')==='expand';")
                .append("for(var j=0;j<traces.length;j++){traces[j].open=expand;}")
                .append("for(var k=0;k<actions.length;k++){")
                .append("var match=actions[k]===this;")
                .append("actions[k].setAttribute('aria-pressed',match?'true':'false');")
                .append("}")
                .append("});")
                .append("}")
                .append("}")
                .append("var copyBtns=document.querySelectorAll('.copy-trace');")
                .append("for(var c=0;c<copyBtns.length;c++){")
                .append("copyBtns[c].addEventListener('click',function(){")
                .append("var btn=this;var text=btn.getAttribute('data-copy')||'';")
                .append("if(!text){return;}")
                .append("var done=function(){")
                .append("btn.textContent='已复制';btn.classList.add('is-copied');")
                .append("window.setTimeout(function(){btn.textContent='复制';btn.classList.remove('is-copied');},1500);")
                .append("};")
                .append("if(navigator.clipboard&&navigator.clipboard.writeText){")
                .append("navigator.clipboard.writeText(text).then(done,function(){fallbackCopy(text,done);});")
                .append("}else{fallbackCopy(text,done);}")
                .append("});")
                .append("}")
                .append("function fallbackCopy(text,cb){")
                .append("var ta=document.createElement('textarea');ta.value=text;")
                .append("ta.style.position='fixed';ta.style.opacity='0';document.body.appendChild(ta);")
                .append("ta.select();try{document.execCommand('copy');cb();}catch(e){}document.body.removeChild(ta);")
                .append("}")
                .append("var filter=document.getElementById('metric-filter');")
                .append("var list=document.getElementById('metrics-list');")
                .append("var countEl=document.getElementById('metric-count');")
                .append("var emptyEl=document.getElementById('metric-empty');")
                .append("if(filter&&list){")
                .append("var items=list.querySelectorAll('li');")
                .append("filter.addEventListener('input',function(){")
                .append("var q=this.value.trim().toLowerCase();var shown=0;")
                .append("for(var m=0;m<items.length;m++){")
                .append("var hit=!q||items[m].textContent.toLowerCase().indexOf(q)!==-1;")
                .append("items[m].hidden=!hit;if(hit){shown++;}")
                .append("}")
                .append("if(countEl){countEl.textContent=q?('匹配 '+shown+' / '+items.length+' 项'):('共 '+items.length+' 项');}")
                .append("if(emptyEl){emptyEl.hidden=shown>0;}")
                .append("});")
                .append("}")
                .append("})();");
    }
}
