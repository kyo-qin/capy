package com.systool;

import com.systool.ai.AiAgentHarness;
import com.systool.ai.AiChatMessage;
import com.systool.ai.AiDiagnosisSession;
import com.systool.ai.AiToolCall;
import com.systool.ai.AiToolExecutionResult;
import com.systool.ai.LocalReadOnlyToolHarness;
import com.systool.ai.OpenAiChatStreamClient;
import com.systool.config.AiConfig;
import org.junit.Assert;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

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

    private static String repeat(String s, int count) {
        StringBuilder sb = new StringBuilder(s.length() * count);
        for (int i = 0; i < count; i++) {
            sb.append(s);
        }
        return sb.toString();
    }
}
