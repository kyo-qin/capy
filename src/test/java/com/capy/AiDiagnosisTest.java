package com.capy;

import com.googlecode.lanterna.TerminalSize;
import com.googlecode.lanterna.graphics.BasicTextImage;
import com.capy.ai.AiChatMessage;
import com.capy.ai.AiDiagnosisSession;
import com.capy.ai.AiDiagnosticContextBuilder;
import com.capy.ai.AiToolMode;
import com.capy.ai.OpenAiChatStreamClient;
import com.capy.ai.PendingToolApproval;
import com.capy.ai.ToolRiskLevel;
import com.capy.config.AiConfig;
import com.capy.config.AppConfig;
import com.capy.model.DiagnosticReport;
import com.capy.model.GcSamplePoint;
import com.capy.model.HeapClassItem;
import com.capy.model.HeapHistogramSnapshot;
import com.capy.model.JavaProcessInfo;
import com.capy.model.NetworkAnalysisResult;
import com.capy.model.NetworkConnectionItem;
import com.capy.model.ProcessDeepResource;
import com.capy.model.RiskDiagnosisResult;
import com.capy.model.SystemHealthSnapshot;
import com.capy.model.ThreadDumpSnapshot;
import com.capy.parser.GcAnalyzer;
import com.capy.parser.JStackParser;
import com.capy.parser.LockAnalyzer;
import com.capy.parser.NetworkParser;
import com.capy.parser.RiskDiagnosisEngine;
import com.capy.tui.AppState;
import com.capy.tui.RenderCanvas;
import com.capy.tui.TuiApp;
import com.capy.tui.view.AiDiagnosisModal;
import com.capy.util.DisplayWidthUtils;
import org.junit.Assert;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * AI 辅助诊断配置、OpenAI SSE 流式解析、非堆上下文构建与弹窗渲染单元测试（纯离线）。
 */
public class AiDiagnosisTest {

    @Test
    public void testAiConfigUrlNormalizationAndCliArgs() {
        Assert.assertEquals(
                "https://api.deepseek.com/v1/chat/completions",
                AiConfig.normalizeEndpointUrl(null));
        Assert.assertEquals(
                "https://api.deepseek.com/v1/chat/completions",
                AiConfig.normalizeEndpointUrl("https://api.deepseek.com/"));
        Assert.assertEquals(
                "https://api.openai.com/v1/chat/completions",
                AiConfig.normalizeEndpointUrl("https://api.openai.com/v1"));
        Assert.assertEquals(
                "https://custom.example.com/proxy/v1/chat/completions",
                AiConfig.normalizeEndpointUrl("https://custom.example.com/proxy/v1/chat/completions"));

        AppConfig cfg = Main.parseArgs(new String[]{
                "--ai-url", "https://api.deepseek.com",
                "--ai-key", "sk-test-1234567890",
                "--ai-model", "deepseek-reasoner"
        });
        Assert.assertNotNull(cfg);
        Assert.assertTrue(cfg.getAiConfig().isConfigured());
        Assert.assertEquals("https://api.deepseek.com/v1/chat/completions", cfg.getAiConfig().getEndpointUrl());
        Assert.assertEquals("deepseek-reasoner", cfg.getAiConfig().getModel());
        Assert.assertEquals("sk-t...7890", cfg.getAiConfig().getMaskedApiKey());
    }

