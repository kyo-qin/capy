package com.capy;

import com.capy.ai.AiAgentHarness;
import com.capy.ai.AiChatMessage;
import com.capy.ai.AiDiagnosisSession;
import com.capy.ai.AiDiagnosticContextBuilder;
import com.capy.ai.AiToolCall;
import com.capy.ai.AiToolExecutionResult;
import com.capy.ai.AiToolMode;
import com.capy.ai.LocalReadOnlyToolHarness;
import com.capy.ai.OpenAiChatStreamClient;
import com.capy.ai.OpsAuditLogger;
import com.capy.ai.PendingToolApproval;
import com.capy.ai.ToolRiskLevel;
import com.capy.config.AiConfig;
import org.junit.Assert;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 本地只读工具 Harness 安全校验、SSE tool_calls 解析、协议裁剪与 ReAct 多轮闭环单元测试（纯离线）。
 */
public class AiToolHarnessTest {

    @Test
    public void testReadOnlyCommandWhitelistAndDangerousFlagBlocking() {
        // 合法只读命令应放行
        Assert.assertTrue(LocalReadOnlyToolHarness.validateReadOnlyCommand(
                Arrays.asList("uname", "-a")).isAllowed());
        Assert.assertTrue(LocalReadOnlyToolHarness.validateReadOnlyCommand(
                Arrays.asList("df", "-h")).isAllowed());
        Assert.assertTrue(LocalReadOnlyToolHarness.validateReadOnlyCommand(
                Arrays.asList("jstat", "-gcutil", "12345")).isAllowed());
        Assert.assertTrue(LocalReadOnlyToolHarness.validateReadOnlyCommand(
                Arrays.asList("jcmd", "12345", "VM.flags")).isAllowed());
        Assert.assertTrue(LocalReadOnlyToolHarness.validateReadOnlyCommand(
                Arrays.asList("du", "-sh", "/tmp")).isAllowed());
        Assert.assertTrue(LocalReadOnlyToolHarness.validateReadOnlyCommand(
                Arrays.asList("ip", "addr", "show")).isAllowed());

        // 非白名单与路径穿越拒绝
        Assert.assertFalse(LocalReadOnlyToolHarness.validateReadOnlyCommand(
                Arrays.asList("rm", "-rf", "/tmp/a")).isAllowed());
        Assert.assertFalse(LocalReadOnlyToolHarness.validateReadOnlyCommand(
                Arrays.asList("kill", "-9", "123")).isAllowed());
        Assert.assertFalse(LocalReadOnlyToolHarness.validateReadOnlyCommand(
                Arrays.asList("bash", "-c", "id")).isAllowed());
        Assert.assertFalse(LocalReadOnlyToolHarness.validateReadOnlyCommand(
                Arrays.asList("../../bin/cat", "/etc/hosts")).isAllowed());

        // Shell 注入字符检测
        Assert.assertTrue(LocalReadOnlyToolHarness.containsShellInjection("uname -a; rm -rf /"));
        Assert.assertTrue(LocalReadOnlyToolHarness.containsShellInjection("ps -ef | grep java"));
        Assert.assertTrue(LocalReadOnlyToolHarness.containsShellInjection("echo $(whoami)"));
        Assert.assertFalse(LocalReadOnlyToolHarness.containsShellInjection("ps -ef"));

        // 命令级危险参数拦截
        Assert.assertFalse(LocalReadOnlyToolHarness.validateReadOnlyCommand(
                Arrays.asList("sysctl", "-w", "net.ipv4.ip_forward=1")).isAllowed());
        Assert.assertFalse(LocalReadOnlyToolHarness.validateReadOnlyCommand(
                Arrays.asList("jinfo", "-flag", "+PrintGC", "123")).isAllowed());
        Assert.assertFalse(LocalReadOnlyToolHarness.validateReadOnlyCommand(
                Arrays.asList("jcmd", "123", "GC.run")).isAllowed());
        Assert.assertFalse(LocalReadOnlyToolHarness.validateReadOnlyCommand(
                Arrays.asList("jstack", "-F", "123")).isAllowed());
        Assert.assertFalse(LocalReadOnlyToolHarness.validateReadOnlyCommand(
                Arrays.asList("tail", "-f", "/var/log/messages")).isAllowed());
        Assert.assertFalse(LocalReadOnlyToolHarness.validateReadOnlyCommand(
                Collections.singletonList("top")).isAllowed());
        Assert.assertFalse(LocalReadOnlyToolHarness.validateReadOnlyCommand(
                Arrays.asList("du", "/var")).isAllowed());
        Assert.assertFalse(LocalReadOnlyToolHarness.validateReadOnlyCommand(
                Arrays.asList("ip", "link", "set", "eth0", "down")).isAllowed());
        Assert.assertFalse(LocalReadOnlyToolHarness.validateReadOnlyCommand(
                Arrays.asList("ip", "addr", "add", "10.0.0.2/24")).isAllowed());
        Assert.assertFalse(LocalReadOnlyToolHarness.validateReadOnlyCommand(
                Arrays.asList("ip", "rule")).isAllowed());

        // 敏感文件读取拦截
        Assert.assertFalse(LocalReadOnlyToolHarness.validateReadOnlyCommand(
                Arrays.asList("cat", "/etc/shadow")).isAllowed());
        Assert.assertFalse(LocalReadOnlyToolHarness.validateReadOnlyCommand(
                Arrays.asList("cat", "~/.ssh/id_rsa")).isAllowed());
        Assert.assertFalse(LocalReadOnlyToolHarness.validateReadOnlyCommand(
                Arrays.asList("head", "-n", "20", "/app/.env")).isAllowed());
    }

