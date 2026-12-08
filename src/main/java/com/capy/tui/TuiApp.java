package com.capy.tui;

import com.googlecode.lanterna.TerminalSize;
import com.googlecode.lanterna.input.KeyStroke;
import com.googlecode.lanterna.input.KeyType;
import com.googlecode.lanterna.screen.Screen;
import com.googlecode.lanterna.screen.TerminalScreen;
import com.googlecode.lanterna.terminal.DefaultTerminalFactory;
import com.googlecode.lanterna.terminal.Terminal;
import com.capy.ai.AiAgentHarness;
import com.capy.ai.AiDiagnosisSession;
import com.capy.ai.AiDiagnosticContextBuilder;
import com.capy.ai.AiToolMode;
import com.capy.ai.LocalReadOnlyToolHarness;
import com.capy.ai.OpenAiChatStreamClient;
import com.capy.ai.OpsAuditLogger;
import com.capy.ai.PendingToolApproval;
import com.capy.ai.ToolRiskLevel;
import com.capy.collector.DiagnosticService;
import com.capy.collector.GcCollector;
import com.capy.config.AiConfig;
import com.capy.config.AppConfig;
import com.capy.model.DiagnosticReport;
import com.capy.model.HeapDiffResult;
import com.capy.model.HeapHistogramSnapshot;
import com.capy.model.HostCapacityTuningReport;
import com.capy.model.JavaProcessInfo;
import com.capy.model.NetworkAnalysisResult;
import com.capy.model.ProcessDeepResource;
import com.capy.model.RiskDiagnosisResult;
import com.capy.model.RiskItem;
import com.capy.model.StackDiffResult;
import com.capy.model.ThreadDumpSnapshot;
import com.capy.model.ThreadInfo;
import com.capy.model.VmTuningEvaluation;
import com.capy.otlp.OtlpAgentArguments;
import com.capy.otlp.OtlpReceiver;
import com.capy.parser.HeapHistogramParser;
import com.capy.parser.LockAnalyzer;
import com.capy.parser.StackDiffAnalyzer;
import com.capy.report.ReportExporter;
import com.capy.report.OtlpReportExporter;
import com.capy.report.OtlpWebServer;
import com.capy.tui.view.GcMonitorView;
import com.capy.tui.view.HeapHistogramView;
import com.capy.tui.view.HelpAndExportModal;
import com.capy.tui.view.HostTuningView;
import com.capy.tui.view.HotThreadView;
import com.capy.tui.view.JStackView;
import com.capy.tui.view.LockAnalysisView;
import com.capy.tui.view.NetworkView;
import com.capy.tui.view.ProcessListView;
import com.capy.tui.view.RiskInspectionView;
import com.capy.tui.view.StackDiffView;
import com.capy.tui.view.ViewUtils;
import com.capy.util.DisplayWidthUtils;
import com.capy.util.FormatUtils;
import com.capy.util.OsDetector;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Lanterna 双缓冲纯终端 TUI 主应用（非阻塞事件循环 + 后台异步采集与 GC 持续录制）。
 */
public class TuiApp {

    private final AppConfig config;
    private final AppState state;
    private final DiagnosticService diagnosticService;
    private final ExecutorService workerPool;
    private final ExecutorService aiExecutor;
    private final ScheduledExecutorService otlpReportExecutor = Executors.newSingleThreadScheduledExecutor();
    private final ScheduledExecutorService gcScheduler;
    private final OpenAiChatStreamClient aiClient = new OpenAiChatStreamClient();
    private final AiAgentHarness aiAgentHarness;
    private final AtomicReference<OpenAiChatStreamClient.StreamHandle> activeAiHandle =
            new AtomicReference<OpenAiChatStreamClient.StreamHandle>();
    private final AtomicBoolean running = new AtomicBoolean(true);
    private volatile OtlpWebServer otlpWebServer;
    private OtlpReceiver lastReportCapture;
    private long lastReportRevision;