    @Test
    public void testOpenAiSseStreamParsingAndCancellation() throws Exception {
        String body = OpenAiChatStreamClient.buildRequestBody(
                "deepseek-chat", "系统\"提示\"\n换行", "用户\t内容\\测试");
        Assert.assertTrue(body.contains("\"stream\":true"));
        Assert.assertTrue(body.contains("\\\"提示\\\""));
        Assert.assertTrue(body.contains("\\n换行"));
        Assert.assertTrue(body.contains("\\t内容\\\\测试"));

        String ssePayload = ""
                + "data: {\"id\":\"1\",\"choices\":[{\"delta\":{\"reasoning_content\":\"先检查\\u9501竞争\"},\"finish_reason\":null}]}\n\n"
                + "data: {\"id\":\"1\",\"choices\":[{\"delta\":{\"content\":\"结论：\\n1. \\\"正常\\\"\"},\"finish_reason\":null}]}\n\n"
                + "data: {\"id\":\"1\",\"choices\":[{\"delta\":{\"content\":\"\\n2. 完成\"},\"finish_reason\":\"stop\"}]}\n\n"
                + "data: [DONE]\n";

        final List<String> reasoning = new ArrayList<String>();
        final List<String> contents = new ArrayList<String>();
        final AtomicBoolean completed = new AtomicBoolean(false);
        OpenAiChatStreamClient.consumeResponseStream(
                new ByteArrayInputStream(ssePayload.getBytes(StandardCharsets.UTF_8)),
                new AtomicBoolean(false),
                new OpenAiChatStreamClient.StreamListener() {
                    @Override
                    public void onDelta(OpenAiChatStreamClient.StreamDelta delta) {
                        if (!delta.getReasoningContent().isEmpty()) {
                            reasoning.add(delta.getReasoningContent());
                        }
                        if (!delta.getContent().isEmpty()) {
                            contents.add(delta.getContent());
                        }
                    }

                    @Override
                    public void onComplete() {
                        completed.set(true);
                    }
                });

        Assert.assertTrue(completed.get());
        Assert.assertEquals(Collections.singletonList("先检查锁竞争"), reasoning);
        Assert.assertEquals(Arrays.asList("结论：\n1. \"正常\"", "\n2. 完成"), contents);

        String errMsg = OpenAiChatStreamClient.extractErrorMessage(
                "{\"error\":{\"message\":\"Invalid API key provided\",\"type\":\"authentication_error\"}}");
        Assert.assertEquals("Invalid API key provided", errMsg);

        // 验证中途取消时立即停止后续帧消费
        final AtomicBoolean cancelFlag = new AtomicBoolean(false);
        final List<String> partial = new ArrayList<String>();
        OpenAiChatStreamClient.consumeResponseStream(
                new ByteArrayInputStream(ssePayload.getBytes(StandardCharsets.UTF_8)),
                cancelFlag,
                new OpenAiChatStreamClient.StreamListener() {
                    @Override
                    public void onDelta(OpenAiChatStreamClient.StreamDelta delta) {
                        partial.add(delta.getReasoningContent() + delta.getContent());
                        cancelFlag.set(true);
                    }

                    @Override
                    public void onComplete() {
                        Assert.fail("取消后不应触发 onComplete");
                    }
                });
        Assert.assertEquals(1, partial.size());
    }