    @Test
    public void testRunReadOnlyCommandExecutionAndRejection() {
        LocalReadOnlyToolHarness harness = new LocalReadOnlyToolHarness(null, true);

        AiToolExecutionResult ok = harness.execute(new AiToolCall(
                "call_1", "run_readonly_cmd", "{\"executable\":\"uname\",\"args\":[\"-s\"]}"));
        Assert.assertTrue(ok.isAllowed());
        Assert.assertTrue(ok.isSuccess());
        Assert.assertFalse(ok.getOutput().trim().isEmpty());

        // 模拟模型误传带管道的 command 字符串应被安全拦截
        AiToolExecutionResult blocked = harness.execute(new AiToolCall(
                "call_2", "run_readonly_cmd", "{\"command\":\"ps -ef | grep java\"}"));
        Assert.assertFalse(blocked.isAllowed());
        Assert.assertFalse(blocked.isSuccess());
        Assert.assertTrue(blocked.getOutput().contains("拒绝"));
    }

    @Test
    public void testStreamingToolCallDeltaAccumulationAndSerialization() throws Exception {
        String sse = ""
                + "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_abc\",\"type\":\"function\",\"function\":{\"name\":\"run_readonly_\",\"arguments\":\"{\\\"execut\"}}]},\"finish_reason\":null}]}\n\n"
                + "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"name\":\"cmd\",\"arguments\":\"able\\\":\\\"uname\\\",\\\"args\\\":[\\\"-s\\\"]}\"}}]},\"finish_reason\":\"tool_calls\"}]}\n\n"
                + "data: [DONE]\n";

        final OpenAiChatStreamClient.ToolCallAccumulator accumulator =
                new OpenAiChatStreamClient.ToolCallAccumulator();
        OpenAiChatStreamClient.consumeResponseStream(
                new ByteArrayInputStream(sse.getBytes(StandardCharsets.UTF_8)),
                new AtomicBoolean(false),
                new OpenAiChatStreamClient.StreamListener() {
                    @Override
                    public void onDelta(OpenAiChatStreamClient.StreamDelta delta) {
                        accumulator.acceptAll(delta.getToolCallDeltas());
                    }

                    @Override
                    public void onComplete() {
                    }
                });

        List<AiToolCall> calls = accumulator.build();
        Assert.assertEquals(1, calls.size());
        Assert.assertEquals("call_abc", calls.get(0).getId());
        Assert.assertEquals("run_readonly_cmd", calls.get(0).getName());
        Assert.assertEquals("{\"executable\":\"uname\",\"args\":[\"-s\"]}", calls.get(0).getArgumentsJson());
        Assert.assertEquals("uname", OpenAiChatStreamClient.extractStringArg(calls.get(0).getArgumentsJson(), "executable"));
        Assert.assertEquals(Collections.singletonList("-s"),
                OpenAiChatStreamClient.extractStringArrayArg(calls.get(0).getArgumentsJson(), "args"));

        // 校验多轮消息序列化包含 tools、assistant tool_calls 与 tool 结果
        List<AiChatMessage> msgs = Arrays.asList(
                new AiChatMessage(AiChatMessage.Role.SYSTEM, "sys"),
                new AiChatMessage(AiChatMessage.Role.USER, "看看系统"),
                AiChatMessage.assistantToolCalls("", "", calls),
                AiChatMessage.toolResult("call_abc", "run_readonly_cmd", "Darwin", "[工具] uname -s\n  Darwin"));
        String json = OpenAiChatStreamClient.buildRequestBody(
                "deepseek-chat", msgs, "[{\"type\":\"function\",\"function\":{\"name\":\"run_readonly_cmd\"}}]");
        Assert.assertTrue(json.contains("\"tools\":["));
        Assert.assertTrue(json.contains("\"tool_choice\":\"auto\""));
        Assert.assertTrue(json.contains("\"content\":null,\"tool_calls\":["));
        Assert.assertTrue(json.contains("\"role\":\"tool\",\"tool_call_id\":\"call_abc\""));
    }