    public TuiApp(AppConfig config) {
        this.config = config == null ? AppConfig.defaults() : config;
        this.state = new AppState(this.config);
        this.diagnosticService = new DiagnosticService(this.config);
        this.aiAgentHarness = new AiAgentHarness(
                this.aiClient,
                new LocalReadOnlyToolHarness(
                        this.diagnosticService,
                        this.config.isMaskSensitiveArgs(),
                        new OpsAuditLogger(this.config.getExportDir())));
        this.workerPool = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "capy-worker");
            t.setDaemon(true);
            return t;
        });
        this.aiExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "capy-ai-worker");
            t.setDaemon(true);
            return t;
        });
        this.gcScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "capy-gc-recorder");
            t.setDaemon(true);
            return t;
        });
    }

    public void run() throws IOException {
        Terminal terminal = new DefaultTerminalFactory()
                .setForceTextTerminal(true)
                .createTerminal();
        final Screen screen = new TerminalScreen(terminal);
        screen.startScreen();
        screen.setCursorPosition(null);

        Thread shutdownHook = new Thread(new Runnable() {
            @Override
            public void run() {
                running.set(false);
                try {
                    screen.stopScreen();
                } catch (IOException ignored) {
                } finally {
                    stopOtlpWeb();
                    stopOtlpCapture();
                }
            }
        }, "capy-term-cleanup");
        Runtime.getRuntime().addShutdownHook(shutdownHook);

        // 启动后异步扫描本地 Java 进程，若指定了 --pid 或 --jstack-file 自动初始化
        submitProcessScan(true);
        startGcBackgroundLoop();
        otlpReportExecutor.scheduleWithFixedDelay(this::refreshOtlpWebReport, 0, 15, TimeUnit.SECONDS);

        try {
            while (running.get()) {
                screen.doResizeIfNecessary();
                renderFrame(screen);

                KeyStroke key = screen.pollInput();
                if (key == null) {
                    try {
                        Thread.sleep(50L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                    continue;
                }
                handleKey(key);
                // 连续消费队列中的按键避免堆积延迟
                KeyStroke extra;
                while (running.get() && (extra = screen.pollInput()) != null) {
                    handleKey(extra);
                }
            }
        } finally {
            stopOtlpWeb();
            finishOtlpCapture();
            otlpReportExecutor.shutdown();
            cancelActiveAiDiagnosis();
            gcScheduler.shutdownNow();
            aiExecutor.shutdownNow();
            workerPool.shutdownNow();
            try {
                Runtime.getRuntime().removeShutdownHook(shutdownHook);
            } catch (IllegalStateException ignored) {
            }
            screen.stopScreen();
        }
    }

    /**
     * 渲染一帧完整 UI 到指定 RenderCanvas（同时被单元测试调用验证各尺寸渲染安全性）。
     */
    public static void renderToCanvas(RenderCanvas canvas, AppState state) {
        int w = canvas.getWidth();
        int h = canvas.getHeight();
        canvas.fillRect(0, 0, w, h, Theme.BG_BASE);
        if (w < 20 || h < 8) {
            canvas.drawText(0, 0, "终端窗口过小，请放大窗口", Theme.FG_WARN, Theme.BG_BASE, w, true);
            return;
        }

        // 第 0 行：顶栏状态
        canvas.fillRect(0, 0, w, 1, Theme.BG_HEADER);
        JavaProcessInfo proc = state.getSelectedProcess();
        String prefix = " Capy 终端诊断台 | ";
        String targetStr = proc == null
                ? "[未锁定目标]"
                : ("★ 已锁定 PID:" + proc.getPid() + " " + proc.getAppName()
                + " CPU:" + FormatUtils.formatPercent(proc.getCpuPercent())
                + " RSS:" + FormatUtils.formatKb(proc.getRssKb()));
        String badges = (state.isReadOnlyMode() ? " [只读降级模式]" : "")
                + (state.isGcRecording() ? " [GC录制中]" : "");
        String statusText = proc == null ? targetStr : (targetStr + badges);
        OtlpReceiver receiver = state.getOtlpReceiver();
        if (receiver != null && receiver.isRunning()) {
            statusText = "[遥测采集中] " + statusText;
        }
        String topRight = OsDetector.getOsType().getDisplayName() + " " + OsDetector.getOsArch() + " ";
        int rightW = Math.min(20, DisplayWidthUtils.displayWidth(topRight));
        int maxLeftW = Math.max(1, w - rightW - 1);
        int prefixW = DisplayWidthUtils.displayWidth(prefix);
        canvas.drawText(0, 0, prefix, Theme.FG_PRIMARY, Theme.BG_HEADER, maxLeftW, true);
        int remainW = maxLeftW - prefixW;
        if (remainW > 0) {
            canvas.drawText(prefixW, 0, statusText,
                    proc == null ? Theme.FG_MUTED : Theme.FG_SUCCESS,
                    Theme.BG_HEADER, remainW, proc != null);
        }
        if (w > rightW + 4) {
            canvas.drawText(w - rightW, 0, topRight, Theme.FG_ACCENT, Theme.BG_HEADER, rightW, false);
        }

        // 第 1 行：10 个标签页导航栏（宽屏全部平铺，窄屏自动平移保证当前选中标签完整可见）
        renderTabBar(canvas, state.getActiveTab(), w);

        // 中部主内容区 (第 2 行 至 h-2)
        int bodyY = 2;
        int bodyH = Math.max(4, h - 3);
        int tab = state.getActiveTab();
        if (tab == 0) {
            ProcessListView.render(canvas, state, 0, bodyY, w, bodyH);
        } else if (tab == 1) {
            RiskInspectionView.render(canvas, state, 0, bodyY, w, bodyH);
        } else if (tab == 2) {
            JStackView.render(canvas, state, 0, bodyY, w, bodyH);
        } else if (tab == 3) {
            HotThreadView.render(canvas, state, 0, bodyY, w, bodyH);
        } else if (tab == 4) {
            LockAnalysisView.render(canvas, state, 0, bodyY, w, bodyH);
        } else if (tab == 5) {
            StackDiffView.render(canvas, state, 0, bodyY, w, bodyH);
        } else if (tab == 6) {
            GcMonitorView.render(canvas, state, 0, bodyY, w, bodyH);
        } else if (tab == 7) {
            NetworkView.render(canvas, state, 0, bodyY, w, bodyH);
        } else if (tab == 8) {
            HeapHistogramView.render(canvas, state, 0, bodyY, w, bodyH);
        } else if (tab == 9) {
            HostTuningView.render(canvas, state, 0, bodyY, w, bodyH);
        }

        // 底部第 h-1 行：快捷键提示 + 加载中 / Toast 状态
        int footerY = h - 1;
        canvas.fillRect(0, footerY, w, 1, Theme.BG_HEADER);
        String toast = state.getActiveToast();
        if (!toast.isEmpty()) {
            canvas.drawPaddedText(0, footerY, " " + toast, Theme.FG_SUCCESS, Theme.BG_TOAST, w, true);
        } else if (state.isBusyLoading()) {
            canvas.drawPaddedText(0, footerY, " [采集中] " + state.getBusyLabel() + " ...",
                    Theme.FG_WARN, Theme.BG_HEADER, w, true);
        } else {
            canvas.drawText(0, footerY,
                    " ←/→或0-9:切页  O:遥测  r:刷新  e:导出  I:AI诊断  C:AI对话  ?:帮助  q:退出",
                    Theme.FG_MUTED, Theme.BG_HEADER, w, false);
        }

        // 浮层弹窗
        HelpAndExportModal.render(canvas, state);
    }

    public static int nextTabIndex(int current, int delta) {
        int total = AppState.TAB_TITLES.length;
        return ((current + delta) % total + total) % total;
    }

    private static void renderTabBar(RenderCanvas canvas, int activeTab, int w) {
        canvas.fillRect(0, 1, w, 1, Theme.BG_BASE);
        int n = AppState.TAB_TITLES.length;
        String[] labels = new String[n];
        int[] widths = new int[n];
        for (int i = 0; i < n; i++) {
            labels[i] = " " + AppState.TAB_TITLES[i] + " ";
            widths[i] = DisplayWidthUtils.displayWidth(labels[i]);
        }

        int startIdx = 0;
        while (startIdx < activeTab) {
            int used = (startIdx > 0 ? 2 : 0);
            for (int i = startIdx; i <= activeTab; i++) {
                used += widths[i] + 1;
            }
            int reserveRight = activeTab < n - 1 ? 2 : 0;
            if (used + reserveRight <= w) {
                break;
            }
            startIdx++;
        }

        int tabX = 0;
        if (startIdx > 0) {
            canvas.drawText(0, 1, "‹", Theme.FG_ACCENT, Theme.BG_BASE, 1, true);
            tabX = 2;
        }

        int lastDrawn = startIdx - 1;
        for (int i = startIdx; i < n && tabX < w; i++) {
            int avail = w - tabX - (i < n - 1 ? 2 : 0);
            if (avail <= 0) {
                break;
            }
            boolean active = (i == activeTab);
            canvas.drawText(tabX, 1, labels[i],
                    active ? Theme.FG_PRIMARY : Theme.FG_MUTED,
                    active ? Theme.BG_TAB_ACTIVE : Theme.BG_BASE,
                    avail, active);
            tabX += widths[i] + 1;
            lastDrawn = i;
        }

        if (lastDrawn < n - 1 && w >= 2) {
            canvas.drawText(w - 1, 1, "›", Theme.FG_ACCENT, Theme.BG_BASE, 1, true);
        }
    }

    private void renderFrame(Screen screen) throws IOException {
        TerminalSize size = screen.getTerminalSize();
        RenderCanvas canvas = new RenderCanvas(
                screen.newTextGraphics(), size.getColumns(), size.getRows());
        renderToCanvas(canvas, state);
        screen.refresh();
    }

    private void handleKey(KeyStroke key) {
        if (key.getKeyType() == KeyType.EOF) {
            running.set(false);
            return;
        }
        if (key.isCtrlDown() && key.getKeyType() == KeyType.Character
                && Character.toLowerCase(key.getCharacter()) == 'c') {
            running.set(false);
            return;
        }

        if (state.getActiveModal() != AppState.ModalType.NONE) {
            handleModalKey(key);
            return;
        }

        KeyType kt = key.getKeyType();
        if (kt == KeyType.Tab) {
            state.setDetailFocus(!state.isDetailFocus());
            return;
        }
        if (kt == KeyType.ArrowLeft) {
            switchToTab(nextTabIndex(state.getActiveTab(), -1));
            return;
        }
        if (kt == KeyType.ArrowRight) {
            switchToTab(nextTabIndex(state.getActiveTab(), 1));
            return;
        }
        if (kt == KeyType.ArrowUp) {
            moveCursor(-1);
            return;
        }
        if (kt == KeyType.ArrowDown) {
            moveCursor(1);
            return;
        }
        if (kt == KeyType.PageUp) {
            moveCursor(-8);
            return;
        }
        if (kt == KeyType.PageDown) {
            moveCursor(8);
            return;
        }
        if (kt == KeyType.Enter) {
            handleEnter();
            return;
        }
        if (kt != KeyType.Character || key.getCharacter() == null) {
            return;
        }

        char ch = key.getCharacter();
        if (ch >= '1' && ch <= '9') {
            switchToTab(ch - '1');
            return;
        }
        if (ch == '0') {
            switchToTab(9);
            return;
        }
        if (ch == '[') {
            switchToTab(nextTabIndex(state.getActiveTab(), -1));
            return;
        }
        if (ch == ']') {
            switchToTab(nextTabIndex(state.getActiveTab(), 1));
            return;
        }
        if (ch == 'I') {
            openAiDiagnosisForCurrentTarget();
            return;
        }
        if (ch == 'C') {
            openAiFreeChat();
            return;
        }
        if (ch == 'O') {
            state.setActiveModal(AppState.ModalType.OTLP_CAPTURE);
            return;
        }
        char lower = Character.toLowerCase(ch);
        if (lower == 'h') {
            switchToTab(nextTabIndex(state.getActiveTab(), -1));
            return;
        }
        if (lower == 'l') {
            switchToTab(nextTabIndex(state.getActiveTab(), 1));
            return;
        }
        if (lower == 'k') {
            moveCursor(-1);
            return;
        }
        if (lower == 'j') {
            moveCursor(1);
            return;
        }
        if (lower == 'q') {
            running.set(false);
            return;
        }
        if (ch == '?') {
            state.setActiveModal(AppState.ModalType.HELP);
            return;
        }
        if (lower == 'e') {
            if (state.getActiveTab() == 9) {
                triggerHostTuningExport();
            } else if (state.getSelectedProcess() == null) {
                state.showToast("请先在 [1] 应用发现 页锁定一个进程再导出报告", 2500L);
            } else {
                state.setActiveModal(AppState.ModalType.EXPORT);
            }
            return;
        }
        if (lower == 'r') {
            refreshCurrentTab();
            return;
        }

        handleTabSpecificKey(ch, lower);
    }

    private void handleModalKey(KeyStroke key) {
        AppState.ModalType modal = state.getActiveModal();
        KeyType kt = key.getKeyType();
        if (kt == KeyType.Escape) {
            if (modal == AppState.ModalType.AI_CHAT && state.isAiChatHistoryView()) {
                state.setAiChatHistoryView(false);
                return;
            }
            if (modal == AppState.ModalType.AI_DIAGNOSIS || modal == AppState.ModalType.AI_CHAT) {
                PendingToolApproval pending = getActivePendingApproval(modal);
                if (pending != null && !pending.isResolved()) {
                    denyPendingApproval(pending);
                    return;
                }
                if (modal == AppState.ModalType.AI_CHAT) {
                    saveCurrentChatDraft();
                    state.setAiChatHistoryView(false);
                }
                cancelActiveAiDiagnosis();
                state.setAiInputFocused(false);
            }
            state.setActiveModal(AppState.ModalType.NONE);
            return;
        }
        if (modal == AppState.ModalType.AI_DIAGNOSIS || modal == AppState.ModalType.AI_CHAT) {
            handleAiModalKey(modal, key);
            return;
        }
        if (modal == AppState.ModalType.OTLP_CAPTURE) {
            if (kt == KeyType.Enter) {
                toggleOtlpCapture();
            } else if (kt == KeyType.Tab) {
                state.toggleOtlpArguments();
            } else if (kt == KeyType.Character && key.getCharacter() != null) {
                char c = Character.toLowerCase(key.getCharacter());
                if (c == 'w') {
                    exportOtlpAgentArguments();
                } else if (c == 'r') {
                    exportOtlpReport(state.getOtlpReceiver());
                } else if (c == 'b') {
                    toggleOtlpWeb();
                }
            }
            return;
        }
        if (modal == AppState.ModalType.HELP) {
            if (kt == KeyType.Enter || (kt == KeyType.Character && Character.toLowerCase(key.getCharacter()) == 'q')) {
                state.setActiveModal(AppState.ModalType.NONE);
            }
            return;
        }
        if (modal == AppState.ModalType.EXPORT) {
            if (kt == KeyType.Enter) {
                state.setActiveModal(AppState.ModalType.NONE);
                triggerHtmlExport();
            } else if (kt == KeyType.Character && key.getCharacter() != null) {
                char c = Character.toLowerCase(key.getCharacter());
                if (c == 'm') {
                    state.setExportFullMode(!state.isExportFullMode());
                } else if (c == 'k') {
                    state.setExportMaskSensitive(!state.isExportMaskSensitive());
                }
            }
            return;
        }

        // 输入类弹窗
        if (kt == KeyType.Backspace) {
            String cur = state.getInputBuffer();
            if (!cur.isEmpty()) {
                state.setInputBuffer(cur.substring(0, cur.length() - 1));
            }
        } else if (kt == KeyType.Enter) {
            String value = state.getInputBuffer().trim();
            state.setActiveModal(AppState.ModalType.NONE);
            if (modal == AppState.ModalType.INPUT_FILTER) {
                applyFilterInput(value);
            } else if (modal == AppState.ModalType.INPUT_OFFLINE_JSTACK) {
                triggerOfflineJstackImport(value);
            } else if (modal == AppState.ModalType.INPUT_PORT) {
                applyManualPortInput(value);
            }
        } else if (kt == KeyType.Character && key.getCharacter() != null) {
            char c = key.getCharacter();
            if (c >= 32) {
                state.setInputBuffer(state.getInputBuffer() + c);
            }
        }
    }

    private synchronized void toggleOtlpCapture() {
        if (!running.get()) {
            return;
        }
        OtlpReceiver current = state.getOtlpReceiver();
        if (current != null && current.isRunning()) {
            finishOtlpCapture();
            return;
        }
        try {
            Path agent = OtlpAgentArguments.getAgentPath();
            OtlpReceiver receiver = new OtlpReceiver(config.getOtlpPort(), Paths.get(config.getExportDir()), null);
            receiver.start();
            state.setOtlpCapture(receiver, OtlpAgentArguments.forReceiver(receiver, agent));
            if (!Files.isRegularFile(agent)) {
                state.showToast("请将 opentelemetry-javaagent.jar 放在 capy.jar 同一目录", 5000L);
            }
        } catch (IOException | URISyntaxException e) {
            state.showToast("无法启动遥测接收端：" + e.getMessage(), 5000L);
        }
    }

    private synchronized void stopOtlpCapture() {
        OtlpReceiver receiver = state.getOtlpReceiver();
        if (receiver != null) {
            receiver.close();
        }
    }

    private synchronized void finishOtlpCapture() {
        OtlpReceiver receiver = state.getOtlpReceiver();
        if (receiver != null && receiver.isRunning()) {
            receiver.close();
            exportOtlpReport(receiver);
        }
    }

    private void exportOtlpReport(OtlpReceiver receiver) {
        if (receiver == null) {
            return;
        }
        state.showToast("正在生成遥测报告…", 3000L);
        otlpReportExecutor.submit(() -> writeOtlpReport(receiver, true));
    }

    private synchronized void toggleOtlpWeb() {
        if (otlpWebServer != null) {
            stopOtlpWeb();
        } else if (running.get()) {
            try {
                otlpWebServer = new OtlpWebServer(config.getOtlpWebPort(), state::getOtlpReceiver);
                state.setOtlpWebUrl(otlpWebServer.getUrl());
                otlpReportExecutor.submit(this::refreshOtlpWebReport);
            } catch (IOException e) {
                state.showToast("无法启动遥测 Web 服务：" + e.getMessage(), 6000L);
            }
        }
    }

    private synchronized void stopOtlpWeb() {
        OtlpWebServer server = otlpWebServer;
        if (server != null) {
            otlpWebServer = null;
            state.setOtlpWebUrl("");
            server.close();
        }
    }

    private void refreshOtlpWebReport() {
        OtlpReceiver receiver = state.getOtlpReceiver();
        if (otlpWebServer == null || receiver == null) {
            return;
        }
        long revision = reportRevision(receiver);
        if (revision > 0 && (receiver != lastReportCapture || revision != lastReportRevision
                || !Files.isRegularFile(receiver.getCaptureDirectory().resolve("analysis.html")))) {
            writeOtlpReport(receiver, false);
        }
    }

    private void writeOtlpReport(OtlpReceiver receiver, boolean notify) {
        long revision = reportRevision(receiver);
        try {
            Path report = OtlpReportExporter.export(receiver.getCaptureDirectory());
            lastReportCapture = receiver;
            lastReportRevision = revision;
            if (state.getOtlpReceiver() == receiver) {
                state.setOtlpReport(report);
                if (notify) {
                    state.showToast("遥测报告已保存到采集目录的 analysis.html", 5000L);
                }
            }
        } catch (IOException e) {
            if (state.getOtlpReceiver() == receiver) {
                state.showToast("生成遥测报告失败：" + e.getMessage(), 6000L);
            }
        }
    }

    private static long reportRevision(OtlpReceiver receiver) {
        OtlpReceiver.CaptureStatus capture = receiver.getCaptureStatus();
        return capture.spanCount + capture.metricCount;
    }

    private void exportOtlpAgentArguments() {
        OtlpReceiver receiver = state.getOtlpReceiver();
        if (receiver == null || !receiver.isRunning()) {
            return;
        }
        Path file = receiver.getCaptureDirectory().resolve("agent-args.txt");
        try {
            String arguments = String.join(" ", state.getOtlpAgentArguments()) + System.lineSeparator();
            Files.write(file, arguments.getBytes(StandardCharsets.UTF_8));
            state.showToast("Agent 参数已保存到采集目录的 agent-args.txt", 4000L);
        } catch (IOException e) {
            state.showToast("保存 Agent 参数失败：" + e.getMessage(), 5000L);
        }
    }

    private void handleTabSpecificKey(char ch, char lower) {
        int tab = state.getActiveTab();
        if (ch == '/' && (tab == 0 || tab == 2 || tab == 7)) {
            String cur = tab == 0 ? state.getProcessFilter()
                    : (tab == 2 ? state.getJstackFilter() : state.getNetworkFilter());
            state.setInputBuffer(cur);
            state.setActiveModal(AppState.ModalType.INPUT_FILTER);
            return;
        }
        if (tab == 0 && lower == 's') {
            state.setProcessSortMode(state.getProcessSortMode().next());
            state.setProcessCursor(0);
        } else if (tab == 2) {
            if (lower == 'v') {
                state.setJstackPoolSubView(!state.isJstackPoolSubView());
                state.setJstackCursor(0);
            } else if (lower == 'f') {
                cycleJstackStateFilter();
            } else if (lower == 'a' && state.getThreadDump() != null) {
                ThreadDumpSnapshot snap = state.getThreadDump();
                List<ThreadDumpSnapshot> pool = state.getDiffPoolCopy();
                pool.add(snap);
                StackDiffResult diff = pool.size() >= 2 ? StackDiffAnalyzer.analyze(pool) : null;
                state.addDiffSnapshot(snap, diff);
                state.showToast("已将当前 JStack 快照加入对比池（共 " + pool.size() + " 帧）", 2500L);
            } else if (lower == 'i') {
                state.setInputBuffer("");
                state.setActiveModal(AppState.ModalType.INPUT_OFFLINE_JSTACK);
            }
        } else if (tab == 4 && lower == 'a') {
            state.setLockShowConditionWaits(!state.isLockShowConditionWaits());
            state.setLockCursor(0);
        } else if (tab == 5) {
            if (lower == 'c') {
                triggerMultiStackCapture();
            } else if (lower == 's') {
                triggerSingleAppendCapture();
            } else if (lower == 'v') {
                state.setDiffHotMethodSubView(!state.isDiffHotMethodSubView());
                state.setDiffCursor(0);
            } else if (lower == 'x') {
                state.clearDiffPool();
                state.showToast("已清空堆栈对比池", 2000L);
            } else if (lower == 'i') {
                state.setInputBuffer("");
                state.setActiveModal(AppState.ModalType.INPUT_OFFLINE_JSTACK);
            }
        } else if (tab == 6) {
            if (ch == ' ') {
                if (state.getSelectedProcess() != null) {
                    boolean next = !state.isGcRecording();
                    state.setGcRecording(next);
                    state.showToast(next ? "已开启 GC 后台持续录制（切页不中断）" : "已暂停 GC 后台录制", 2500L);
                }
            } else if (lower == 'x') {
                state.clearGcSamples();
                state.showToast("已清空 GC 采样历史", 2000L);
            }
        } else if (tab == 7) {
            if (lower == 'v') {
                state.setNetworkSubView(state.getNetworkSubView() + 1);
            } else if (lower == 'p') {
                state.setInputBuffer(state.getManualPort() == null ? "" : String.valueOf(state.getManualPort()));
                state.setActiveModal(AppState.ModalType.INPUT_PORT);
            }
        } else if (tab == 8 && lower == 'd') {
            state.setHeapDiffSubView(!state.isHeapDiffSubView());
            state.setHeapCursor(0);
        }
    }

    private void switchToTab(int tabIdx) {
        state.setActiveTab(tabIdx);
        if (tabIdx == 9) {
            if (state.getHostTuningReport() == null) {
                triggerHostTuningAnalysis();
            }
            return;
        }
        if (state.getSelectedProcess() == null && tabIdx != 0) {
            state.showToast("请先在 [1] 应用发现 页锁定目标进程", 2000L);
            return;
        }
        // 首次进页若无数据则自动采一次（共享 JStack 快照，避免切页反复触发 Safepoint）
        if (tabIdx == 1 && state.getRiskResult() == null) {
            triggerRiskInspection();
        } else if ((tabIdx == 2 || tabIdx == 4) && state.getThreadDump() == null && !state.isReadOnlyMode()) {
            triggerJstackCapture();
        } else if (tabIdx == 3 && state.getHotThreadReport() == null) {
            triggerHotThreadCapture();
        } else if (tabIdx == 6 && state.getGcSamplesCopy().isEmpty()) {
            triggerSingleGcSample();
        } else if (tabIdx == 7 && state.getNetworkResult() == null) {
            triggerNetworkCapture();
        }
    }

    private void refreshCurrentTab() {
        int tab = state.getActiveTab();
        if (tab == 0) {
            submitProcessScan(false);
        } else if (tab == 1) {
            triggerRiskInspection();
        } else if (tab == 2 || tab == 4) {
            triggerJstackCapture();
        } else if (tab == 3) {
            triggerHotThreadCapture();
        } else if (tab == 5) {
            triggerMultiStackCapture();
        } else if (tab == 6) {
            triggerSingleGcSample();
        } else if (tab == 7) {
            triggerNetworkCapture();
        } else if (tab == 8) {
            triggerManualHeapHistogram();
        } else if (tab == 9) {
            triggerHostTuningAnalysis();
        }
    }

    /**
     * 切换指定目标进程的锁定状态，保持当前视图不自动跳转。
     *
     * @return true 表示切换后处于已锁定状态，false 表示已取消锁定或参数无效
     */
    public static boolean toggleTargetLock(AppState state, JavaProcessInfo proc) {
        if (state == null || proc == null) {
            return false;
        }
        if (state.isTargetLocked(proc.getPid())) {
            state.unlockTargetProcess();
            state.showToast("已取消锁定: " + proc.getAppName() + " (PID " + proc.getPid() + ")", 2500L);
            return false;
        }
        state.lockTargetProcess(proc);
        state.showToast("已锁定目标: " + proc.getAppName() + " (PID " + proc.getPid()
                + ") | 按 2-9 或 → 切诊断页，I 触发 AI 诊断", 3500L);
        return true;
    }

    private void handleEnter() {
        int tab = state.getActiveTab();
        if (tab == 0) {
            List<JavaProcessInfo> list = ViewUtils.filterAndSortProcesses(state);
            if (!list.isEmpty()) {
                JavaProcessInfo proc = list.get(Math.min(state.getProcessCursor(), list.size() - 1));
                if (toggleTargetLock(state, proc)) {
                    triggerDeepResourceIfNeeded(proc);
                }
            }
        } else if (tab == 1 && state.getRiskResult() != null) {
            List<RiskItem> items = state.getRiskResult().getItems();
            if (!items.isEmpty()) {
                RiskItem sel = items.get(Math.min(state.getRiskCursor(), items.size() - 1));
                switchToTab(sel.getTargetTabIndex());
            }
        } else if (tab == 9 && state.getHostTuningReport() != null) {
            List<VmTuningEvaluation> evals = state.getHostTuningReport().getVmEvaluations();
            if (!evals.isEmpty()) {
                VmTuningEvaluation ev = evals.get(Math.min(state.getTuningCursor(), evals.size() - 1));
                if (ev.getProcess() != null) {
                    toggleTargetLock(state, ev.getProcess());
                }
            }
        }
    }

    private void moveCursor(int delta) {
        int tab = state.getActiveTab();
        if (state.isDetailFocus()) {
            if (tab == 0) {
                state.setProcessDetailScroll(state.getProcessDetailScroll() + delta);
            } else if (tab == 1) {
                state.setRiskDetailScroll(state.getRiskDetailScroll() + delta);
            } else if (tab == 2) {
                state.setJstackDetailScroll(state.getJstackDetailScroll() + delta);
            } else if (tab == 3) {
                state.setHotDetailScroll(state.getHotDetailScroll() + delta);
            } else if (tab == 4) {
                state.setLockDetailScroll(state.getLockDetailScroll() + delta);
            } else if (tab == 5) {
                state.setDiffDetailScroll(state.getDiffDetailScroll() + delta);
            } else if (tab == 9) {
                state.setTuningDetailScroll(state.getTuningDetailScroll() + delta);
            }
            return;
        }
        if (tab == 0) {
            List<JavaProcessInfo> list = ViewUtils.filterAndSortProcesses(state);
            int next = Math.max(0, Math.min(Math.max(0, list.size() - 1), state.getProcessCursor() + delta));
            state.setProcessCursor(next);
            state.setProcessDetailScroll(0);
            if (!list.isEmpty()) {
                triggerDeepResourceIfNeeded(list.get(next));
            }
        } else if (tab == 1 && state.getRiskResult() != null) {
            int max = Math.max(0, state.getRiskResult().getItems().size() - 1);
            state.setRiskCursor(Math.max(0, Math.min(max, state.getRiskCursor() + delta)));
            state.setRiskDetailScroll(0);
        } else if (tab == 2) {
            state.setJstackCursor(Math.max(0, state.getJstackCursor() + delta));
            state.setJstackDetailScroll(0);
        } else if (tab == 3) {
            state.setHotCursor(Math.max(0, state.getHotCursor() + delta));
            state.setHotDetailScroll(0);
        } else if (tab == 4) {
            state.setLockCursor(Math.max(0, state.getLockCursor() + delta));
            state.setLockDetailScroll(0);
        } else if (tab == 5) {
            state.setDiffCursor(Math.max(0, state.getDiffCursor() + delta));
            state.setDiffDetailScroll(0);
        } else if (tab == 6) {
            int max = Math.max(0, state.getGcSamplesCopy().size() - 1);
            state.setGcCursor(Math.max(0, Math.min(max, state.getGcCursor() + delta)));
        } else if (tab == 7) {
            state.setNetworkCursor(Math.max(0, state.getNetworkCursor() + delta));
        } else if (tab == 8) {
            state.setHeapCursor(Math.max(0, state.getHeapCursor() + delta));
        } else if (tab == 9 && state.getHostTuningReport() != null) {
            int max = Math.max(0, state.getHostTuningReport().getVmEvaluations().size() - 1);
            state.setTuningCursor(Math.max(0, Math.min(max, state.getTuningCursor() + delta)));
            state.setTuningDetailScroll(0);
        }
    }

    private void cycleJstackStateFilter() {
        ThreadInfo.ThreadState cur = state.getJstackStateFilter();
        ThreadInfo.ThreadState next;
        if (cur == null) {
            next = ThreadInfo.ThreadState.RUNNABLE;
        } else if (cur == ThreadInfo.ThreadState.RUNNABLE) {
            next = ThreadInfo.ThreadState.BLOCKED;
        } else if (cur == ThreadInfo.ThreadState.BLOCKED) {
            next = ThreadInfo.ThreadState.WAITING;
        } else if (cur == ThreadInfo.ThreadState.WAITING) {
            next = ThreadInfo.ThreadState.TIMED_WAITING;
        } else {
            next = null;
        }
        state.setJstackStateFilter(next);
        state.setJstackCursor(0);
    }

    private void applyFilterInput(String val) {
        int tab = state.getActiveTab();
        if (tab == 0) {
            state.setProcessFilter(val);
            state.setProcessCursor(0);
        } else if (tab == 2) {
            state.setJstackFilter(val);
            state.setJstackCursor(0);
        } else if (tab == 7) {
            state.setNetworkFilter(val);
            state.setNetworkCursor(0);
        }
    }

    private void applyManualPortInput(String val) {
        if (val.isEmpty()) {
            state.setManualPort(null);
            state.showToast("已清除手动端口过滤", 2000L);
        } else {
            try {
                int p = Integer.parseInt(val);
                if (p > 0 && p <= 65535) {
                    state.setManualPort(p);
                    state.showToast("已设置过滤端口: " + p, 2000L);
                } else {
                    state.showToast("端口号必须在 1~65535 之间", 2500L);
                    return;
                }
            } catch (NumberFormatException e) {
                state.showToast("无效端口号: " + val, 2500L);
                return;
            }
        }
        triggerNetworkCapture();
    }

    // ---- 后台异步任务提交 ----

    private void submitProcessScan(final boolean initialBoot) {
        workerPool.submit(new Runnable() {
            @Override
            public void run() {
                state.setBusyLoading(true, "正在扫描本地 Java 进程");
                try {
                    List<JavaProcessInfo> list = diagnosticService.getProcessCollector().listJavaProcesses();
                    state.setProcessList(list);
                    if (initialBoot && config.getInitialPid() != null) {
                        for (int i = 0; i < list.size(); i++) {
                            if (list.get(i).getPid() == config.getInitialPid().intValue()) {
                                state.lockTargetProcess(list.get(i));
                                state.setProcessCursor(i);
                                break;
                            }
                        }
                        if (!config.getJstackFiles().isEmpty() && state.getSelectedProcess() != null) {
                            loadOfflineFilesInternal(state.getSelectedProcess().getPid(), config.getJstackFiles());
                        }
                        if (state.getSelectedProcess() != null) {
                            state.setActiveTab(1);
                            triggerRiskInspection();
                        }
                    } else if (!list.isEmpty()) {
                        JavaProcessInfo first = list.get(Math.min(state.getProcessCursor(), list.size() - 1));
                        triggerDeepResourceIfNeeded(first);
                    }
                } finally {
                    state.setBusyLoading(false, "");
                }
            }
        });
    }

    private void triggerDeepResourceIfNeeded(final JavaProcessInfo proc) {
        if (proc == null || state.getDeepLoadedPid() == proc.getPid()) {
            return;
        }
        workerPool.submit(new Runnable() {
            @Override
            public void run() {
                ProcessDeepResource deep = diagnosticService.getProcessCollector().collectDeepResource(
                        proc,
                        diagnosticService.getGcCollector(),
                        diagnosticService.getNetworkCollector(),
                        state.getManualPort());
                if (deep != null) {
                    state.setSelectedDeepResource(deep);
                }
            }
        });
    }

    private void triggerRiskInspection() {
        final JavaProcessInfo proc = state.getSelectedProcess();
        if (proc == null) {
            return;
        }
        workerPool.submit(new Runnable() {
            @Override
            public void run() {
                state.setBusyLoading(true, "正在执行一键 VM 全维度风险体检");
                try {
                    DiagnosticReport rep = diagnosticService.runInspection(
                            proc,
                            false,
                            state.isExportMaskSensitive(),
                            state.getManualPort(),
                            state.getThreadDump(),
                            state.getHotThreadReport(),
                            state.getDiffPoolCopy(),
                            state.getGcSamplesCopy(),
                            state.getGcSourceDescription(),
                            state.getNetworkResult(),
                            state.getHeapSnapshot(),
                            state.getHeapDiffResult());
                    if (rep.getDeepResource() != null) {
                        state.setSelectedDeepResource(rep.getDeepResource());
                    }
                    if (rep.getThreadDump() != null) {
                        state.setThreadDump(rep.getThreadDump());
                        state.setLockAnalysis(rep.getLockAnalysis());
                    }
                    if (rep.getHotThreadReport() != null) {
                        state.setHotThreadReport(rep.getHotThreadReport());
                    }
                    if (!rep.getGcSamples().isEmpty() && state.getGcSamplesCopy().isEmpty()) {
                        state.appendGcPoints(rep.getGcSamples(),
                                rep.getGcSummary() != null ? rep.getGcSummary().getSourceDescription() : "");
                    }
                    if (rep.getNetworkResult() != null) {
                        state.setNetworkResult(rep.getNetworkResult());
                    }
                    RiskDiagnosisResult risk = rep.getRiskDiagnosis();
                    state.setRiskResult(risk);
                    if (risk != null) {
                        state.showToast("体检完成: " + risk.getHealthScore() + "分 ("
                                + risk.getCriticalCount() + "严重 / " + risk.getWarningCount() + "警告)", 3000L);
                    }
                } finally {
                    state.setBusyLoading(false, "");
                }
            }
        });
    }

    private void triggerJstackCapture() {
        final JavaProcessInfo proc = state.getSelectedProcess();
        if (proc == null) {
            return;
        }
        workerPool.submit(new Runnable() {
            @Override
            public void run() {
                state.setBusyLoading(true, "正在采集 JStack 线程快照");
                try {
                    com.capy.collector.ThreadDumpCollector.DumpCollectResult res =
                            diagnosticService.getThreadDumpCollector().capture(proc);
                    if (res.isSuccess()) {
                        state.setThreadDump(res.getSnapshot());
                        state.setLockAnalysis(LockAnalyzer.analyze(res.getSnapshot()));
                        state.showToast("JStack 采样成功 (" + res.getSnapshot().getTotalThreads() + " 线程)", 2500L);
                    } else {
                        state.showToast(res.getErrorMessage(), 3500L);
                    }
                } finally {
                    state.setBusyLoading(false, "");
                }
            }
        });
    }

    private void triggerOfflineJstackImport(final String pathInput) {
        final JavaProcessInfo proc = state.getSelectedProcess();
        if (proc == null || pathInput.isEmpty()) {
            return;
        }
        workerPool.submit(new Runnable() {
            @Override
            public void run() {
                state.setBusyLoading(true, "正在导入只读离线堆栈文件");
                try {
                    List<String> paths = Arrays.asList(pathInput.split(","));
                    loadOfflineFilesInternal(proc.getPid(), paths);
                } finally {
                    state.setBusyLoading(false, "");
                }
            }
        });
    }

    private void loadOfflineFilesInternal(int pid, List<String> paths) {
        try {
            List<ThreadDumpSnapshot> snaps = diagnosticService.getThreadDumpCollector().loadFromFiles(pid, paths);
            if (snaps.isEmpty()) {
                state.showToast("未能从文件中解析出有效 JStack 线程数据", 3000L);
                return;
            }
            for (int i = 0; i < snaps.size(); i++) {
                ThreadDumpSnapshot s = snaps.get(i);
                List<ThreadDumpSnapshot> pool = state.getDiffPoolCopy();
                pool.add(s);
                StackDiffResult diff = pool.size() >= 2 ? StackDiffAnalyzer.analyze(pool) : null;
                state.addDiffSnapshot(s, diff);
                state.setThreadDump(s);
                state.setLockAnalysis(LockAnalyzer.analyze(s));
            }
            state.showToast("已成功导入 " + snaps.size() + " 份离线堆栈快照", 3000L);
        } catch (IOException e) {
            state.showToast("导入失败: " + e.getMessage(), 3500L);
        }
    }

    private void triggerHotThreadCapture() {
        final JavaProcessInfo proc = state.getSelectedProcess();
        if (proc == null) {
            return;
        }
        workerPool.submit(new Runnable() {
            @Override
            public void run() {
                state.setBusyLoading(true, "正在采样 CPU 热点线程 (约 1s)");
                try {
                    state.setHotThreadReport(diagnosticService.getHotThreadCollector().collect(
                            proc, state.getThreadDump()));
                } finally {
                    state.setBusyLoading(false, "");
                }
            }
        });
    }

    private void triggerSingleAppendCapture() {
        final JavaProcessInfo proc = state.getSelectedProcess();
        if (proc == null) {
            return;
        }
        workerPool.submit(new Runnable() {
            @Override
            public void run() {
                state.setBusyLoading(true, "正在追加 1 帧堆栈快照");
                try {
                    com.capy.collector.ThreadDumpCollector.DumpCollectResult res =
                            diagnosticService.getThreadDumpCollector().capture(proc);
                    if (res.isSuccess()) {
                        state.setThreadDump(res.getSnapshot());
                        state.setLockAnalysis(LockAnalyzer.analyze(res.getSnapshot()));
                        List<ThreadDumpSnapshot> pool = state.getDiffPoolCopy();
                        pool.add(res.getSnapshot());
                        StackDiffResult diff = pool.size() >= 2 ? StackDiffAnalyzer.analyze(pool) : null;
                        state.addDiffSnapshot(res.getSnapshot(), diff);
                        state.showToast("对比池已更新至 " + pool.size() + " 帧", 2500L);
                    } else {
                        state.showToast(res.getErrorMessage(), 3500L);
                    }
                } finally {
                    state.setBusyLoading(false, "");
                }
            }
        });
    }

    private void triggerMultiStackCapture() {
        final JavaProcessInfo proc = state.getSelectedProcess();
        if (proc == null) {
            return;
        }
        workerPool.submit(new Runnable() {
            @Override
            public void run() {
                int count = config.getDiffCount();
                state.setBusyLoading(true, "正在连续采集 " + count + " 帧堆栈对比");
                try {
                    for (int i = 0; i < count; i++) {
                        if (i > 0) {
                            Thread.sleep(config.getDiffIntervalMs());
                        }
                        com.capy.collector.ThreadDumpCollector.DumpCollectResult res =
                                diagnosticService.getThreadDumpCollector().capture(proc);
                        if (res.isSuccess()) {
                            state.setThreadDump(res.getSnapshot());
                            state.setLockAnalysis(LockAnalyzer.analyze(res.getSnapshot()));
                            List<ThreadDumpSnapshot> pool = state.getDiffPoolCopy();
                            pool.add(res.getSnapshot());
                            StackDiffResult diff = pool.size() >= 2 ? StackDiffAnalyzer.analyze(pool) : null;
                            state.addDiffSnapshot(res.getSnapshot(), diff);
                        } else {
                            state.showToast(res.getErrorMessage(), 3500L);
                            break;
                        }
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    state.setBusyLoading(false, "");
                }
            }
        });
    }

    private void triggerSingleGcSample() {
        final JavaProcessInfo proc = state.getSelectedProcess();
        if (proc == null) {
            return;
        }
        workerPool.submit(new Runnable() {
            @Override
            public void run() {
                state.setBusyLoading(true, "正在采集 GC 状态");
                try {
                    GcCollector.GcCollectResult res = diagnosticService.getGcCollector().collectSingle(proc);
                    if (res.isSuccess()) {
                        state.appendGcPoints(res.getLogSeries(), res.getSourceNote());
                    } else {
                        state.showToast(res.getErrorMessage(), 3500L);
                    }
                } finally {
                    state.setBusyLoading(false, "");
                }
            }
        });
    }

    private void startGcBackgroundLoop() {
        gcScheduler.scheduleWithFixedDelay(new Runnable() {
            @Override
            public void run() {
                if (!state.isGcRecording() || state.getSelectedProcess() == null) {
                    return;
                }
                JavaProcessInfo proc = state.getSelectedProcess();
                GcCollector.GcCollectResult res = diagnosticService.getGcCollector().collectSingle(proc);
                if (res.isSuccess() && state.getSelectedProcess() != null
                        && state.getSelectedProcess().getPid() == proc.getPid()) {
                    state.appendGcPoints(res.getLogSeries(), res.getSourceNote());
                }
            }
        }, config.getGcIntervalMs(), config.getGcIntervalMs(), TimeUnit.MILLISECONDS);
    }

    private void triggerNetworkCapture() {
        final JavaProcessInfo proc = state.getSelectedProcess();
        if (proc == null) {
            return;
        }
        workerPool.submit(new Runnable() {
            @Override
            public void run() {
                state.setBusyLoading(true, "正在采集网络连接与四维聚合");
                try {
                    NetworkAnalysisResult net = diagnosticService.getNetworkCollector().collect(
                            proc, state.getManualPort());
                    state.setNetworkResult(net);
                } finally {
                    state.setBusyLoading(false, "");
                }
            }
        });
    }

    private void triggerManualHeapHistogram() {
        final JavaProcessInfo proc = state.getSelectedProcess();
        if (proc == null) {
            return;
        }
        workerPool.submit(new Runnable() {
            @Override
            public void run() {
                state.setBusyLoading(true, "正在安全采集堆对象直方图 (无 :live)");
                try {
                    HeapHistogramSnapshot prev = state.getHeapSnapshot();
                    HeapHistogramSnapshot cur = diagnosticService.getHeapHistogramCollector().capture(proc);
                    HeapDiffResult diff = (prev != null && !prev.getItems().isEmpty() && !cur.getItems().isEmpty())
                            ? HeapHistogramParser.diff(prev, cur)
                            : null;
                    state.setHeapSnapshot(cur, diff);
                    if (!cur.getNote().isEmpty()) {
                        state.showToast(cur.getNote(), 3500L);
                    } else {
                        state.showToast("堆直方图采集完成 (" + cur.getItems().size() + " 类)", 2500L);
                    }
                } finally {
                    state.setBusyLoading(false, "");
                }
            }
        });
    }

    private void triggerHtmlExport() {
        final JavaProcessInfo proc = state.getSelectedProcess();
        if (proc == null) {
            return;
        }
        final boolean full = state.isExportFullMode();
        final boolean mask = state.isExportMaskSensitive();
        workerPool.submit(new Runnable() {
            @Override
            public void run() {
                state.setBusyLoading(true, "正在生成单文件离线 HTML 巡检报告");
                try {
                    DiagnosticReport rep = diagnosticService.runInspection(
                            proc, full, mask, state.getManualPort(),
                            state.getThreadDump(), state.getHotThreadReport(),
                            state.getDiffPoolCopy(), state.getGcSamplesCopy(),
                            state.getGcSourceDescription(), state.getNetworkResult(),
                            state.getHeapSnapshot(), state.getHeapDiffResult());
                    File file = ReportExporter.exportHtml(rep, config.getExportDir());
                    state.showToast("已导出 HTML 报告: " + file.getAbsolutePath(), 5000L);
                } catch (IOException e) {
                    state.showToast("导出失败: " + e.getMessage(), 4000L);
                } finally {
                    state.setBusyLoading(false, "");
                }
            }
        });
    }

    private void triggerHostTuningAnalysis() {
        workerPool.submit(new Runnable() {
            @Override
            public void run() {
                state.setBusyLoading(true, "正在采集宿主机资源并评估所有 VM 启动参数");
                try {
                    HostCapacityTuningReport report = diagnosticService.runHostCapacityTuning(state.getProcessList());
                    state.setHostTuningReport(report);
                    state.showToast("容量与参数评估完成（共 " + report.getVmCount() + " 个 VM，承诺占比 "
                            + FormatUtils.formatPercent(report.getMemoryOversubscribePct()) + "）", 3000L);
                } finally {
                    state.setBusyLoading(false, "");
                }
            }
        });
    }

    private void triggerHostTuningExport() {
        workerPool.submit(new Runnable() {
            @Override
            public void run() {
                state.setBusyLoading(true, "正在生成宿主机容量与参数调优 HTML 报告");
                try {
                    HostCapacityTuningReport rep = state.getHostTuningReport();
                    if (rep == null) {
                        rep = diagnosticService.runHostCapacityTuning(state.getProcessList());
                        state.setHostTuningReport(rep);
                    }
                    File file = ReportExporter.exportHostTuningHtml(rep, config.getExportDir());
                    state.showToast("已导出调优报告: " + file.getAbsolutePath(), 5000L);
                } catch (IOException e) {
                    state.showToast("导出失败: " + e.getMessage(), 4000L);
                } finally {
                    state.setBusyLoading(false, "");
                }
            }
        });
    }

    private void openAiDiagnosisForCurrentTarget() {
        JavaProcessInfo proc = state.getSelectedProcess();
        if (state.getActiveTab() == 0) {
            List<JavaProcessInfo> list = ViewUtils.filterAndSortProcesses(state);
            if (!list.isEmpty()) {
                JavaProcessInfo focused = list.get(Math.min(state.getProcessCursor(), list.size() - 1));
                if (proc == null || proc.getPid() != focused.getPid()) {
                    state.lockTargetProcess(focused);
                    proc = focused;
                }
            }
        }
        if (proc == null) {
            state.showToast("请先在 [1] 应用发现 页选中一个目标 Java 进程", 2500L);
            return;
        }

        state.setActiveModal(AppState.ModalType.AI_DIAGNOSIS);
        state.setAiInputFocused(false);
        state.setAiModalAutoFollow(true);
        AiDiagnosisSession existing = state.getAiSession();
        if (existing != null) {
            AiDiagnosisSession.Snapshot snap = existing.snapshot();
            if (snap.getTargetPid() == proc.getPid()
                    && (snap.isActive() || !snap.getFullText().isEmpty())) {
                return;
            }
        }
        startAiDiagnosis(proc);
    }

    private void openAiFreeChat() {
        AiDiagnosisSession chatSession = state.getAiChatSession();
        if (chatSession == null) {
            chatSession = createBlankFreeChatSession();
            state.addAndActivateAiChatSession(chatSession);
        }
        state.setAiChatHistoryView(false);
        state.setAiInputBuffer(chatSession.getDraftInput());
        state.setActiveModal(AppState.ModalType.AI_CHAT);
        state.setAiInputFocused(true);
        state.setAiModalAutoFollow(true);
    }

    private AiDiagnosisSession createBlankFreeChatSession() {
        AiConfig aiConfig = config.getAiConfig();
        return new AiDiagnosisSession(
                AiDiagnosisSession.Mode.FREE_CHAT,
                aiConfig.getModel(),
                aiConfig.getEndpointUrl(),
                AiDiagnosticContextBuilder.buildFreeChatSystemPrompt(state.getAiToolMode()));
    }

    private void saveCurrentChatDraft() {
        AiDiagnosisSession cur = state.getAiChatSession();
        if (cur != null) {
            cur.setDraftInput(state.getAiInputBuffer());
        }
    }

    private PendingToolApproval getActivePendingApproval(AppState.ModalType modal) {
        AiDiagnosisSession session = (modal == AppState.ModalType.AI_CHAT)
                ? state.getAiChatSession() : state.getAiSession();
        return session == null ? null : session.getPendingApproval();
    }

    private void denyPendingApproval(PendingToolApproval pending) {
        state.setAiApprovalInputBuffer("");
        if (pending != null && pending.deny()) {
            state.showToast("已拒绝执行该指令，AI 将继续给出替代方案", 2500L);
        }
    }

    private void handleAiModalKey(AppState.ModalType modal, KeyStroke key) {
        if (modal == AppState.ModalType.AI_CHAT && state.isAiChatHistoryView()) {
            handleAiChatHistoryKey(key);
            return;
        }
        PendingToolApproval pending = getActivePendingApproval(modal);
        if (pending != null && !pending.isResolved()) {
            handlePendingApprovalKey(pending, key);
            return;
        }
        KeyType kt = key.getKeyType();
        if (kt == KeyType.Tab) {
            state.setAiInputFocused(!state.isAiInputFocused());
            return;
        }
        if (kt == KeyType.ArrowUp) {
            scrollAiModal(-1);
            return;
        }
        if (kt == KeyType.ArrowDown) {
            scrollAiModal(1);
            return;
        }
        if (kt == KeyType.PageUp) {
            scrollAiModal(-8);
            return;
        }
        if (kt == KeyType.PageDown) {
            scrollAiModal(8);
            return;
        }

        if (state.isAiInputFocused()) {
            if (kt == KeyType.Backspace) {
                String cur = state.getAiInputBuffer();
                if (!cur.isEmpty()) {
                    state.setAiInputBuffer(cur.substring(0, cur.length() - 1));
                }
                return;
            }
            if (kt == KeyType.Enter) {
                String userText = state.getAiInputBuffer().trim();
                if (!userText.isEmpty()) {
                    state.setAiInputBuffer("");
                    submitAiFollowUpMessage(modal, userText);
                }
                return;
            }
            if (kt == KeyType.Character && key.getCharacter() != null) {
                char ch = key.getCharacter();
                if (key.isCtrlDown()) {
                    char lowerCtrl = Character.toLowerCase(ch);
                    if (lowerCtrl == 'u') {
                        state.setAiInputBuffer("");
                    } else if (lowerCtrl == 's') {
                        cancelActiveAiDiagnosis();
                        state.showToast("已停止当前 AI 流式生成", 2000L);
                    } else if (lowerCtrl == 'n' && modal == AppState.ModalType.AI_CHAT) {
                        startNewAiChatSession();
                    } else if (lowerCtrl == 'l' && modal == AppState.ModalType.AI_CHAT) {
                        openAiChatHistoryView();
                    }
                    return;
                }
                if (!key.isAltDown() && ch >= 32 && ch != 127) {
                    state.setAiInputBuffer(state.getAiInputBuffer() + ch);
                }
            }
            return;
        }

        // 浏览模式快捷键
        if (kt == KeyType.Enter) {
            state.setAiInputFocused(true);
            return;
        }
        if (kt != KeyType.Character || key.getCharacter() == null) {
            return;
        }
        char ch = key.getCharacter();
        char lower = Character.toLowerCase(ch);
        if (lower == 'q') {
            if (modal == AppState.ModalType.AI_CHAT) {
                saveCurrentChatDraft();
                state.setAiChatHistoryView(false);
            }
            cancelActiveAiDiagnosis();
            state.setAiInputFocused(false);
            state.setActiveModal(AppState.ModalType.NONE);
        } else if (lower == 'i') {
            state.setAiInputFocused(true);
        } else if (lower == 'k') {
            scrollAiModal(-1);
        } else if (lower == 'j') {
            scrollAiModal(1);
        } else if (lower == 'f' || ch == 'G') {
            state.setAiModalAutoFollow(true);
            state.setAiModalScroll(state.getAiModalLastMaxScroll());
        } else if (lower == 's') {
            cancelActiveAiDiagnosis();
            state.showToast("已停止当前 AI 流式生成", 2000L);
        } else if (lower == 'r') {
            if (modal == AppState.ModalType.AI_CHAT) {
                retryLastFreeChatTurn();
            } else {
                JavaProcessInfo proc = state.getSelectedProcess();
                if (proc != null) {
                    startAiDiagnosis(proc);
                }
            }
        } else if ((lower == 'n' || lower == 'x') && modal == AppState.ModalType.AI_CHAT) {
            startNewAiChatSession();
        } else if (lower == 'h' && modal == AppState.ModalType.AI_CHAT) {
            openAiChatHistoryView();
        } else if (ch == '[' && modal == AppState.ModalType.AI_CHAT) {
            stepAiChatSession(-1);
        } else if (ch == ']' && modal == AppState.ModalType.AI_CHAT) {
            stepAiChatSession(1);
        } else if (lower == 'w') {
            exportAiDiagnosisMarkdown(modal);
        }
    }

    private void handlePendingApprovalKey(PendingToolApproval pending, KeyStroke key) {
        KeyType kt = key.getKeyType();
        if (kt == KeyType.ArrowUp) {
            scrollAiModal(-1);
            return;
        }
        if (kt == KeyType.ArrowDown) {
            scrollAiModal(1);
            return;
        }
        if (kt == KeyType.PageUp) {
            scrollAiModal(-8);
            return;
        }
        if (kt == KeyType.PageDown) {
            scrollAiModal(8);
            return;
        }

        if (kt == KeyType.Character && key.getCharacter() != null && key.isCtrlDown()) {
            char ctrlChar = Character.toLowerCase(key.getCharacter());
            if (ctrlChar == 's') {
                cancelActiveAiDiagnosis();
                state.showToast("已停止当前 AI 对话并取消审批", 2000L);
            } else if (ctrlChar == 'u' && pending.getRiskLevel() == ToolRiskLevel.HIGH) {
                state.setAiApprovalInputBuffer("");
            }
            return;
        }

        if (pending.getRiskLevel() == ToolRiskLevel.HIGH) {
            if (kt == KeyType.Backspace) {
                String cur = state.getAiApprovalInputBuffer();
                if (!cur.isEmpty()) {
                    state.setAiApprovalInputBuffer(cur.substring(0, cur.length() - 1));
                }
                return;
            }
            if (kt == KeyType.Enter) {
                String input = state.getAiApprovalInputBuffer().trim();
                if ("YES".equals(input)) {
                    state.setAiApprovalInputBuffer("");
                    if (pending.approve()) {
                        state.showToast("已确认执行高危指令，正在运行...", 2500L);
                    }
                } else if ("n".equalsIgnoreCase(input) || "no".equalsIgnoreCase(input)) {
                    denyPendingApproval(pending);
                } else {
                    state.showToast("高危确认请输入大写 YES 后回车放行，或按 Esc 拒绝", 2500L);
                }
                return;
            }
            if (kt == KeyType.Character && key.getCharacter() != null && !key.isAltDown()) {
                char ch = key.getCharacter();
                if (ch >= 32 && ch != 127) {
                    String cur = state.getAiApprovalInputBuffer();
                    if (cur.length() < 16) {
                        state.setAiApprovalInputBuffer(cur + ch);
                    }
                }
            }
            return;
        }

        // 中危指令确认：y 允许，n 拒绝，s 停止本轮
        if (kt == KeyType.Character && key.getCharacter() != null && !key.isAltDown()) {
            char lower = Character.toLowerCase(key.getCharacter());
            if (lower == 'y') {
                state.setAiApprovalInputBuffer("");
                if (pending.approve()) {
                    state.showToast("已允许执行中危指令，正在运行...", 2200L);
                }
            } else if (lower == 'n') {
                denyPendingApproval(pending);
            } else if (lower == 's') {
                cancelActiveAiDiagnosis();
                state.showToast("已停止当前 AI 对话并取消审批", 2000L);
            }
        }
    }

    private void handleAiChatHistoryKey(KeyStroke key) {
        KeyType kt = key.getKeyType();
        int count = state.getAiChatSessionCount();
        if (kt == KeyType.ArrowUp) {
            moveAiChatHistoryCursor(-1, count);
            return;
        }
        if (kt == KeyType.ArrowDown) {
            moveAiChatHistoryCursor(1, count);
            return;
        }
        if (kt == KeyType.PageUp) {
            moveAiChatHistoryCursor(-8, count);
            return;
        }
        if (kt == KeyType.PageDown) {
            moveAiChatHistoryCursor(8, count);
            return;
        }
        if (kt == KeyType.Enter) {
            if (count > 0) {
                switchToAiChatSession(state.getAiChatHistoryCursor());
            } else {
                state.setAiChatHistoryView(false);
            }
            return;
        }
        if (kt == KeyType.Tab) {
            state.setAiChatHistoryView(false);
            state.setAiInputFocused(true);
            return;
        }
        if (kt == KeyType.Delete || kt == KeyType.Backspace) {
            deleteAiChatSessionAtCursor();
            return;
        }
        if (kt != KeyType.Character || key.getCharacter() == null) {
            return;
        }
        char ch = key.getCharacter();
        char lower = Character.toLowerCase(ch);
        if (key.isCtrlDown()) {
            if (lower == 'n') {
                startNewAiChatSession();
            } else if (lower == 'l') {
                state.setAiChatHistoryView(false);
            }
            return;
        }
        if (lower == 'k') {
            moveAiChatHistoryCursor(-1, count);
        } else if (lower == 'j') {
            moveAiChatHistoryCursor(1, count);
        } else if (lower == 'n') {
            startNewAiChatSession();
        } else if (lower == 'd') {
            deleteAiChatSessionAtCursor();
        } else if (lower == 'h' || lower == 'q') {
            state.setAiChatHistoryView(false);
        }
    }

    private void moveAiChatHistoryCursor(int delta, int count) {
        if (count <= 0) {
            state.setAiChatHistoryCursor(0);
            return;
        }
        int cur = Math.max(0, Math.min(state.getAiChatHistoryCursor(), count - 1));
        int next = Math.max(0, Math.min(count - 1, cur + delta));
        state.setAiChatHistoryCursor(next);
    }

    private void startNewAiChatSession() {
        AiDiagnosisSession current = state.getAiChatSession();
        if (current != null && current.isEmptyConversation()) {
            state.setAiChatHistoryView(false);
            state.setAiInputFocused(true);
            state.showToast("当前已是全新空白会话，可直接输入问题", 2000L);
            return;
        }
        saveCurrentChatDraft();
        cancelActiveAiDiagnosis();
        AiDiagnosisSession next = createBlankFreeChatSession();
        state.addAndActivateAiChatSession(next);
        state.setAiInputBuffer("");
        state.setAiModalScroll(0);
        state.setAiModalLastMaxScroll(0);
        state.setAiModalAutoFollow(true);
        state.setAiInputFocused(true);
        state.showToast("已开启新会话 #" + next.getSequenceNo() + "（原会话已保留，按 h / Ctrl+L 可切回）", 2500L);
    }

    private void openAiChatHistoryView() {
        if (state.getAiChatSessionCount() == 0) {
            state.addAndActivateAiChatSession(createBlankFreeChatSession());
        }
        int activeIdx = Math.max(0, state.getActiveAiChatSessionIndex());
        state.setAiChatHistoryCursor(activeIdx);
        state.setAiChatHistoryView(true);
    }

    private void switchToAiChatSession(int targetIndex) {
        int count = state.getAiChatSessionCount();
        if (count <= 0) {
            state.setAiChatHistoryView(false);
            return;
        }
        int clamped = Math.max(0, Math.min(targetIndex, count - 1));
        int activeIdx = state.getActiveAiChatSessionIndex();
        if (clamped == activeIdx) {
            state.setAiChatHistoryView(false);
            state.setAiInputFocused(true);
            return;
        }
        saveCurrentChatDraft();
        cancelActiveAiDiagnosis();
        AiDiagnosisSession target = state.switchAiChatSession(clamped);
        if (target == null) {
            return;
        }
        target.setSystemPrompt(AiDiagnosticContextBuilder.buildFreeChatSystemPrompt(state.getAiToolMode()));
        state.setAiInputBuffer(target.getDraftInput());
        state.setAiModalScroll(0);
        state.setAiModalLastMaxScroll(0);
        state.setAiModalAutoFollow(true);
        state.setAiInputFocused(true);
        AiDiagnosisSession.Snapshot snap = target.snapshot();
        state.showToast("已切回会话 #" + snap.getSequenceNo() + ": " + snap.getDisplayTitle(), 2200L);
    }

    private void stepAiChatSession(int delta) {
        int count = state.getAiChatSessionCount();
        if (count <= 1) {
            state.showToast("当前仅有 1 个会话，按 n 可开启新会话", 2000L);
            return;
        }
        int activeIdx = Math.max(0, state.getActiveAiChatSessionIndex());
        int nextIdx = ((activeIdx + delta) % count + count) % count;
        switchToAiChatSession(nextIdx);
    }

    private void deleteAiChatSessionAtCursor() {
        List<AiDiagnosisSession> sessions = state.getAiChatSessionsCopy();
        if (sessions.isEmpty()) {
            return;
        }
        int idx = Math.max(0, Math.min(state.getAiChatHistoryCursor(), sessions.size() - 1));
        AiDiagnosisSession target = sessions.get(idx);
        boolean wasOnlySession = (sessions.size() == 1);
        int activeIdx = state.getActiveAiChatSessionIndex();
        if (idx == activeIdx || target.snapshot().isActive()) {
            cancelActiveAiDiagnosis();
        }
        AiDiagnosisSession fallback = wasOnlySession ? createBlankFreeChatSession() : null;
        AiDiagnosisSession nextActive = state.removeAiChatSessionAt(idx, fallback);
        if (idx == activeIdx || wasOnlySession) {
            state.setAiInputBuffer(nextActive == null ? "" : nextActive.getDraftInput());
            state.setAiModalScroll(0);
            state.setAiModalLastMaxScroll(0);
            state.setAiModalAutoFollow(true);
        }
        if (wasOnlySession) {
            state.setAiChatHistoryView(false);
            state.setAiInputFocused(true);
            state.showToast("已删除原会话并重置为新会话 #"
                    + (nextActive == null ? 1 : nextActive.getSequenceNo()), 2200L);
        } else {
            state.showToast("已删除会话 #" + target.getSequenceNo(), 2000L);
        }
    }

    private void scrollAiModal(int delta) {
        int maxScroll = state.getAiModalLastMaxScroll();
        int current = state.isAiModalAutoFollow()
                ? maxScroll
                : Math.min(state.getAiModalScroll(), maxScroll);
        int next = Math.max(0, Math.min(maxScroll, current + delta));
        state.setAiModalScroll(next);
        if (delta < 0) {
            state.setAiModalAutoFollow(false);
        } else if (next >= maxScroll) {
            state.setAiModalAutoFollow(true);
        }
    }

    private void startAiDiagnosis(final JavaProcessInfo proc) {
        if (proc == null) {
            return;
        }
        cancelActiveAiDiagnosis();

        final AiConfig aiConfig = config.getAiConfig();
        if (!aiConfig.isConfigured()) {
            AiDiagnosisSession unconfigured = new AiDiagnosisSession(
                    proc.getPid(),
                    proc.getAppName(),
                    aiConfig.getModel(),
                    aiConfig.getEndpointUrl(),
                    AiDiagnosisSession.Status.FAILED,
                    "未配置 AI API Key");
            unconfigured.markFailed("未检测到 CAPY_AI_KEY / --ai-key");
            state.setAiSession(unconfigured);
            state.setAiModalScroll(0);
            state.setAiModalAutoFollow(true);
            return;
        }

        final AiDiagnosisSession session = new AiDiagnosisSession(
                proc.getPid(),
                proc.getAppName(),
                aiConfig.getModel(),
                aiConfig.getEndpointUrl(),
                AiDiagnosisSession.Status.COLLECTING,
                "正在收集非堆运行态诊断信息");
        state.setAiSession(session);
        state.setAiModalScroll(0);
        state.setAiModalAutoFollow(true);
        state.setAiModalLastMaxScroll(0);

        final OpenAiChatStreamClient.StreamHandle handle = new OpenAiChatStreamClient.StreamHandle();
        activeAiHandle.set(handle);

        aiExecutor.submit(new Runnable() {
            @Override
            public void run() {
                try {
                    // 1. 收集除堆直方图之外的其他已有/补采诊断信息（显式传 null 排除堆采样）
                    DiagnosticReport report = diagnosticService.runInspection(
                            proc,
                            false,
                            state.isExportMaskSensitive(),
                            state.getManualPort(),
                            state.getThreadDump(),
                            state.getHotThreadReport(),
                            state.getDiffPoolCopy(),
                            state.getGcSamplesCopy(),
                            state.getGcSourceDescription(),
                            state.getNetworkResult(),
                            null,
                            null);

                    if (handle.isCancelled()) {
                        session.markCancelled();
                        return;
                    }

                    // 同步回写本次补采到的非堆维度数据，供各视图复用
                    JavaProcessInfo currentLocked = state.getSelectedProcess();
                    if (currentLocked != null && currentLocked.getPid() == proc.getPid()) {
                        if (report.getDeepResource() != null) {
                            state.setSelectedDeepResource(report.getDeepResource());
                        }
                        if (report.getThreadDump() != null) {
                            state.setThreadDump(report.getThreadDump());
                            state.setLockAnalysis(report.getLockAnalysis());
                        }
                        if (report.getHotThreadReport() != null) {
                            state.setHotThreadReport(report.getHotThreadReport());
                        }
                        if (!report.getGcSamples().isEmpty() && state.getGcSamplesCopy().isEmpty()) {
                            state.appendGcPoints(report.getGcSamples(),
                                    report.getGcSummary() != null ? report.getGcSummary().getSourceDescription() : "");
                        }
                        if (report.getNetworkResult() != null) {
                            state.setNetworkResult(report.getNetworkResult());
                        }
                        if (report.getRiskDiagnosis() != null) {
                            state.setRiskResult(report.getRiskDiagnosis());
                        }
                    }

                    AiDiagnosticContextBuilder.BuiltPrompt built =
                            AiDiagnosticContextBuilder.buildUserPrompt(report);
                    String summary = "已采集 " + proc.getAppName() + " (PID " + proc.getPid()
                            + ") 非堆运行态信息 (" + built.getCollectedDimensions().size() + " 维)";
                    session.recordDiagnosisInitialUserTurn(built.getPromptText(), summary);
                    session.markStreaming(
                            "正在接收 AI 流式诊断输出",
                            built.getCollectedDimensions(),
                            built.getCharCount());

                    aiAgentHarness.runTurn(aiConfig, session, false, handle);
                } catch (Exception e) {
                    if (handle.isCancelled()) {
                        session.markCancelled();
                    } else {
                        String msg = e.getMessage();
                        session.markFailed((msg == null || msg.trim().isEmpty())
                                ? e.getClass().getSimpleName() : msg);
                    }
                } finally {
                    activeAiHandle.compareAndSet(handle, null);
                }
            }
        });
    }

    private void submitAiFollowUpMessage(AppState.ModalType modal, String userText) {
        final AiConfig aiConfig = config.getAiConfig();
        if (!aiConfig.isConfigured()) {
            state.showToast("请先在 .env.local / start.sh 中配置 CAPY_AI_KEY / --ai-key", 3000L);
            return;
        }
        AiDiagnosisSession session = (modal == AppState.ModalType.AI_CHAT)
                ? state.getAiChatSession() : state.getAiSession();
        if (session == null) {
            if (modal == AppState.ModalType.AI_CHAT) {
                openAiFreeChat();
                session = state.getAiChatSession();
            } else {
                state.showToast("当前尚无诊断会话，请先执行一次 AI 诊断", 2500L);
                return;
            }
        }
        if (session.snapshot().getStatus() == AiDiagnosisSession.Status.COLLECTING) {
            state.showToast("正在收集诊断数据，请稍候完成后再追问", 2500L);
            return;
        }

        cancelActiveAiDiagnosis();
        if (modal == AppState.ModalType.AI_CHAT) {
            session.setSystemPrompt(AiDiagnosticContextBuilder.buildFreeChatSystemPrompt(state.getAiToolMode()));
            session.setDraftInput("");
        } else {
            session.setSystemPrompt(AiDiagnosticContextBuilder.buildDiagnosisSystemPrompt(state.getAiToolMode()));
        }
        session.beginUserTurn(userText, "正在等待 AI 流式回复");
        state.setAiModalAutoFollow(true);
        dispatchAsyncSessionStream(session, aiConfig);
    }

    private void retryLastFreeChatTurn() {
        AiConfig aiConfig = config.getAiConfig();
        if (!aiConfig.isConfigured()) {
            state.showToast("请先在 .env.local / start.sh 中配置 CAPY_AI_KEY", 2500L);
            return;
        }
        AiDiagnosisSession chatSession = state.getAiChatSession();
        if (chatSession == null || chatSession.getLastUserMessage().isEmpty()) {
            state.showToast("暂无可重试的提问，请先输入问题", 2000L);
            return;
        }
        cancelActiveAiDiagnosis();
        chatSession.setSystemPrompt(AiDiagnosticContextBuilder.buildFreeChatSystemPrompt(state.getAiToolMode()));
        String retried = chatSession.prepareRetryLastUserTurn("正在重试最后一次提问");
        if (retried.isEmpty()) {
            return;
        }
        state.setAiModalAutoFollow(true);
        dispatchAsyncSessionStream(chatSession, aiConfig);
    }

    private void dispatchAsyncSessionStream(final AiDiagnosisSession session, final AiConfig aiConfig) {
        final OpenAiChatStreamClient.StreamHandle handle = new OpenAiChatStreamClient.StreamHandle();
        activeAiHandle.set(handle);
        final AiToolMode toolMode = state.getAiToolMode();

        aiExecutor.submit(new Runnable() {
            @Override
            public void run() {
                try {
                    aiAgentHarness.runTurn(aiConfig, session, toolMode, handle);
                } catch (Exception e) {
                    if (handle.isCancelled()) {
                        session.markCancelled();
                    } else {
                        String msg = e.getMessage();
                        session.markFailed((msg == null || msg.trim().isEmpty())
                                ? e.getClass().getSimpleName() : msg);
                    }
                } finally {
                    activeAiHandle.compareAndSet(handle, null);
                }
            }
        });
    }

    private void cancelActiveAiDiagnosis() {
        state.setAiApprovalInputBuffer("");
        OpenAiChatStreamClient.StreamHandle handle = activeAiHandle.getAndSet(null);
        if (handle != null) {
            handle.cancel();
        }
        AiDiagnosisSession diagSession = state.getAiSession();
        if (diagSession != null && diagSession.snapshot().isActive()) {
            diagSession.markCancelled();
        }
        List<AiDiagnosisSession> chatSessions = state.getAiChatSessionsCopy();
        for (int i = 0; i < chatSessions.size(); i++) {
            AiDiagnosisSession chatSession = chatSessions.get(i);
            if (chatSession != null && chatSession.snapshot().isActive()) {
                chatSession.markCancelled();
            }
        }
    }

    private void exportAiDiagnosisMarkdown(AppState.ModalType modal) {
        boolean isFreeChat = modal == AppState.ModalType.AI_CHAT;
        AiDiagnosisSession session = isFreeChat ? state.getAiChatSession() : state.getAiSession();
        if (session == null) {
            state.showToast("当前暂无可保存的 AI 会话内容", 2500L);
            return;
        }
        AiDiagnosisSession.Snapshot snap = session.snapshot();
        if (snap.getFullText().trim().isEmpty()) {
            state.showToast("会话内容为空，暂无法保存", 2500L);
            return;
        }
        try {
            File dir = new File(config.getExportDir());
            if (!dir.exists() && !dir.mkdirs()) {
                throw new IOException("无法创建导出目录: " + dir.getAbsolutePath());
            }
            String ts = FormatUtils.formatFileTimestamp(System.currentTimeMillis());
            String fileName;
            if (isFreeChat) {
                fileName = "ai-chat-" + ts + ".md";
            } else {
                String safeName = FormatUtils.sanitizeFileName(snap.getTargetAppName());
                fileName = "ai-diagnosis-" + safeName + "-" + snap.getTargetPid() + "-" + ts + ".md";
            }
            File outFile = new File(dir, fileName);

            StringBuilder md = new StringBuilder();
            md.append(isFreeChat ? "# Capy AI 多轮咨询记录\n\n" : "# Capy AI 辅助诊断报告\n\n");
            if (isFreeChat) {
                md.append("- 会话: #").append(snap.getSequenceNo())
                        .append(' ').append(snap.getDisplayTitle()).append("\n");
            } else {
                md.append("- 目标应用: ").append(snap.getTargetAppName())
                        .append(" (PID ").append(snap.getTargetPid()).append(")\n");
                md.append("- 采集维度(不含堆直方图): ").append(snap.getCollectedDimensions()).append("\n");
            }
            md.append("- 记录时间: ").append(FormatUtils.formatTimestamp(snap.getStartedAtMs())).append("\n");
            md.append("- 模型/接口: ").append(snap.getModel()).append(" | ").append(snap.getEndpointUrl()).append("\n");
            md.append("- 对话轮次: ").append(snap.getTurnCount()).append("\n\n");
            md.append("---\n\n");
            md.append(snap.getFullText()).append('\n');

            FileOutputStream fos = new FileOutputStream(outFile);
            try {
                fos.write(md.toString().getBytes(StandardCharsets.UTF_8));
            } finally {
                fos.close();
            }
            state.showToast("已保存 AI 记录: " + outFile.getAbsolutePath(), 4500L);
        } catch (IOException e) {
            state.showToast("保存 AI 记录失败: " + e.getMessage(), 3500L);
        }
    }
}