    @Test
    public void testContextBuilderExcludesHeapAndIncludesOtherDimensions() {
        JavaProcessInfo proc = new JavaProcessInfo(
                33445, 1, "app", "order-service", "com.demo.OrderApp",
                "/usr/bin/java", "/opt/order",
                "java -Xmx2g -Ddb.password=TopSecret999 -jar order.jar",
                "-Xms2g", "-Xmx2g", "G1GC", "", 8080,
                Collections.<String>emptyList(), 38.5, 21.0, 409600L, 48, "03:00:00", "");
        SystemHealthSnapshot sys = new SystemHealthSnapshot(
                409600L, 0L, 500000L, 80, 65535L, 65535L, 0,
                -1L, 2L * 1024L * 1024L, 2L * 1024L * 1024L,
                false, false, false, false, "",
                Collections.singletonList("未配置 -XX:+HeapDumpOnOutOfMemoryError"), "/proc");
        ProcessDeepResource deep = new ProcessDeepResource(
                33445, 1000L, "/opt/order", sys, null, "", Collections.singletonList("TCP *:8080"), "");
        ThreadDumpSnapshot dump = JStackParser.parse(
                "s1", 1000L, 33445, "jstack -l", false,
                "\"order-worker-1\" #12 prio=5 tid=0x01 nid=0x0b runnable\n"
                        + "   java.lang.Thread.State: RUNNABLE\n"
                        + "\tat com.demo.OrderApp.process(OrderApp.java:42)\n"
                        + "\t- locked <0x000000076ab01234> (a java.lang.Object)\n\n"
                        + "\"order-worker-2\" #13 prio=5 tid=0x02 nid=0x0c waiting for monitor entry\n"
                        + "   java.lang.Thread.State: BLOCKED (on object monitor)\n"
                        + "\tat com.demo.OrderApp.process(OrderApp.java:40)\n"
                        + "\t- waiting to lock <0x000000076ab01234> (a java.lang.Object)\n");
        GcSamplePoint g1 = new GcSamplePoint(1000L, "jstat", 0, 50, 35, 42, 65, 50,
                1024, 358, 4096, 1720, 1024, 665, 8, 0.16, 0, 0, 0, 0, 0.16, -1);
        NetworkAnalysisResult net = NetworkParser.aggregate(
                1000L, "lsof", false,
                Collections.singletonList(new NetworkConnectionItem("TCP", "*", 8080, "10.0.0.5", 50001, "ESTABLISHED", "")));
        RiskDiagnosisResult risk = RiskDiagnosisEngine.evaluate(
                1000L, 1200L, false, proc, sys, dump, LockAnalyzer.analyze(dump), null, null,
                Collections.singletonList(g1), GcAnalyzer.summarize(Collections.singletonList(g1), "jstat"), net);
        HeapHistogramSnapshot excludedHeap = new HeapHistogramSnapshot(
                1000L, 33445, "jmap -histo", 9999L, 88888888L,
                Collections.singletonList(new HeapClassItem(1, "com.secret.UniqueHeapMarkerClass", 9999L, 88888888L)),
                "");

        DiagnosticReport report = new DiagnosticReport(
                1200L, "prod-host", "Linux x86_64", "jstack:PATH",
                false, true, proc, deep, risk, dump, null,
                LockAnalyzer.analyze(dump), null, Collections.singletonList(g1),
                GcAnalyzer.summarize(Collections.singletonList(g1), "jstat"), net,
                excludedHeap, null, null, null, Collections.<String>emptyList());

        AiDiagnosticContextBuilder.BuiltPrompt built = AiDiagnosticContextBuilder.buildUserPrompt(report);
        String prompt = built.getPromptText();
        Assert.assertTrue(prompt.contains("order-service"));
        Assert.assertTrue(prompt.contains("order-worker-1"));
        Assert.assertTrue(prompt.contains("10.0.0.5"));
        Assert.assertTrue(prompt.contains("排除堆直方图"));
        Assert.assertFalse(prompt.contains("TopSecret999"));
        Assert.assertFalse(prompt.contains("UniqueHeapMarkerClass"));
        Assert.assertTrue(built.getCollectedDimensions().contains("JStack与线程池"));
        Assert.assertTrue(built.getCollectedDimensions().contains("GC采样"));
        Assert.assertTrue(built.getCollectedDimensions().contains("网络聚合"));
    }

    @Test
    public void testAiModalRendersAllStatesAcrossScreenSizes() {
        AppConfig unconfiguredCfg = new AppConfig(
                AppConfig.RunMode.TUI, null, null, "./reports", true, false,
                Collections.<String>emptyList(), null, 2000L, 3, 2000L,
                new AiConfig("https://api.deepseek.com", "", "deepseek-chat"));
        AppState state = new AppState(unconfiguredCfg);
        JavaProcessInfo proc = new JavaProcessInfo(
                1001, 1, "user", "demo-app", "com.demo.Main",
                "/usr/bin/java", "/opt/demo", "java -jar demo.jar",
                "-Xms1g", "-Xmx1g", "G1GC", "", 8080,
                Collections.<String>emptyList(), 22.0, 10.0, 102400L, 25, "01:00", "");
        state.lockTargetProcess(proc);
        state.setActiveModal(AppState.ModalType.AI_DIAGNOSIS);

        String unconfiguredText = renderToString(state, 80, 24);
        Assert.assertTrue(unconfiguredText.contains("AI 辅助诊断"));
        Assert.assertTrue(unconfiguredText.contains("未检测到可用的 AI API Key"));

        AppConfig configuredCfg = new AppConfig(
                AppConfig.RunMode.TUI, null, null, "./reports", true, false,
                Collections.<String>emptyList(), null, 2000L, 3, 2000L,
                new AiConfig("https://api.deepseek.com", "sk-demo-key", "deepseek-chat"));
        AppState streamingState = new AppState(configuredCfg);
        streamingState.lockTargetProcess(proc);
        streamingState.setActiveModal(AppState.ModalType.AI_DIAGNOSIS);

        AiDiagnosisSession session = new AiDiagnosisSession(
                1001, "demo-app", "deepseek-chat", "https://api.deepseek.com/v1/chat/completions",
                AiDiagnosisSession.Status.COLLECTING, "正在收集非堆数据");
        streamingState.setAiSession(session);
        Assert.assertTrue(renderToString(streamingState, 140, 40).contains("正在采集目标 JVM 运行态诊断数据"));

        session.markStreaming("流式生成中", Arrays.asList("JStack与线程池", "GC采样"), 1200);
        session.appendReasoningDelta("分析线程状态中");
        session.appendContentDelta("## 核心结论\n当前存在轻度锁竞争，建议优化临界区。");
        session.markCompleted();

        String completedText = renderToString(streamingState, 140, 40);
        Assert.assertTrue(completedText.contains("[已完成]"));
        Assert.assertTrue(completedText.contains("核心结论"));
        Assert.assertTrue(completedText.contains("w:保存"));
        Assert.assertTrue(completedText.contains("工具:只读+审批"));
    }