    @Test
    public void testSessionHistoryTrimAvoidsOrphanToolMessages() {
        AiDiagnosisSession session = new AiDiagnosisSession(
                AiDiagnosisSession.Mode.FREE_CHAT, "deepseek-chat", "http://127.0.0.1/v1/chat/completions", "SYS");
        session.beginUserTurn("第一轮长提问：" + repeat("A", 1200), "req");
        session.commitAssistantToolCalls(Collections.singletonList(
                new AiToolCall("call_old", "run_readonly_cmd", "{\"executable\":\"uname\"}")));
        session.appendToolResult(new AiToolExecutionResult(
                "call_old", "run_readonly_cmd", "uname", true, true, 5L,
                "输出" + repeat("B", 1200), "输出"));
        session.appendContentDelta("第一轮最终答复。");
        session.markCompleted();

        session.beginUserTurn("第二轮短提问", "req");
        session.appendContentDelta("第二轮答复");
        session.markCompleted();

        // 预算不足以装下第一轮前面的 USER + ASSISTANT(tool_calls)，裁剪后头部绝不允许出现孤立 TOOL
        List<AiChatMessage> trimmed = session.buildRequestMessages(1500);
        for (int i = 0; i < trimmed.size(); i++) {
            AiChatMessage m = trimmed.get(i);
            if (m.getRole() == AiChatMessage.Role.TOOL) {
                Assert.assertTrue("TOOL 消息前必须存在非孤立记录", i > 0);
                AiChatMessage prev = trimmed.get(i - 1);
                Assert.assertTrue(prev.getRole() == AiChatMessage.Role.ASSISTANT && !prev.getToolCalls().isEmpty());
            }
        }
    }

    @Test
    public void testAiAgentHarnessTwoRoundReactLoopOffline() throws Exception {
        final List<List<AiChatMessage>> capturedRequests = new ArrayList<List<AiChatMessage>>();
        final List<String> capturedTools = new ArrayList<String>();

        OpenAiChatStreamClient mockClient = new OpenAiChatStreamClient() {
            private int round = 0;

            @Override
            public void streamChat(
                    AiConfig aiConfig,
                    List<AiChatMessage> messages,
                    String toolsJsonArray,
                    StreamHandle handle,
                    StreamListener listener) throws IOException {
                capturedRequests.add(new ArrayList<AiChatMessage>(messages));
                capturedTools.add(toolsJsonArray);
                round++;
                if (round == 1) {
                    String sse1 = "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_uname\",\"type\":\"function\",\"function\":{\"name\":\"run_readonly_cmd\",\"arguments\":\"{\\\"executable\\\":\\\"uname\\\",\\\"args\\\":[\\\"-s\\\"]}\"}}]},\"finish_reason\":\"tool_calls\"}]}\n\n"
                            + "data: [DONE]\n";
                    consumeResponseStream(
                            new ByteArrayInputStream(sse1.getBytes(StandardCharsets.UTF_8)),
                            new AtomicBoolean(false), listener);
                } else {
                    String sse2 = "data: {\"choices\":[{\"delta\":{\"content\":\"本机系统已确认，诊断完成。\"},\"finish_reason\":\"stop\"}]}\n\n"
                            + "data: [DONE]\n";
                    consumeResponseStream(
                            new ByteArrayInputStream(sse2.getBytes(StandardCharsets.UTF_8)),
                            new AtomicBoolean(false), listener);
                }
            }
        };

        LocalReadOnlyToolHarness toolHarness = new LocalReadOnlyToolHarness(null, true);
        AiAgentHarness harness = new AiAgentHarness(mockClient, toolHarness);
        AiDiagnosisSession session = new AiDiagnosisSession(
                AiDiagnosisSession.Mode.FREE_CHAT, "deepseek-chat", "http://127.0.0.1/v1/chat/completions", "SYS");
        session.beginUserTurn("查一下当前操作系统类型", "发送中");

        AiConfig cfg = new AiConfig("http://127.0.0.1/v1/chat/completions", "sk-test", "deepseek-chat");
        harness.runTurn(cfg, session, true, new OpenAiChatStreamClient.StreamHandle());

        Assert.assertEquals(2, capturedRequests.size());
        Assert.assertNotNull(capturedTools.get(0));
        // 第二轮请求中必须包含第一轮工具调用结果
        List<AiChatMessage> secondReq = capturedRequests.get(1);
        boolean hasToolMsg = false;
        for (int i = 0; i < secondReq.size(); i++) {
            if (secondReq.get(i).getRole() == AiChatMessage.Role.TOOL) {
                hasToolMsg = true;
                Assert.assertTrue(secondReq.get(i).getContent().contains("uname -s"));
            }
        }
        Assert.assertTrue(hasToolMsg);

        AiDiagnosisSession.Snapshot snap = session.snapshot();
        Assert.assertEquals(AiDiagnosisSession.Status.COMPLETED, snap.getStatus());
        Assert.assertTrue(snap.getFullText().contains("[工具] uname -s"));
        Assert.assertTrue(snap.getFullText().contains("本机系统已确认，诊断完成。"));
    }

