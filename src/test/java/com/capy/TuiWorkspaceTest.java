package com.capy;

import com.capy.ai.AiDiagnosisSession;
import com.capy.ai.OpenAiChatStreamClient;
import com.capy.config.AppConfig;
import com.capy.tui.AppState;
import com.capy.tui.RenderCanvas;
import com.capy.tui.TuiApp;
import com.capy.tui.TuiTasks;
import com.capy.util.DisplayWidthUtils;
import com.googlecode.lanterna.TerminalSize;
import com.googlecode.lanterna.graphics.BasicTextImage;
import com.googlecode.lanterna.input.KeyStroke;
import com.googlecode.lanterna.input.KeyType;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Queue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public class TuiWorkspaceTest {

    @Rule
    public TemporaryFolder output = new TemporaryFolder();

    @Test
    public void testNarrowScreenAndScrollableHelpKeepNavigationVisible() throws Exception {
        TuiApp app = new TuiApp(AppConfig.defaults());
        AppState state = stateOf(app);
        for (int tab = 6; tab <= 8; tab++) {
            state.setActiveTab(tab);
            key(app, new KeyStroke(KeyType.Tab));
            Assert.assertFalse("单列表视图仍应保持列表焦点", state.isDetailFocus());
        }
        state.showToast("采集失败", 30000);
        String main = frame(state, 60, 18);
        Assert.assertTrue(main.contains("采集失败"));
        Assert.assertTrue(main.contains("m 菜单  q 退出"));
        key(app, new KeyStroke(KeyType.F1));
        Assert.assertTrue(frame(state, 60, 18).contains("Esc 返回"));
        key(app, new KeyStroke(KeyType.End));
        Assert.assertTrue(frame(state, 60, 18).contains("堆直方图"));

        String tiny = frame(state, 40, 10);
        Assert.assertTrue(tiny.contains("当前 40x10"));
        Assert.assertTrue(tiny.contains("q 退出"));
    }

    @Test
    public void testEscapeKeepsResponseAndTelemetrySubmitDoesNotCancelIt() throws Exception {
        TuiApp app = new TuiApp(AppConfig.defaults());
        AppState state = stateOf(app);
        AiDiagnosisSession session = new AiDiagnosisSession(AiDiagnosisSession.Mode.FREE_CHAT, "", "", "");
        session.beginUserTurn("问题", "生成中");
        state.addAndActivateAiChatSession(session);
        state.setActiveModal(AppState.ModalType.AI_CHAT);
        key(app, new KeyStroke(KeyType.Escape));
        Assert.assertEquals(AppState.ModalType.NONE, state.getActiveModal());
        Assert.assertTrue(session.snapshot().isActive());

        Field field = TuiApp.class.getDeclaredField("activeOtlpAiHandle");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        AtomicReference<OpenAiChatStreamClient.StreamHandle> active =
                (AtomicReference<OpenAiChatStreamClient.StreamHandle>) field.get(app);
        OpenAiChatStreamClient.StreamHandle handle = new OpenAiChatStreamClient.StreamHandle();
        active.set(handle);
        state.setActiveModal(AppState.ModalType.OTLP_CAPTURE);
        key(app, new KeyStroke('a', false, false));
        Assert.assertFalse(handle.isCancelled());
        key(app, new KeyStroke('v', false, false));
        Assert.assertTrue(frame(state, 60, 18).contains("Agent 参数"));
        key(app, new KeyStroke(KeyType.Escape));
        Assert.assertEquals(AppState.ModalType.OTLP_CAPTURE, state.getActiveModal());
        Assert.assertFalse(state.isOtlpArgumentsVisible());
    }

    @Test
    public void testQueuedCancellationAndCommitBoundary() {
        Queue<Runnable> queue = new ArrayDeque<Runnable>();
        TuiTasks tasks = new TuiTasks();
        AtomicBoolean executed = new AtomicBoolean();
        TuiTasks.Task queued = tasks.submit(queue::add, "采集", "PID 1", false, null, task -> executed.set(true));
        Assert.assertEquals(TuiTasks.Status.QUEUED, queued.getStatus());
        Assert.assertTrue(queued.cancel());
        queue.remove().run();
        Assert.assertFalse(executed.get());
        Assert.assertEquals(TuiTasks.Status.CANCELLED, queued.getStatus());

        TuiTasks.Task running = tasks.submit(queue::add, "连续采样", "PID 1", true, null, task -> {
            task.progress("1/3 帧");
            Assert.assertTrue(task.cancel());
            Assert.assertEquals(TuiTasks.Status.CANCELLING, task.getStatus());
            Assert.assertFalse(task.beginCommit());
        });
        queue.remove().run();
        Assert.assertEquals(TuiTasks.Status.CANCELLED, running.getStatus());
        Assert.assertEquals("1/3 帧", running.getDetail());

        TuiTasks.Task report = tasks.submit(queue::add, "写入报告", "", true, null, task -> {
            Assert.assertTrue(task.beginCommit());
            Assert.assertFalse(task.cancel());
        });
        queue.remove().run();
        Assert.assertEquals(TuiTasks.Status.DONE, report.getStatus());
    }

    @Test
    public void testTelemetryEnterStartsAndStopsReceiverThroughTheTaskQueue() throws Exception {
        AppConfig config = new AppConfig(AppConfig.RunMode.TUI, null, null, output.getRoot().toString(), true, false,
                Collections.emptyList(), null, 2000L, 3, 2000L, null, 0);
        TuiApp app = new TuiApp(config);
        AppState state = stateOf(app);
        Field field = TuiApp.class.getDeclaredField("otlpReportExecutor");
        field.setAccessible(true);
        ScheduledExecutorService executor = (ScheduledExecutorService) field.get(app);
        try {
            key(app, new KeyStroke('o', false, false));
            key(app, new KeyStroke(KeyType.Enter));
            executor.submit(() -> { }).get(5, TimeUnit.SECONDS);
            Assert.assertNotNull(state.getOtlpReceiver());
            Assert.assertTrue(state.getOtlpReceiver().isRunning());
            key(app, new KeyStroke('v', false, false));
            Assert.assertTrue(state.isOtlpArgumentsVisible());
            key(app, new KeyStroke(KeyType.Enter));
            Assert.assertTrue(state.getOtlpReceiver().isRunning());
            key(app, new KeyStroke(KeyType.Escape));
            key(app, new KeyStroke(KeyType.Enter));
            executor.submit(() -> { }).get(5, TimeUnit.SECONDS);
            executor.submit(() -> { }).get(5, TimeUnit.SECONDS);
            Assert.assertFalse(state.getOtlpReceiver().isRunning());
            Assert.assertTrue(Files.isRegularFile(state.getOtlpReceiver().getCaptureDirectory().resolve("analysis.html")));
        } finally {
            if (state.getOtlpReceiver() != null && state.getOtlpReceiver().isRunning()) {
                state.getOtlpReceiver().close();
            }
            executor.shutdownNow();
        }
    }

    private static AppState stateOf(TuiApp app) throws ReflectiveOperationException {
        Field field = TuiApp.class.getDeclaredField("state");
        field.setAccessible(true);
        return (AppState) field.get(app);
    }

    private static void key(TuiApp app, KeyStroke key) throws ReflectiveOperationException {
        Method method = TuiApp.class.getDeclaredMethod("handleKey", KeyStroke.class);
        method.setAccessible(true);
        method.invoke(app, key);
    }

    private static String frame(AppState state, int width, int height) {
        BasicTextImage image = new BasicTextImage(new TerminalSize(width, height));
        TuiApp.renderToCanvas(new RenderCanvas(image.newTextGraphics(), width, height), state);
        StringBuilder text = new StringBuilder();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                String cell = image.getCharacterAt(x, y).getCharacterString();
                text.append(cell);
                x += Math.max(0, DisplayWidthUtils.displayWidth(cell) - 1);
            }
            text.append('\n');
        }
        return text.toString();
    }
}