    @Test
    public void testMultiTurnSessionAndFreeChatModalRender() {
        // 1. 验证多轮消息 JSON 序列化只包含 role 和 content，不发送 reasoning_content
        List<AiChatMessage> multiMsgs = Arrays.asList(
                new AiChatMessage(AiChatMessage.Role.SYSTEM, "系统指令"),
                new AiChatMessage(AiChatMessage.Role.USER, "第一问"),
                new AiChatMessage(AiChatMessage.Role.ASSISTANT, "第一答", "第一答", "内部推理不应发送", 1000L),
                new AiChatMessage(AiChatMessage.Role.USER, "第二问"));
        String reqJson = OpenAiChatStreamClient.buildRequestBody("deepseek-chat", multiMsgs);
        Assert.assertTrue(reqJson.contains("\"role\":\"assistant\",\"content\":\"第一答\""));
        Assert.assertTrue(reqJson.contains("\"role\":\"user\",\"content\":\"第二问\""));
        Assert.assertFalse(reqJson.contains("内部推理不应发送"));

        // 2. 验证自由多轮对话会话流转、重试与清空
        AiDiagnosisSession chat = new AiDiagnosisSession(
                AiDiagnosisSession.Mode.FREE_CHAT,
                "deepseek-chat",
                "http://10.0.0.8:8000/v1/chat/completions",
                AiDiagnosticContextBuilder.buildFreeChatSystemPrompt());
        chat.beginUserTurn("jstack 里 BLOCKED 怎么排查？", "请求中");
        chat.appendContentDelta("先查锁地址与持锁线程。");
        chat.markCompleted();
        chat.beginUserTurn("如果一直处于 RUNNABLE 呢？", "请求中");
        chat.appendContentDelta("连续采 3 帧做堆栈对比并采 CPU 热点。");
        chat.markCompleted();

        AiDiagnosisSession.Snapshot snap = chat.snapshot();
        Assert.assertEquals(2, snap.getTurnCount());
        Assert.assertTrue(snap.getFullText().contains("[我] jstack 里 BLOCKED 怎么排查？"));
        Assert.assertTrue(snap.getFullText().contains("[AI] 先查锁地址与持锁线程。"));
        Assert.assertTrue(snap.getFullText().contains("[我] 如果一直处于 RUNNABLE 呢？"));

        List<AiChatMessage> built = chat.buildRequestMessages(32000);
        Assert.assertEquals(5, built.size()); // system + 2 user + 2 assistant
        Assert.assertEquals("如果一直处于 RUNNABLE 呢？", chat.getLastUserMessage());

        // 3. 验证诊断模式下记录首轮上下文并继续追问
        AiDiagnosisSession diag = new AiDiagnosisSession(
                2001, "pay-app", "deepseek-chat", "https://api.deepseek.com/v1/chat/completions",
                AiDiagnosisSession.Status.STREAMING, "流式输出中");
        diag.recordDiagnosisInitialUserTurn("超长运行态诊断上下文", "已采集 pay-app 非堆信息");
        diag.appendContentDelta("发现高 CPU 线程 cpu-hot-worker。");
        diag.markCompleted();
        diag.beginUserTurn("这个线程具体在干嘛？", "追问中");
        diag.appendContentDelta("在循环计算 SHA-256 摘要。");
        diag.markCompleted();
        List<AiChatMessage> diagReq = diag.buildRequestMessages(32000);
        Assert.assertEquals(5, diagReq.size());
        Assert.assertEquals("超长运行态诊断上下文", diagReq.get(1).getContent());
        Assert.assertTrue(diag.snapshot().getFullText().contains("[系统采样] 已采集 pay-app 非堆信息"));
        Assert.assertTrue(diag.snapshot().getFullText().contains("[我] 这个线程具体在干嘛？"));

        // 4. 验证自由对话弹窗（含中文输入缓冲与超长尾部截取）多尺寸渲染无异常
        AppConfig cfg = new AppConfig(
                AppConfig.RunMode.TUI, null, null, "./reports", true, false,
                Collections.<String>emptyList(), null, 2000L, 3, 2000L,
                new AiConfig("http://10.0.0.8:8000/v1/chat/completions", "sk-intranet", "deepseek-chat"));
        AppState state = new AppState(cfg);
        state.setAiChatSession(chat);
        state.setActiveModal(AppState.ModalType.AI_CHAT);
        state.setAiInputFocused(true);
        state.setAiInputBuffer("请问 G1GC 的 MaxGCPauseMillis 设多少合适？");

        String narrowRender = renderToString(state, 80, 24);
        String wideRender = renderToString(state, 140, 40);
        Assert.assertTrue(narrowRender.contains("AI 多轮对话"));
        Assert.assertTrue(wideRender.contains("MaxGCPauseMillis"));
        Assert.assertTrue(wideRender.contains("焦点:输入框"));

        String tail = AiDiagnosisModal.tailToDisplayWidth("一二三四五六七八九十", 8);
        Assert.assertTrue(DisplayWidthUtils.displayWidth(tail) <= 8);
        Assert.assertEquals("七八九十", tail);

        chat.clearConversation();
        Assert.assertEquals(0, chat.snapshot().getTurnCount());
        Assert.assertEquals(AiDiagnosisSession.Status.IDLE, chat.snapshot().getStatus());
    }