    @Test
    public void testOpsCommandTieredClassificationAndHardRedlines() {
        // 中危 MEDIUM 分级
        LocalReadOnlyToolHarness.OpsValidationResult jmapHisto =
                LocalReadOnlyToolHarness.validateOpsCommand(Arrays.asList("jmap", "-histo:live", "12345"));
        Assert.assertEquals(ToolRiskLevel.MEDIUM, jmapHisto.getRiskLevel());
        Assert.assertTrue(jmapHisto.isExecutable());

        LocalReadOnlyToolHarness.OpsValidationResult jcmdGc =
                LocalReadOnlyToolHarness.validateOpsCommand(Arrays.asList("jcmd", "12345", "GC.run"));
        Assert.assertEquals(ToolRiskLevel.MEDIUM, jcmdGc.getRiskLevel());

        LocalReadOnlyToolHarness.OpsValidationResult dockerLogs =
                LocalReadOnlyToolHarness.validateOpsCommand(Arrays.asList("docker", "logs", "--tail", "100", "api"));
        Assert.assertEquals(ToolRiskLevel.MEDIUM, dockerLogs.getRiskLevel());

        LocalReadOnlyToolHarness.OpsValidationResult tarCmd =
                LocalReadOnlyToolHarness.validateOpsCommand(Arrays.asList("tar", "-czf", "/tmp/logs.tgz", "/tmp/app.log"));
        Assert.assertEquals(ToolRiskLevel.MEDIUM, tarCmd.getRiskLevel());

        LocalReadOnlyToolHarness.OpsValidationResult curlCmd =
                LocalReadOnlyToolHarness.validateOpsCommand(Arrays.asList("curl", "-I", "http://127.0.0.1:18080/health"));
        Assert.assertEquals(ToolRiskLevel.MEDIUM, curlCmd.getRiskLevel());
        Assert.assertTrue(curlCmd.getNormalizedArgv().contains("--max-time"));

        LocalReadOnlyToolHarness.OpsValidationResult tcpdumpCmd =
                LocalReadOnlyToolHarness.validateOpsCommand(Arrays.asList("tcpdump", "-i", "lo0", "-c", "50"));
        Assert.assertEquals(ToolRiskLevel.MEDIUM, tcpdumpCmd.getRiskLevel());

        LocalReadOnlyToolHarness.OpsValidationResult mkdirCmd =
                LocalReadOnlyToolHarness.validateOpsCommand(Arrays.asList("mkdir", "-p", "/tmp/capy-work"));
        Assert.assertEquals(ToolRiskLevel.MEDIUM, mkdirCmd.getRiskLevel());

        // 高危 HIGH 分级
        Assert.assertEquals(ToolRiskLevel.HIGH, LocalReadOnlyToolHarness.validateOpsCommand(
                Arrays.asList("jinfo", "-flag", "+PrintGCDetails", "12345")).getRiskLevel());
        Assert.assertEquals(ToolRiskLevel.HIGH, LocalReadOnlyToolHarness.validateOpsCommand(
                Arrays.asList("jcmd", "12345", "VM.set_flag", "HeapDumpOnOutOfMemoryError", "true")).getRiskLevel());
        Assert.assertEquals(ToolRiskLevel.HIGH, LocalReadOnlyToolHarness.validateOpsCommand(
                Arrays.asList("jstack", "-F", "12345")).getRiskLevel());
        Assert.assertEquals(ToolRiskLevel.HIGH, LocalReadOnlyToolHarness.validateOpsCommand(
                Arrays.asList("kill", "-15", "23456")).getRiskLevel());
        Assert.assertEquals(ToolRiskLevel.HIGH, LocalReadOnlyToolHarness.validateOpsCommand(
                Arrays.asList("systemctl", "restart", "demo-app.service")).getRiskLevel());
        Assert.assertEquals(ToolRiskLevel.HIGH, LocalReadOnlyToolHarness.validateOpsCommand(
                Arrays.asList("docker", "restart", "demo-app")).getRiskLevel());
        Assert.assertEquals(ToolRiskLevel.HIGH, LocalReadOnlyToolHarness.validateOpsCommand(
                Arrays.asList("truncate", "-s", "0", "/tmp/demo.log")).getRiskLevel());
        Assert.assertEquals(ToolRiskLevel.HIGH, LocalReadOnlyToolHarness.validateOpsCommand(
                Arrays.asList("rm", "/tmp/old-heap.hprof")).getRiskLevel());
        Assert.assertEquals(ToolRiskLevel.HIGH, LocalReadOnlyToolHarness.validateOpsCommand(
                Arrays.asList("sysctl", "-w", "net.core.somaxconn=1024")).getRiskLevel());
        Assert.assertEquals(ToolRiskLevel.HIGH, LocalReadOnlyToolHarness.validateOpsCommand(
                Arrays.asList("chmod", "644", "/tmp/app.log")).getRiskLevel());

        // 硬拦截红线 DENY
        Assert.assertFalse(LocalReadOnlyToolHarness.validateOpsCommand(
                Arrays.asList("rm", "-rf", "/")).isExecutable());
        Assert.assertFalse(LocalReadOnlyToolHarness.validateOpsCommand(
                Arrays.asList("rm", "/etc/hosts")).isExecutable());
        Assert.assertFalse(LocalReadOnlyToolHarness.validateOpsCommand(
                Arrays.asList("rm", "-rf", "/tmp/*")).isExecutable());
        Assert.assertFalse(LocalReadOnlyToolHarness.validateOpsCommand(
                Arrays.asList("rm", "/tmp/../etc/passwd")).isExecutable());
        Assert.assertFalse(LocalReadOnlyToolHarness.validateOpsCommand(
                Arrays.asList("truncate", "-s", "0", "/app/.env")).isExecutable());
        Assert.assertFalse(LocalReadOnlyToolHarness.validateOpsCommand(
                Arrays.asList("kill", "-9", "1")).isExecutable());
        Assert.assertFalse(LocalReadOnlyToolHarness.validateOpsCommand(
                Arrays.asList("kill", "-9", "-1")).isExecutable());
        Assert.assertFalse(LocalReadOnlyToolHarness.validateOpsCommand(
                Arrays.asList("pkill", "sshd")).isExecutable());
        Assert.assertFalse(LocalReadOnlyToolHarness.validateOpsCommand(
                Arrays.asList("systemctl", "reboot")).isExecutable());
        Assert.assertFalse(LocalReadOnlyToolHarness.validateOpsCommand(
                Arrays.asList("docker", "rm", "-f", "demo-app")).isExecutable());
        Assert.assertFalse(LocalReadOnlyToolHarness.validateOpsCommand(
                Arrays.asList("docker", "logs", "-f", "--tail", "50", "demo-app")).isExecutable());
        Assert.assertFalse(LocalReadOnlyToolHarness.validateOpsCommand(
                Arrays.asList("tcpdump", "-i", "any")).isExecutable());
        Assert.assertFalse(LocalReadOnlyToolHarness.validateOpsCommand(
                Arrays.asList("tcpdump", "-c", "5000", "-i", "any")).isExecutable());
        Assert.assertFalse(LocalReadOnlyToolHarness.validateOpsCommand(
                Arrays.asList("curl", "file:///etc/passwd")).isExecutable());
        Assert.assertFalse(LocalReadOnlyToolHarness.validateOpsCommand(
                Arrays.asList("curl", "-d", "@/etc/shadow", "http://127.0.0.1:8080")).isExecutable());
        Assert.assertFalse(LocalReadOnlyToolHarness.validateOpsCommand(
                Arrays.asList("jmap", "-F", "-heap", "12345")).isExecutable());
        Assert.assertFalse(LocalReadOnlyToolHarness.validateOpsCommand(
                Arrays.asList("bash", "-c", "id")).isExecutable());
    }