    @Test
    public void testMultiChatSessionsCreateSwitchDeleteAndHistoryModalRender() {
        AppConfig cfg = new AppConfig(
                AppConfig.RunMode.TUI, null, null, "./reports", true, false,
                Collections.<String>emptyList(), null, 2000L, 3, 2000L,
                new AiConfig("http://10.0.0.8:8000/v1/chat/completions", "sk-intranet", "deepseek-chat"));
        AppState state = new AppState(cfg);

        // 1. 创建第一个多轮对话
        AiDiagnosisSession s1 = new AiDiagnosisSession(
                AiDiagnosisSession.Mode.FREE_CHAT,
                "deepseek-chat",
                "http://10.0.0.8:8000/v1/chat/completions",
                AiDiagnosticContextBuilder.buildFreeChatSystemPrompt());
        s1.beginUserTurn("线上出现大量 CLOSE_WAIT\n应该如何快速排查？", "请求中");
        s1.appendContentDelta("使用 lsof 与 ss 定位未关闭 Socket 的进程与连接源。");
        s1.markCompleted();
        s1.setDraftInput("追问草稿1");
        state.addAndActivateAiChatSession(s1);

        Assert.assertEquals(1, state.getAiChatSessionCount());
        Assert.assertEquals(0, state.getActiveAiChatSessionIndex());
        Assert.assertEquals("线上出现大量 CLOSE_WAIT 应该如何快速排查？", s1.snapshot().getDisplayTitle());
        Assert.assertTrue(s1.snapshot().getLastPreview().contains("lsof"));
        Assert.assertFalse(s1.isEmptyConversation());

        // 2. 开启第二个新会话（最新会话位于索引 0），原会话完整保留
        AiDiagnosisSession s2 = new AiDiagnosisSession(
                AiDiagnosisSession.Mode.FREE_CHAT,
                "deepseek-chat",
                "http://10.0.0.8:8000/v1/chat/completions",
                AiDiagnosticContextBuilder.buildFreeChatSystemPrompt());
        s2.beginUserTurn("G1GC Mixed GC 耗时过高如何调优？", "请求中");
        s2.appendContentDelta("适当调整 IHOP 与 MaxGCPauseMillis，观察晋升率。");
        s2.markCompleted();
        state.addAndActivateAiChatSession(s2);

        Assert.assertTrue(s2.getSequenceNo() > s1.getSequenceNo());
        Assert.assertEquals(2, state.getAiChatSessionCount());
        Assert.assertSame(s2, state.getAiChatSession());
        Assert.assertSame(s2, state.getAiChatSessionsCopy().get(0));
        Assert.assertSame(s1, state.getAiChatSessionsCopy().get(1));

        // 3. 新建一个空白会话后再切回历史 s1，应自动清理多余空白会话并正确修正索引
        AiDiagnosisSession blank = new AiDiagnosisSession(
                AiDiagnosisSession.Mode.FREE_CHAT,
                "deepseek-chat",
                "http://10.0.0.8:8000/v1/chat/completions",
                AiDiagnosticContextBuilder.buildFreeChatSystemPrompt());
        Assert.assertTrue(blank.isEmptyConversation());
        state.addAndActivateAiChatSession(blank);
        Assert.assertEquals(3, state.getAiChatSessionCount());

        AiDiagnosisSession switched = state.switchAiChatSession(2); // s1 当时在索引 2
        Assert.assertSame(s1, switched);
        Assert.assertEquals(2, state.getAiChatSessionCount());
        Assert.assertEquals(1, state.getActiveAiChatSessionIndex());
        Assert.assertEquals("追问草稿1", s1.getDraftInput());

        // 切回后继续多轮追问，验证上下文独立不串台
        s1.beginUserTurn("如果确认是连接池泄漏呢？", "请求中");
        s1.appendContentDelta("开启连接池泄漏检测与归还超时日志。");
        s1.markCompleted();
        Assert.assertEquals(2, s1.snapshot().getTurnCount());
        Assert.assertEquals(1, s2.snapshot().getTurnCount());

        // 4. 验证普通弹窗标题、快捷键提示与历史会话列表多尺寸渲染
        state.setActiveModal(AppState.ModalType.AI_CHAT);
        state.setAiInputFocused(false);
        String chatBrowse = renderToString(state, 140, 40);
        Assert.assertTrue(chatBrowse.contains("会话#" + s1.getSequenceNo() + "/共2"));
        Assert.assertTrue(chatBrowse.contains("n:新会话"));
        Assert.assertTrue(chatBrowse.contains("h:历史"));

        state.setAiInputFocused(true);
        String chatInput = renderToString(state, 140, 40);
        Assert.assertTrue(chatInput.contains("Ctrl+N:新会话"));
        Assert.assertTrue(chatInput.contains("Ctrl+L:历史"));

        state.setAiChatHistoryView(true);
        state.setAiChatHistoryCursor(0);
        String narrowHistory = renderToString(state, 80, 24);
        String wideHistory = renderToString(state, 140, 40);
        Assert.assertTrue(narrowHistory.contains("历史会话 [共 2 个]"));
        Assert.assertTrue(wideHistory.contains("历史会话 [共 2 个]"));
        Assert.assertTrue(wideHistory.contains("G1GC Mixed GC 耗时过高如何调优？"));
        Assert.assertTrue(wideHistory.contains("CLOSE_WAIT"));
        Assert.assertTrue(wideHistory.contains("Enter:切回会话"));

        // 5. 验证删除会话与最后一条被删时的 fallback 重建
        state.removeAiChatSessionAt(0, null); // 删除 s2
        Assert.assertEquals(1, state.getAiChatSessionCount());
        Assert.assertSame(s1, state.getAiChatSession());

        AiDiagnosisSession fallback = new AiDiagnosisSession(
                AiDiagnosisSession.Mode.FREE_CHAT,
                "deepseek-chat",
                "http://10.0.0.8:8000/v1/chat/completions",
                AiDiagnosticContextBuilder.buildFreeChatSystemPrompt());
        AiDiagnosisSession afterLastRemoved = state.removeAiChatSessionAt(0, fallback);
        Assert.assertSame(fallback, afterLastRemoved);
        Assert.assertEquals(1, state.getAiChatSessionCount());
        Assert.assertEquals(0, state.getActiveAiChatSessionIndex());
    }

    @Test
    public void testAiModalPendingApprovalDockAndThreeTierCycle() {
        AppConfig cfg = Main.parseArgs(new String[]{
                "--ai-url", "https://api.deepseek.com",
                "--ai-key", "sk-test-1234567890"
        });
        AppState state = new AppState(cfg);
        Assert.assertEquals(AiToolMode.READ_AND_APPROVE_OPS, state.getAiToolMode());
        Assert.assertEquals(AiToolMode.DISABLED, state.cycleAiToolMode());
        Assert.assertEquals(AiToolMode.READ_ONLY, state.cycleAiToolMode());
        Assert.assertEquals(AiToolMode.READ_AND_APPROVE_OPS, state.cycleAiToolMode());

        state.setAiToolMode(AiToolMode.READ_AND_APPROVE_OPS);
        AiDiagnosisSession session = new AiDiagnosisSession(
                AiDiagnosisSession.Mode.FREE_CHAT,
                "deepseek-chat",
                "https://api.deepseek.com/v1/chat/completions",
                AiDiagnosticContextBuilder.buildFreeChatSystemPrompt(AiToolMode.READ_AND_APPROVE_OPS));
        session.beginUserTurn("帮我触发一次 GC 并清理临时文件", "分析中");
        state.addAndActivateAiChatSession(session);
        state.setActiveModal(AppState.ModalType.AI_CHAT);

        // 中危审批渲染
        PendingToolApproval med = new PendingToolApproval(
                "call_1", "run_ops_cmd", ToolRiskLevel.MEDIUM,
                "jcmd 12345 GC.run", "主动触发一次 Full GC 观察老年代回收情况",
                "JVM 干预诊断指令: GC.run");
        session.beginToolApproval(med);
        String medScreen = renderToString(state, 120, 34);
        Assert.assertTrue(medScreen.contains("工具:只读+审批"));
        Assert.assertTrue(medScreen.contains("中危运维指令待确认"));
        Assert.assertTrue(medScreen.contains("jcmd 12345 GC.run"));
        Assert.assertTrue(medScreen.contains("[y] 允许本次执行"));

        // 高危审批渲染（带 YES 输入回显）
        med.deny();
        PendingToolApproval high = new PendingToolApproval(
                "call_2", "run_ops_cmd", ToolRiskLevel.HIGH,
                "rm /tmp/old-dump.hprof", "清理过期堆转储释放磁盘空间",
                "文件删除/截断/移动操作（rm）");
        session.beginToolApproval(high);
        state.setAiApprovalInputBuffer("YE");
        String highScreen = renderToString(state, 120, 34);
        Assert.assertTrue(highScreen.contains("高危运维指令待确认"));
        Assert.assertTrue(highScreen.contains("rm /tmp/old-dump.hprof"));
        Assert.assertTrue(highScreen.contains("高危确认> YE"));
    }

    private static String renderToString(AppState state, int w, int h) {
        BasicTextImage img = new BasicTextImage(new TerminalSize(w, h));
        RenderCanvas canvas = new RenderCanvas(img.newTextGraphics(), w, h);
        TuiApp.renderToCanvas(canvas, state);
        StringBuilder sb = new StringBuilder();
        for (int row = 0; row < h; row++) {
            for (int col = 0; col < w; col++) {
                String ch = img.getCharacterAt(col, row).getCharacterString();
                sb.append(ch);
                if (DisplayWidthUtils.displayWidth(ch) == 2) {
                    col++;
                }
            }
            sb.append('\n');
        }
        return sb.toString();
    }
}