    @Test
    public void testThreeTierSchemaAndPromptModes() {
        LocalReadOnlyToolHarness harness = new LocalReadOnlyToolHarness(null, true);
        Assert.assertNull(harness.buildToolsSchemaJson(AiToolMode.DISABLED));

        String readOnlySchema = harness.buildToolsSchemaJson(AiToolMode.READ_ONLY);
        Assert.assertTrue(readOnlySchema.contains("run_readonly_cmd"));
        Assert.assertFalse(readOnlySchema.contains("run_ops_cmd"));

        String opsSchema = harness.buildToolsSchemaJson(AiToolMode.READ_AND_APPROVE_OPS);
        Assert.assertTrue(opsSchema.contains("run_readonly_cmd"));
        Assert.assertTrue(opsSchema.contains("run_ops_cmd"));
        Assert.assertTrue(opsSchema.contains("\"reason\""));

        Assert.assertFalse(AiDiagnosticContextBuilder.buildFreeChatSystemPrompt(AiToolMode.READ_ONLY)
                .contains("run_ops_cmd"));
        Assert.assertTrue(AiDiagnosticContextBuilder.buildFreeChatSystemPrompt(AiToolMode.READ_AND_APPROVE_OPS)
                .contains("run_ops_cmd"));
    }

    @Test
    public void testOpsApprovalFlowApproveDenyCancelAndAuditLog() throws Exception {
        File tempDir = Files.createTempDirectory("capy-ops-test").toFile();
        File targetFile = new File(tempDir, "touched.txt");
        try {
            OpsAuditLogger auditLogger = new OpsAuditLogger(tempDir.getAbsolutePath());
            LocalReadOnlyToolHarness harness = new LocalReadOnlyToolHarness(null, true, auditLogger);

            // 1. 模拟人工允许中危指令 (touch) 并验证工具执行、第二轮完成以及审计落盘
            final String touchPath = targetFile.getAbsolutePath();
            OpenAiChatStreamClient approveMock = new OpenAiChatStreamClient() {
                private int round = 0;

                @Override
                public void streamChat(
                        AiConfig aiConfig,
                        List<AiChatMessage> messages,
                        String toolsJsonArray,
                        StreamHandle handle,
                        StreamListener listener) throws IOException {
                    round++;
                    if (round == 1) {
                        String sse1 = "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_touch\",\"type\":\"function\",\"function\":{\"name\":\"run_ops_cmd\",\"arguments\":\"{\\\"executable\\\":\\\"touch\\\",\\\"args\\\":[\\\"" + escapeJson(touchPath) + "\\\"],\\\"reason\\\":\\\"创建测试标记文件\\\"}\"}}]},\"finish_reason\":\"tool_calls\"}]}\n\n"
                                + "data: [DONE]\n";
                        consumeResponseStream(
                                new ByteArrayInputStream(sse1.getBytes(StandardCharsets.UTF_8)),
                                new AtomicBoolean(false), listener);
                    } else {
                        String sse2 = "data: {\"choices\":[{\"delta\":{\"content\":\"文件已创建并确认完成。\"},\"finish_reason\":\"stop\"}]}\n\n"
                                + "data: [DONE]\n";
                        consumeResponseStream(
                                new ByteArrayInputStream(sse2.getBytes(StandardCharsets.UTF_8)),
                                new AtomicBoolean(false), listener);
                    }
                }
            };

            AiAgentHarness agentApprove = new AiAgentHarness(approveMock, harness);
            final AiDiagnosisSession session1 = new AiDiagnosisSession(
                    AiDiagnosisSession.Mode.FREE_CHAT, "deepseek-chat", "http://127.0.0.1/v1/chat/completions", "SYS");
            session1.beginUserTurn("创建临时标记文件", "发送中");
            final AiConfig cfg = new AiConfig("http://127.0.0.1/v1/chat/completions", "sk-test", "deepseek-chat");

            final CountDownLatch done1 = new CountDownLatch(1);
            final AtomicReference<Throwable> err1 = new AtomicReference<Throwable>();
            Thread worker1 = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        agentApprove.runTurn(cfg, session1, AiToolMode.READ_AND_APPROVE_OPS,
                                new OpenAiChatStreamClient.StreamHandle());
                    } catch (Throwable t) {
                        err1.set(t);
                    } finally {
                        done1.countDown();
                    }
                }
            });
            worker1.start();

            PendingToolApproval pending1 = awaitPendingApproval(session1, 3000L);
            Assert.assertNotNull(pending1);
            Assert.assertEquals(ToolRiskLevel.MEDIUM, pending1.getRiskLevel());
            Assert.assertEquals("创建测试标记文件", pending1.getReason());
            Assert.assertEquals(AiDiagnosisSession.Status.AWAITING_APPROVAL, session1.snapshot().getStatus());
            Assert.assertTrue(pending1.approve());

            Assert.assertTrue(done1.await(5, TimeUnit.SECONDS));
            Assert.assertNull(err1.get());
            Assert.assertTrue(targetFile.exists());
            Assert.assertEquals(AiDiagnosisSession.Status.COMPLETED, session1.snapshot().getStatus());
            Assert.assertTrue(session1.snapshot().getFullText().contains("[运维工具][中危]"));

            // 2. 模拟人工拒绝高危指令 (rm) 后将拒绝结果回传模型并继续产出替代方案
            final List<List<AiChatMessage>> denyReqs = new ArrayList<List<AiChatMessage>>();
            OpenAiChatStreamClient denyMock = new OpenAiChatStreamClient() {
                private int round = 0;

                @Override
                public void streamChat(
                        AiConfig aiConfig,
                        List<AiChatMessage> messages,
                        String toolsJsonArray,
                        StreamHandle handle,
                        StreamListener listener) throws IOException {
                    denyReqs.add(new ArrayList<AiChatMessage>(messages));
                    round++;
                    if (round == 1) {
                        String sse1 = "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_rm\",\"type\":\"function\",\"function\":{\"name\":\"run_ops_cmd\",\"arguments\":\"{\\\"executable\\\":\\\"rm\\\",\\\"args\\\":[\\\"" + escapeJson(touchPath) + "\\\"],\\\"reason\\\":\\\"清理测试文件\\\"}\"}}]},\"finish_reason\":\"tool_calls\"}]}\n\n"
                                + "data: [DONE]\n";
                        consumeResponseStream(
                                new ByteArrayInputStream(sse1.getBytes(StandardCharsets.UTF_8)),
                                new AtomicBoolean(false), listener);
                    } else {
                        String sse2 = "data: {\"choices\":[{\"delta\":{\"content\":\"收到您的拒绝决定，请手动核对后再删除。\"},\"finish_reason\":\"stop\"}]}\n\n"
                                + "data: [DONE]\n";
                        consumeResponseStream(
                                new ByteArrayInputStream(sse2.getBytes(StandardCharsets.UTF_8)),
                                new AtomicBoolean(false), listener);
                    }
                }
            };

            AiAgentHarness agentDeny = new AiAgentHarness(denyMock, harness);
            final AiDiagnosisSession session2 = new AiDiagnosisSession(
                    AiDiagnosisSession.Mode.FREE_CHAT, "deepseek-chat", "http://127.0.0.1/v1/chat/completions", "SYS");
            session2.beginUserTurn("删掉刚刚那个文件", "发送中");

            final CountDownLatch done2 = new CountDownLatch(1);
            Thread worker2 = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        agentDeny.runTurn(cfg, session2, AiToolMode.READ_AND_APPROVE_OPS,
                                new OpenAiChatStreamClient.StreamHandle());
                    } catch (Throwable ignored) {
                    } finally {
                        done2.countDown();
                    }
                }
            });
            worker2.start();

            PendingToolApproval pending2 = awaitPendingApproval(session2, 3000L);
            Assert.assertNotNull(pending2);
            Assert.assertEquals(ToolRiskLevel.HIGH, pending2.getRiskLevel());
            Assert.assertTrue(pending2.deny());

            Assert.assertTrue(done2.await(5, TimeUnit.SECONDS));
            Assert.assertTrue("被拒绝的 rm 不得执行", targetFile.exists());
            Assert.assertEquals(2, denyReqs.size());
            boolean hasDeniedToolMsg = false;
            List<AiChatMessage> secondMessages = denyReqs.get(1);
            for (int i = 0; i < secondMessages.size(); i++) {
                AiChatMessage msg = secondMessages.get(i);
                if (msg.getRole() == AiChatMessage.Role.TOOL && msg.getContent().contains("用户已拒绝执行")) {
                    hasDeniedToolMsg = true;
                }
            }
            Assert.assertTrue(hasDeniedToolMsg);
            Assert.assertTrue(session2.snapshot().getFullText().contains("[已拒绝][高危]"));
            Assert.assertTrue(session2.snapshot().getFullText().contains("收到您的拒绝决定"));

            // 3. 模拟审批挂起期间触发 handle.cancel()，必须立即唤醒且状态为 CANCELLED
            OpenAiChatStreamClient cancelMock = new OpenAiChatStreamClient() {
                @Override
                public void streamChat(
                        AiConfig aiConfig,
                        List<AiChatMessage> messages,
                        String toolsJsonArray,
                        StreamHandle handle,
                        StreamListener listener) throws IOException {
                    String sse1 = "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_cancel\",\"type\":\"function\",\"function\":{\"name\":\"run_ops_cmd\",\"arguments\":\"{\\\"executable\\\":\\\"rm\\\",\\\"args\\\":[\\\"" + escapeJson(touchPath) + "\\\"],\\\"reason\\\":\\\"测试取消\\\"}\"}}]},\"finish_reason\":\"tool_calls\"}]}\n\n"
                            + "data: [DONE]\n";
                    consumeResponseStream(
                            new ByteArrayInputStream(sse1.getBytes(StandardCharsets.UTF_8)),
                            new AtomicBoolean(false), listener);
                }
            };
            final AiAgentHarness agentCancel = new AiAgentHarness(cancelMock, harness);
            final AiDiagnosisSession session3 = new AiDiagnosisSession(
                    AiDiagnosisSession.Mode.FREE_CHAT, "deepseek-chat", "http://127.0.0.1/v1/chat/completions", "SYS");
            session3.beginUserTurn("取消测试", "发送中");
            final OpenAiChatStreamClient.StreamHandle cancelHandle = new OpenAiChatStreamClient.StreamHandle();
            final CountDownLatch done3 = new CountDownLatch(1);
            Thread worker3 = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        agentCancel.runTurn(cfg, session3, AiToolMode.READ_AND_APPROVE_OPS, cancelHandle);
                    } catch (Throwable ignored) {
                    } finally {
                        done3.countDown();
                    }
                }
            });
            worker3.start();

            PendingToolApproval pending3 = awaitPendingApproval(session3, 3000L);
            Assert.assertNotNull(pending3);
            cancelHandle.cancel();
            Assert.assertTrue(done3.await(5, TimeUnit.SECONDS));
            Assert.assertEquals(AiDiagnosisSession.Status.CANCELLED, session3.snapshot().getStatus());

            // 4. 校验审计日志文件包含 APPROVED / DENIED / CANCELLED 记录
            File auditFile = auditLogger.getAuditFile();
            Assert.assertTrue(auditFile.exists());
            String auditContent = new String(Files.readAllBytes(auditFile.toPath()), StandardCharsets.UTF_8);
            Assert.assertTrue(auditContent.contains("outcome=APPROVED"));
            Assert.assertTrue(auditContent.contains("outcome=DENIED"));
            Assert.assertTrue(auditContent.contains("outcome=CANCELLED"));
        } finally {
            targetFile.delete();
            File auditFile = new File(tempDir, OpsAuditLogger.AUDIT_FILE_NAME);
            auditFile.delete();
            tempDir.delete();
        }
    }

    private static PendingToolApproval awaitPendingApproval(AiDiagnosisSession session, long timeoutMs)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            PendingToolApproval p = session.getPendingApproval();
            if (p != null) {
                return p;
            }
            Thread.sleep(20L);
        }
        return null;
    }

    private static String escapeJson(String raw) {
        return raw.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String repeat(String s, int count) {
        StringBuilder sb = new StringBuilder(s.length() * count);
        for (int i = 0; i < count; i++) {
            sb.append(s);
        }
        return sb.toString();
    }
}
