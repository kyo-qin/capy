package com.capy.tui;

import com.googlecode.lanterna.TerminalSize;
import com.googlecode.lanterna.input.KeyStroke;
import com.googlecode.lanterna.input.KeyType;
import com.googlecode.lanterna.screen.Screen;
import com.googlecode.lanterna.screen.TerminalScreen;
import com.googlecode.lanterna.terminal.DefaultTerminalFactory;
import com.googlecode.lanterna.terminal.Terminal;
import com.googlecode.lanterna.terminal.ansi.StreamBasedTerminal;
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
import com.capy.tui.view.WorkspaceOverlay;
import com.capy.util.DisplayWidthUtils;
import com.capy.util.FormatUtils;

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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;

/**
 * Lanterna 双缓冲纯终端 TUI 主应用（非阻塞事件循环 + 后台异步采集与 GC 持续录制）。
 */
public class TuiApp {

    private static final int MIN_WIDTH = 60;
    private static final int MIN_HEIGHT = 18;

    private final AppConfig config;
    private final AppState state;
    private final DiagnosticService diagnosticService;
    private final ExecutorService workerPool;
    private final ExecutorService aiExecutor;
    private final ScheduledExecutorService otlpReportExecutor = Executors.newSingleThreadScheduledExecutor();
    private final ExecutorService otlpAiExecutor = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "capy-otlp-ai");
        thread.setDaemon(true);
        return thread;
    });
    private volatile long otlpAiStartMs = 0L;
    private final AtomicReference<OpenAiChatStreamClient.StreamHandle> activeOtlpAiHandle =
            new AtomicReference<OpenAiChatStreamClient.StreamHandle>();
    private final ScheduledExecutorService gcScheduler;
    private final OpenAiChatStreamClient aiClient = new OpenAiChatStreamClient();
    private final AiAgentHarness aiAgentHarness;
    private final List<AiWork> aiWork = new ArrayList<AiWork>();
    private final AtomicInteger pendingResourcePid = new AtomicInteger(-1);
    private final AtomicBoolean otlpTransition = new AtomicBoolean();
    private final AtomicReference<TuiTasks.Task> otlpAiTask = new AtomicReference<TuiTasks.Task>();
    private final AtomicBoolean running = new AtomicBoolean(true);
    private volatile OtlpWebServer otlpWebServer;
    private OtlpReceiver lastReportCapture;
    private long lastReportRevision;
    private boolean terminalTooSmall;
    private int riskDrillTab = -1;

    private static final class InspectionInputs {
        private final Integer port;
        private final ThreadDumpSnapshot threadDump;
        private final com.capy.model.HotThreadReport hotThreads;
        private final List<ThreadDumpSnapshot> stackFrames;
        private final List<com.capy.model.GcSamplePoint> gcSamples;
        private final String gcSource;
        private final NetworkAnalysisResult network;
        private final HeapHistogramSnapshot heap;
        private final HeapDiffResult heapDiff;

        private InspectionInputs(AppState state, boolean includeHeap) {
            port = state.getManualPort();
            threadDump = state.getThreadDump();
            hotThreads = state.getHotThreadReport();
            stackFrames = state.getDiffPoolCopy();
            gcSamples = state.getGcSamplesCopy();
            gcSource = state.getGcSourceDescription();
            network = state.getNetworkResult();
            heap = includeHeap ? state.getHeapSnapshot() : null;
            heapDiff = includeHeap ? state.getHeapDiffResult() : null;
        }
    }

    private static final class AiWork {
        private final AiDiagnosisSession session;
        private TuiTasks.Task task;

        private AiWork(AiDiagnosisSession session) {
            this.session = session;
        }
    }

    @FunctionalInterface
    private interface AiAction {
        void run(TuiTasks.Task task) throws IOException;
    }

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
        if ("dumb".equals(System.getenv("TERM")) || System.console() == null) {
            throw new IOException("交互界面需要终端。可用 --help 查看非交互命令。");
        }
        Terminal terminal = new DefaultTerminalFactory()
                .setForceTextTerminal(true)
                .createTerminal();
        boolean bracketedPaste = terminal instanceof StreamBasedTerminal;
        if (bracketedPaste) {
            BracketedPaste.install(((StreamBasedTerminal) terminal).getInputDecoder());
        }
        final Screen screen = new TerminalScreen(terminal);
        screen.startScreen();
        screen.setCursorPosition(null);

        Thread shutdownHook = new Thread(new Runnable() {
            @Override
            public void run() {
                running.set(false);
                try {
                    stopScreen(screen, bracketedPaste);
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
            boolean pasteEnabled = false;
            long nextRefresh = 0L;
            long refreshInterval = TimeUnit.MILLISECONDS.toNanos(System.getenv("SSH_CONNECTION") == null ? 100 : 500);
            while (running.get()) {
                boolean enablePaste = bracketedPaste && isAiPromptModal(state.getActiveModal());
                if (enablePaste != pasteEnabled) {
                    BracketedPaste.setEnabled(enablePaste);
                    pasteEnabled = enablePaste;
                }
                boolean resized = screen.doResizeIfNecessary() != null;
                long now = System.nanoTime();
                if (resized || now - nextRefresh >= 0L || nextRefresh == 0L) {
                    renderFrame(screen);
                    nextRefresh = now + refreshInterval;
                }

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
                nextRefresh = 0L;
            }
        } finally {
            try {
                Runtime.getRuntime().removeShutdownHook(shutdownHook);
            } catch (IllegalStateException ignored) {
            }
            try {
                stopScreen(screen, bracketedPaste);
            } finally {
                shutdownBackgroundWork();
            }
        }
    }

    private static void stopScreen(Screen screen, boolean bracketedPaste) throws IOException {
        if (bracketedPaste) {
            BracketedPaste.setEnabled(false);
        }
        screen.stopScreen();
    }

    private void shutdownBackgroundWork() {
        running.set(false);
        cancelAllAi();
        gcScheduler.shutdownNow();
        aiExecutor.shutdownNow();
        workerPool.shutdownNow();
        stopOtlpWeb();
        finishOtlpCapture();
        cancelOtlpAiAnalysis();
        otlpAiExecutor.shutdown();
        try {
            if (activeOtlpAiHandle.get() != null) {
                otlpAiExecutor.awaitTermination(15L, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            otlpAiExecutor.shutdownNow();
            otlpReportExecutor.shutdown();
        }
    }

    /**
     * 渲染一帧完整 UI 到指定 RenderCanvas（同时被单元测试调用验证各尺寸渲染安全性）。
     */
    public static void renderToCanvas(RenderCanvas canvas, AppState state) {
        int w = canvas.getWidth();
        int h = canvas.getHeight();
        canvas.fillRect(0, 0, w, h, Theme.BG_BASE);
        if (w < MIN_WIDTH || h < MIN_HEIGHT) {
            canvas.drawText(0, 0, "终端窗口过小，请放大窗口", Theme.FG_WARN, Theme.BG_BASE, w, true);
            canvas.drawText(0, 2, "当前 " + w + "x" + h + "，至少需要 "
                    + MIN_WIDTH + "x" + MIN_HEIGHT, Theme.FG_PRIMARY, Theme.BG_BASE, w, false);
            canvas.drawText(0, h - 1, "q 退出", Theme.FG_ACCENT, Theme.BG_BASE, w, false);
            return;
        }

        // 第 0 行：顶栏状态
        canvas.fillRect(0, 0, w, 1, Theme.BG_HEADER);
        JavaProcessInfo proc = state.getSelectedProcess();
        String prefix = " Capy  " + AppState.TAB_TITLES[state.getActiveTab()] + "  |  ";
        String targetStr = proc == null
                ? "[未锁定目标]"
                : ("已锁定 PID:" + proc.getPid() + " " + proc.getAppName());
        int prefixW = DisplayWidthUtils.displayWidth(prefix);
        canvas.drawText(0, 0, prefix, Theme.FG_PRIMARY, Theme.BG_HEADER, w, true);
        canvas.drawText(prefixW, 0, targetStr, Theme.FG_PRIMARY, Theme.BG_HEADER, w - prefixW, false);

        AppState.ModalType modal = state.getActiveModal();
        if (modal != AppState.ModalType.NONE) {
            if (modal == AppState.ModalType.TASKS || modal == AppState.ModalType.COMMANDS) {
                WorkspaceOverlay.render(canvas, state);
            } else {
                HelpAndExportModal.render(canvas, state);
            }
            if (modal == AppState.ModalType.AI_DIAGNOSIS || modal == AppState.ModalType.AI_CHAT) {
                canvas.drawText(1, h - 1, state.getActiveToast(), Theme.FG_PRIMARY, Theme.BG_BASE, w - 2, false);
            }
            return;
        }

        // 第 1 行：10 个标签页导航栏（宽屏全部平铺，窄屏自动平移保证当前选中标签完整可见）
        renderTabBar(canvas, state.getActiveTab(), w);

        int bodyY = 2;
        int bodyH = h - 4;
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

        renderFooter(canvas, state, w, h);
    }

    private static void renderFooter(RenderCanvas canvas, AppState state, int w, int h) {
        OtlpReceiver receiver = state.getOtlpReceiver();
        String context = (state.isReadOnlyMode() ? "只读  " : "")
                + (state.isGcRecording() ? "GC 录制中  " : "")
                + (receiver != null && receiver.isRunning() ? "遥测采集中  " : "");
        TuiTasks.Task task = state.getTasks().primary();
        String toast = state.getActiveToast();
        canvas.fillRect(0, h - 2, w, 2, Theme.BG_HEADER);
        if (!toast.isEmpty()) {
            canvas.drawText(1, h - 2, context + toast, Theme.FG_PRIMARY, Theme.BG_HEADER, w - 2, false);
        } else if (task != null) {
            String detail = task.getDetail();
            canvas.drawText(1, h - 2, context + task.getSummary() + (detail.isEmpty() ? "" : "  " + detail),
                    WorkspaceOverlay.statusColor(task.getStatus()), Theme.BG_HEADER, w - 2, false);
        } else {
            canvas.drawText(1, h - 2, context + "就绪", Theme.FG_MUTED, Theme.BG_HEADER, w - 2, false);
        }
        String global = "o 遥测  u 任务  m 菜单  q 退出";
        int globalX = w - DisplayWidthUtils.displayWidth(global) - 1;
        String local = state.isDetailFocus() ? "Tab 列表  r 刷新"
                : state.supportsDetailFocus() ? "Tab 详情  r 刷新" : "r 刷新";
        if (w >= 80 && state.getActiveTab() == 2) {
            local = "v 线程池  / 过滤  " + local;
        }
        if (state.getActiveTab() == 0) {
            JavaProcessInfo focused = state.getFocusedProcess();
            boolean locked = focused != null && state.isTargetLocked(focused.getPid());
            local = (locked ? "Enter 解锁  " : "Enter 锁定  ") + (w >= 80 ? "/ 过滤  " : "") + local;
        }
        canvas.drawText(1, h - 1, local, Theme.FG_PRIMARY, Theme.BG_HEADER, globalX - 2, false);
        canvas.drawText(globalX, h - 1, global, Theme.FG_ACCENT, Theme.BG_HEADER, w - globalX, false);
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
            canvas.drawText(0, 1, "<", Theme.FG_ACCENT, Theme.BG_BASE, 1, true);
            tabX = 2;
        }

        int lastDrawn = startIdx - 1;
        for (int i = startIdx; i < n && tabX < w; i++) {
            int avail = w - tabX - (i < n - 1 ? 2 : 0);
            if (avail <= 0 || widths[i] > avail) {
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
            canvas.drawText(w - 1, 1, ">", Theme.FG_ACCENT, Theme.BG_BASE, 1, true);
        }
    }

    private void renderFrame(Screen screen) throws IOException {
        TerminalSize size = screen.getTerminalSize();
        terminalTooSmall = size.getColumns() < MIN_WIDTH || size.getRows() < MIN_HEIGHT;
        RenderCanvas canvas = new RenderCanvas(
                screen.newTextGraphics(), size.getColumns(), size.getRows());
        renderToCanvas(canvas, state);
        screen.refresh();
    }

    private void handleKey(KeyStroke key) {
        if (key instanceof BracketedPaste.Text) {
            AppState.ModalType modal = state.getActiveModal();
            if (!terminalTooSmall && isAiPromptModal(modal) && state.isAiInputFocused()
                    && !(modal == AppState.ModalType.AI_CHAT && state.isAiChatHistoryView())
                    && getActivePendingApproval(modal) == null) {
                state.getAiPromptEditor().insert(((BracketedPaste.Text) key).getValue());
            }
            return;
        }
        if (key.getKeyType() == KeyType.Unknown) {
            return;
        }
        if (key.getKeyType() == KeyType.EOF) {
            running.set(false);
            return;
        }
        if (key.isCtrlDown() && key.getKeyType() == KeyType.Character
                && Character.toLowerCase(key.getCharacter()) == 'c') {
            running.set(false);
            return;
        }

        if (terminalTooSmall) {
            if (key.getKeyType() == KeyType.Character && Character.toLowerCase(key.getCharacter()) == 'q') {
                running.set(false);
            }
            return;
        }
        if (state.getActiveModal() != AppState.ModalType.NONE) {
            handleModalKey(key);
            return;
        }

        KeyType kt = key.getKeyType();
        if (kt == KeyType.Tab || kt == KeyType.ReverseTab) {
            state.setDetailFocus(!state.isDetailFocus());
            return;
        }
        if (kt == KeyType.Escape && state.isDetailFocus()) {
            state.setDetailFocus(false);
            return;
        }
        if (kt == KeyType.Escape && riskDrillTab == state.getActiveTab()) {
            switchToTab(1);
            return;
        }
        if (kt == KeyType.F1) {
            state.openUtility(AppState.ModalType.HELP);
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
        if (kt == KeyType.Home || kt == KeyType.End) {
            moveCursor(kt == KeyType.Home ? -1000000 : 1000000);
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
        char lower = Character.toLowerCase(ch);
        if (lower == 'z' || ch == 'I') {
            openAiDiagnosisForCurrentTarget();
            return;
        }
        if (lower == 't' || ch == 'C') {
            openAiFreeChat();
            return;
        }
        if (lower == 'o') {
            state.setActiveModal(AppState.ModalType.OTLP_CAPTURE);
            return;
        }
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
        if (ch == '?' || lower == 'm' || lower == 'u' || (key.isCtrlDown() && lower == 'p')) {
            state.openUtility(ch == '?' ? AppState.ModalType.HELP
                    : lower == 'u' ? AppState.ModalType.TASKS : AppState.ModalType.COMMANDS);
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
        if (modal == AppState.ModalType.COMMANDS || modal == AppState.ModalType.TASKS
                || modal == AppState.ModalType.HELP) {
            handleUtilityKey(modal, key);
            return;
        }
        if (kt == KeyType.Escape) {
            if (modal == AppState.ModalType.OTLP_CAPTURE && state.isOtlpArgumentsVisible()) {
                state.toggleOtlpArguments();
                state.scrollModal(Integer.MIN_VALUE);
                return;
            }
            if (modal == AppState.ModalType.INPUT_APP_PACKAGES || modal == AppState.ModalType.INPUT_CODE_PATHS) {
                state.setActiveModal(AppState.ModalType.OTLP_CAPTURE);
                return;
            }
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
                state.setAiInputFocused(false);
            }
            state.setActiveModal(AppState.ModalType.NONE);
            return;
        }
        if (modal == AppState.ModalType.AI_DIAGNOSIS || modal == AppState.ModalType.AI_CHAT) {
            PendingToolApproval pending = getActivePendingApproval(modal);
            if ((pending == null || pending.isResolved()) && !state.isAiChatHistoryView()
                    && openWorkspaceUtility(key, state.isAiInputFocused())) {
                return;
            }
            handleAiModalKey(modal, key);
            return;
        }
        if (modal == AppState.ModalType.OTLP_CAPTURE) {
            if (openWorkspaceUtility(key, false) || scrollModal(key)) {
                return;
            }
            if (kt == KeyType.Enter && !state.isOtlpArgumentsVisible()) {
                requestOtlpToggle();
            } else if (kt == KeyType.Character && key.getCharacter() != null) {
                char c = Character.toLowerCase(key.getCharacter());
                if (c == 'v') {
                    state.toggleOtlpArguments();
                    state.scrollModal(Integer.MIN_VALUE);
                } else if (c == 'o') {
                    state.setActiveModal(AppState.ModalType.NONE);
                } else if (c == 'w') {
                    exportOtlpAgentArguments();
                } else if (c == 'r') {
                    exportOtlpReport(state.getOtlpReceiver());
                } else if (c == 'a') {
                    triggerOtlpAiAnalysis(state.getOtlpReceiver());
                } else if (c == 'b') {
                    toggleOtlpWeb();
                } else if (c == 'p') {
                    state.setInputBuffer(state.formatOtlpAppPackages());
                    state.setActiveModal(AppState.ModalType.INPUT_APP_PACKAGES);
                } else if (c == 'c') {
                    state.setInputBuffer(state.formatOtlpCodePaths());
                    state.setActiveModal(AppState.ModalType.INPUT_CODE_PATHS);
                }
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
            } else if (modal == AppState.ModalType.INPUT_APP_PACKAGES) {
                applyOtlpAppPackagesInput(value);
            } else if (modal == AppState.ModalType.INPUT_CODE_PATHS) {
                applyOtlpCodePathsInput(value);
            }
        } else if (kt == KeyType.Character && key.getCharacter() != null && !key.isCtrlDown() && !key.isAltDown()) {
            char c = key.getCharacter();
            if (c >= 32) {
                state.setInputBuffer(state.getInputBuffer() + c);
            }
        }
    }

    private boolean openWorkspaceUtility(KeyStroke key, boolean textFocused) {
        if (key.getKeyType() == KeyType.F1) {
            state.openUtility(AppState.ModalType.HELP);
            return true;
        }
        if (key.getKeyType() != KeyType.Character || key.getCharacter() == null || key.isAltDown()) {
            return false;
        }
        char ch = Character.toLowerCase(key.getCharacter());
        if (key.isCtrlDown() && ch == 'p' || !textFocused && !key.isCtrlDown() && (ch == 'm' || ch == 'u' || ch == '?')) {
            state.openUtility(ch == '?' ? AppState.ModalType.HELP
                    : ch == 'u' ? AppState.ModalType.TASKS : AppState.ModalType.COMMANDS);
            return true;
        }
        return false;
    }

    private boolean scrollModal(KeyStroke key) {
        int delta = scrollDelta(key.getKeyType());
        if (delta == 0) {
            return false;
        }
        state.scrollModal(delta);
        return true;
    }

    private static int scrollDelta(KeyType type) {
        switch (type) {
            case ArrowUp:
                return -1;
            case ArrowDown:
                return 1;
            case PageUp:
                return -8;
            case PageDown:
                return 8;
            case Home:
                return Integer.MIN_VALUE;
            case End:
                return Integer.MAX_VALUE;
            default:
                return 0;
        }
    }

    private void handleUtilityKey(AppState.ModalType modal, KeyStroke key) {
        KeyType type = key.getKeyType();
        Character value = key.getCharacter();
        char ch = value == null ? '\0' : Character.toLowerCase(value);
        if (type == KeyType.Escape || modal != AppState.ModalType.COMMANDS && ch == 'q') {
            state.closeUtility();
            return;
        }
        int delta = scrollDelta(type);
        if (modal != AppState.ModalType.COMMANDS && (ch == 'j' || ch == 'k')) {
            delta = ch == 'j' ? 1 : -1;
        }
        if (modal == AppState.ModalType.HELP) {
            if (type == KeyType.Enter) {
                state.closeUtility();
            } else {
                state.scrollModal(delta);
            }
        } else if (modal == AppState.ModalType.TASKS) {
            List<TuiTasks.Task> tasks = state.getTasks().snapshot();
            if (!tasks.isEmpty()) {
                int current = Math.max(0, tasks.indexOf(state.getSelectedTask()));
                int next = (int) Math.max(0, Math.min(tasks.size() - 1, (long) current + delta));
                TuiTasks.Task task = tasks.get(next);
                state.setSelectedTask(task);
                if (ch == 'x') {
                    task.cancel();
                } else if (type == KeyType.Enter) {
                    openTaskSession(task);
                }
            }
        } else {
            handleCommandKey(key, delta);
        }
    }

    private void openTaskSession(TuiTasks.Task task) {
        AiDiagnosisSession session = null;
        synchronized (aiWork) {
            for (AiWork work : aiWork) {
                if (work.task == task) {
                    session = work.session;
                    break;
                }
            }
        }
        if (session == null) {
            return;
        }
        if (session == state.getAiSession()) {
            state.closeUtility();
            state.setActiveModal(AppState.ModalType.AI_DIAGNOSIS);
            state.setAiInputFocused(false);
        } else {
            int index = state.getAiChatSessionsCopy().indexOf(session);
            if (index >= 0) {
                if (state.getUtilityParent() != AppState.ModalType.AI_CHAT) {
                    state.setAiInputBuffer("");
                }
                state.closeUtility();
                AiDiagnosisSession previous = state.getAiChatSession();
                if (previous != null && !state.getAiInputBuffer().isEmpty()) {
                    previous.setDraftInput(state.getAiInputBuffer());
                }
                state.switchAiChatSession(index);
                openAiFreeChat();
            }
        }
    }

    private void handleCommandKey(KeyStroke key, int delta) {
        List<WorkspaceOverlay.Command> commands = WorkspaceOverlay.commands(state);
        KeyType type = key.getKeyType();
        if (delta != 0) {
            state.setCommandCursor((int) Math.max(0, Math.min(commands.size() - 1, (long) state.getCommandCursor() + delta)));
        } else if (type == KeyType.Enter && !commands.isEmpty()) {
            WorkspaceOverlay.Command command = commands.get(Math.min(state.getCommandCursor(), commands.size() - 1));
            state.closeUtility();
            PendingToolApproval pending = getActivePendingApproval(state.getActiveModal());
            if ((state.getActiveModal() == AppState.ModalType.AI_DIAGNOSIS || state.getActiveModal() == AppState.ModalType.AI_CHAT)
                    && pending != null && !pending.isResolved()) {
                return;
            }
            if (command.key == '?' || command.key == 'u') {
                state.openUtility(command.key == '?' ? AppState.ModalType.HELP : AppState.ModalType.TASKS);
            } else {
                state.setAiInputFocused(false);
                handleKey(command.key == '\n' ? new KeyStroke(KeyType.Enter) : new KeyStroke(command.key, false, false));
            }
        } else if (type == KeyType.Backspace && !state.getInputBuffer().isEmpty()) {
            String query = state.getInputBuffer();
            state.setInputBuffer(query.substring(0, query.offsetByCodePoints(query.length(), -1)));
            state.setCommandCursor(0);
        } else if (type == KeyType.Character && key.getCharacter() != null && !key.isCtrlDown() && !key.isAltDown()) {
            state.setInputBuffer(state.getInputBuffer() + key.getCharacter());
            state.setCommandCursor(0);
        }
    }

    private void requestOtlpToggle() {
        if (!otlpTransition.compareAndSet(false, true)) {
            return;
        }
        try {
            state.getTasks().submit(otlpReportExecutor, "切换遥测接收端", "", false,
                    () -> { }, task -> {
                        try {
                            if (task.beginCommit()) {
                                toggleOtlpCapture(task);
                            }
                        } finally {
                            otlpTransition.set(false);
                        }
                    });
        } catch (java.util.concurrent.RejectedExecutionException e) {
            otlpTransition.set(false);
        }
    }

    private synchronized void toggleOtlpCapture(TuiTasks.Task task) {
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
            Path extension = OtlpAgentArguments.getExtensionPath(agent);
            OtlpReceiver receiver = new OtlpReceiver(config.getOtlpPort(), Paths.get(config.getExportDir()),
                    null, config.getOtlpMaxCaptureBytes());
            receiver.start();
            state.setOtlpCapture(receiver, OtlpAgentArguments.forReceiver(receiver, agent, config.getOtlpSampleRate()));
            if (!Files.isRegularFile(agent)) {
                state.showToast("请将 opentelemetry-javaagent.jar 放在 capy.jar 同一目录", 5000L);
            } else if (!Files.isRegularFile(extension)) {
                state.showToast("未检测到 capy-request-stack.jar，将不采集请求线程栈和池指标", 5000L);
            }
        } catch (IOException | URISyntaxException e) {
            task.finish(TuiTasks.Status.FAILED, e.getMessage());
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
        if (receiver != null) {
            state.getTasks().submit(otlpReportExecutor, "生成遥测报告", receiver.getCaptureDirectory().getFileName().toString(),
                    false, null, task -> {
                        if (writeOtlpReport(receiver, true)) {
                            task.progress(receiver.getCaptureDirectory().resolve("analysis.html").toString());
                        } else {
                            task.finish(TuiTasks.Status.FAILED, "无法生成 HTML 报告");
                        }
                    });
        }
    }

    private void triggerOtlpAiAnalysis(OtlpReceiver receiver) {
        if (activeOtlpAiHandle.get() != null) {
            state.showToast("已有 AI 分析正在执行，按 u 查看任务", 4000L);
            return;
        }
        if (receiver == null) {
            state.showToast("请先启动遥测采集并收集压测数据", 3000L);
            return;
        }
        if (!config.getAiConfig().isConfigured()) {
            state.showToast("未配置 AI Key（请在 .env.local 填写 CAPY_AI_KEY）", 4000L);
            return;
        }
        if (reportRevision(receiver) <= 0) {
            state.showToast("当前尚未收到遥测数据，暂无法分析", 3000L);
            return;
        }
        submitOtlpAiAnalysis(receiver);
    }

    private String cancelOtlpAiAnalysis() {
        OpenAiChatStreamClient.StreamHandle handle = activeOtlpAiHandle.get();
        if (handle == null) {
            return "当前没有正在运行的 AI 分析任务。";
        }
        TuiTasks.Task task = otlpAiTask.get();
        if (task != null) {
            return task.cancel() ? "已请求取消 AI 分析。" : "当前阶段无法取消 AI 分析。";
        }
        handle.cancelAsync();
        return "已请求取消 AI 分析。";
    }

    private synchronized boolean submitOtlpAiAnalysis(OtlpReceiver receiver) {
        OpenAiChatStreamClient.StreamHandle handle = new OpenAiChatStreamClient.StreamHandle();
        if (!activeOtlpAiHandle.compareAndSet(null, handle)) {
            return false;
        }
        List<String> packages = state.getOtlpAppPackages();
        List<String> codePaths = state.getOtlpCodePaths();
        otlpAiStartMs = System.currentTimeMillis();
        state.setOtlpAiRunning(true);
        state.setOtlpAiStatus("[1/4] 正在汇总遥测数据…");
        state.showToast("正在生成 AI 压测分析…", 3000L);
        try {
            TuiTasks.Task task = state.getTasks().submit(otlpAiExecutor, "AI 压测分析",
                    receiver.getCaptureDirectory().getFileName().toString(), true, handle::cancelAsync,
                    job -> runOtlpAiAnalysis(receiver, packages, codePaths, handle, job));
            otlpAiTask.set(task);
            if (activeOtlpAiHandle.get() != handle) {
                otlpAiTask.compareAndSet(task, null);
            }
            return true;
        } catch (java.util.concurrent.RejectedExecutionException e) {
            state.setOtlpAiRunning(false);
            activeOtlpAiHandle.compareAndSet(handle, null);
            return false;
        }
    }

    private void runOtlpAiAnalysis(
            OtlpReceiver receiver,
            List<String> packages,
            List<String> codePaths,
            OpenAiChatStreamClient.StreamHandle handle,
            TuiTasks.Task task) {
        try {
            if (handle.isCancelled()) {
                state.setOtlpAiStatus("已取消本次 AI 分析。");
                task.finish(TuiTasks.Status.CANCELLED, "");
                return;
            }
            OtlpReportExporter.AiCacheSummary summary = OtlpReportExporter.analyze(
                    receiver.getCaptureDirectory(), packages, codePaths, config.getAiConfig(),
                    progress -> {
                        task.progress(progress);
                        if (state.getOtlpReceiver() == receiver && !handle.isCancelled()) {
                            state.setOtlpAiStatus(progress);
                        }
                    }, handle);
            if (summary.present && summary.status != OtlpReportExporter.AiStatus.CANCELLED) {
                if (!task.beginCommit()) {
                    if (state.getOtlpReceiver() == receiver) {
                        state.setOtlpAiStatus("已取消本次 AI 分析。");
                    }
                    return;
                }
                task.progress("正在生成 HTML 报告");
                if (!otlpReportExecutor.submit(() -> writeOtlpReport(receiver, false)).get()) {
                    throw new IOException("AI 分析已返回，生成 HTML 报告失败。");
                }
            }
            switch (summary.status) {
                case COMPLETE:
                    task.finish(TuiTasks.Status.DONE, receiver.getCaptureDirectory().resolve("analysis.html").toString());
                    break;
                case PARTIAL:
                    task.finish(TuiTasks.Status.PARTIAL, summary.errorMessage);
                    break;
                case CANCELLED:
                    task.finish(TuiTasks.Status.CANCELLED, "");
                    break;
                default:
                    task.finish(TuiTasks.Status.FAILED, summary.errorMessage);
            }
            if (state.getOtlpReceiver() == receiver) {
                String message;
                switch (summary.status) {
                    case COMPLETE:
                        message = "已完成（" + summary.model + "，" + summary.generatedAt + "）";
                        break;
                    case PARTIAL:
                        message = "部分完成：" + summary.errorMessage;
                        break;
                    case FAILED:
                        message = "失败：" + summary.errorMessage;
                        break;
                    case CANCELLED:
                        message = "已取消本次 AI 分析。";
                        break;
                    default:
                        message = "未生成 AI 分析，请检查采集数据和模型配置。";
                        break;
                }
                state.setOtlpAiStatus(message);
                state.showToast(message, 6000L);
            }
        } catch (Exception e) {
            task.finish(handle.isCancelled() ? TuiTasks.Status.CANCELLED : TuiTasks.Status.FAILED, e.getMessage());
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            if (state.getOtlpReceiver() == receiver) {
                String message = handle.isCancelled() ? "已取消本次 AI 分析。"
                        : "失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                state.setOtlpAiStatus(message);
                state.showToast(message, 6000L);
            }
        } finally {
            state.setOtlpAiRunning(false);
            otlpAiTask.compareAndSet(task, null);
            activeOtlpAiHandle.compareAndSet(handle, null);
        }
    }

    private String triggerOtlpAiFromWeb() {
        OtlpReceiver receiver = state.getOtlpReceiver();
        if (receiver == null) {
            return "请先在 Capy 中启动遥测采集并收集压测数据。";
        }
        if (!config.getAiConfig().isConfigured()) {
            return "未配置 AI Key（请在 .env.local 中填写 CAPY_AI_KEY 后重启 Capy）。";
        }
        if (reportRevision(receiver) <= 0) {
            return "当前尚未收到遥测数据，暂无法执行 AI 分析。";
        }
        return submitOtlpAiAnalysis(receiver) ? "已启动 AI 压测分析。"
                : "当前已有分析任务，或 Capy 正在退出。";
    }

    private OtlpWebServer.AiWebStatus currentWebAiStatus() {
        if (!config.getAiConfig().isConfigured()) {
            return new OtlpWebServer.AiWebStatus("unconfigured", "未配置 CAPY_AI_KEY（在 .env.local 填写后可启用 AI 诊断）");
        }
        OpenAiChatStreamClient.StreamHandle handle = activeOtlpAiHandle.get();
        if (handle != null) {
            String msg = handle.isCancelled() ? "正在取消 AI 分析…" : state.getOtlpAiStatus();
            long elapsedSec = otlpAiStartMs > 0L
                    ? Math.max(0L, (System.currentTimeMillis() - otlpAiStartMs) / 1000L) : 0L;
            String base = msg.isEmpty() ? "AI 正在反编译业务代码并分析中…" : msg;
            return new OtlpWebServer.AiWebStatus("running", base + "（已耗时 " + elapsedSec + "s）");
        }
        String status = state.getOtlpAiStatus();
        if (status.startsWith("失败") || status.startsWith("部分完成") || status.startsWith("已取消")) {
            return new OtlpWebServer.AiWebStatus(status.startsWith("失败") ? "error" : "idle", status);
        }
        OtlpReceiver receiver = state.getOtlpReceiver();
        if (receiver != null) {
            OtlpReportExporter.AiCacheSummary cached =
                    OtlpReportExporter.readCachedAiSummary(receiver.getCaptureDirectory());
            if (cached.present) {
                if (cached.success) {
                    String codeHint = cached.decompiledClassCount > 0
                            ? "（反编译 " + cached.decompiledClassCount + " 个业务类）" : "";
                    return new OtlpWebServer.AiWebStatus("done",
                            "AI 诊断已完成" + codeHint + " · " + cached.generatedAt);
                }
                if (cached.status == OtlpReportExporter.AiStatus.PARTIAL) {
                    return new OtlpWebServer.AiWebStatus("idle", "上次 AI 分析部分完成：" + cached.errorMessage);
                }
                return new OtlpWebServer.AiWebStatus("error",
                        "上次 AI 分析失败：" + cached.errorMessage);
            }
        }
        return new OtlpWebServer.AiWebStatus("idle",
                "AI 已就绪（" + config.getAiConfig().getModel() + "），点击「提交 AI 分析」生成报告");
    }

    private synchronized void toggleOtlpWeb() {
        if (otlpWebServer != null) {
            stopOtlpWeb();
        } else if (running.get()) {
            try {
                otlpWebServer = new OtlpWebServer(
                        config.getOtlpWebHost(),
                        config.getOtlpWebPort(),
                        state::getOtlpReceiver,
                        this::triggerOtlpAiFromWeb,
                        this::cancelOtlpAiAnalysis,
                        this::currentWebAiStatus);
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

    private boolean writeOtlpReport(OtlpReceiver receiver, boolean notify) {
        long revision = reportRevision(receiver);
        try {
            Path report = OtlpReportExporter.export(receiver.getCaptureDirectory(), state.getOtlpAppPackages());
            lastReportCapture = receiver;
            lastReportRevision = revision;
            if (state.getOtlpReceiver() == receiver) {
                state.setOtlpReport(report);
                if (notify) {
                    state.showToast("遥测报告已保存到采集目录的 analysis.html", 5000L);
                }
            }
            return true;
        } catch (IOException e) {
            if (state.getOtlpReceiver() == receiver) {
                state.showToast("生成遥测报告失败：" + e.getMessage(), 6000L);
            }
            return false;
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
        if (state.getActiveTab() != tabIdx) {
            riskDrillTab = -1;
        }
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
                + ") | 按 2-9 或 → 切诊断页，z 触发 AI 诊断", 3500L);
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
                if (sel.getTargetTabIndex() != 1) {
                    riskDrillTab = sel.getTargetTabIndex();
                }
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
            ThreadDumpSnapshot dump = state.getThreadDump();
            int count = state.isJstackPoolSubView() && dump != null
                    ? dump.getThreadPools().size() : ViewUtils.filterThreads(state).size();
            state.setJstackCursor(ViewUtils.clampCursor(state.getJstackCursor(), delta, count));
            state.setJstackDetailScroll(0);
        } else if (tab == 3) {
            com.capy.model.HotThreadReport report = state.getHotThreadReport();
            state.setHotCursor(ViewUtils.clampCursor(state.getHotCursor(), delta,
                    report == null ? 0 : report.getHotThreads().size()));
            state.setHotDetailScroll(0);
        } else if (tab == 4) {
            com.capy.model.LockAnalysisResult locks = state.getLockAnalysis();
            int count = locks == null ? 0 : locks.getContentions().size()
                    + (state.isLockShowConditionWaits() ? locks.getConditionWaits().size() : 0);
            state.setLockCursor(ViewUtils.clampCursor(state.getLockCursor(), delta, count));
            state.setLockDetailScroll(0);
        } else if (tab == 5) {
            StackDiffResult diff = state.getStackDiffResult();
            state.setDiffCursor(ViewUtils.clampCursor(state.getDiffCursor(), delta,
                    diff == null ? 0 : state.isDiffHotMethodSubView() ? diff.getHotMethods().size() : diff.getItems().size()));
            state.setDiffDetailScroll(0);
        } else if (tab == 6) {
            int max = Math.max(0, state.getGcSamplesCopy().size() - 1);
            state.setGcCursor(Math.max(0, Math.min(max, state.getGcCursor() + delta)));
        } else if (tab == 7) {
            state.setNetworkCursor(ViewUtils.clampCursor(state.getNetworkCursor(), delta, NetworkView.visibleRowCount(state)));
        } else if (tab == 8) {
            HeapDiffResult diff = state.getHeapDiffResult();
            HeapHistogramSnapshot snapshot = state.getHeapSnapshot();
            state.setHeapCursor(ViewUtils.clampCursor(state.getHeapCursor(), delta, state.isHeapDiffSubView()
                    ? diff == null ? 0 : diff.getItems().size() : snapshot == null ? 0 : snapshot.getItems().size()));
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
            triggerDeepResourceIfNeeded(state.getFocusedProcess());
        } else if (tab == 2) {
            state.setJstackFilter(val);
            state.setJstackCursor(0);
        } else if (tab == 7) {
            state.setNetworkFilter(val);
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

    private void applyOtlpAppPackagesInput(String val) {
        state.setOtlpAppPackagesFromInput(val);
        state.setActiveModal(AppState.ModalType.OTLP_CAPTURE);
        List<String> pkgs = state.getOtlpAppPackages();
        if (pkgs.isEmpty()) {
            state.showToast("已恢复业务包自动识别", 2500L);
        } else {
            state.showToast("已设置业务包：" + String.join(", ", pkgs), 3000L);
        }
        OtlpReceiver receiver = state.getOtlpReceiver();
        if (receiver != null && reportRevision(receiver) > 0) {
            lastReportRevision = -1L;
            exportOtlpReport(receiver);
        }
    }

    private void applyOtlpCodePathsInput(String val) {
        state.setOtlpCodePathsFromInput(val);
        state.setActiveModal(AppState.ModalType.OTLP_CAPTURE);
        List<String> paths = state.getOtlpCodePaths();
        if (paths.isEmpty()) {
            state.showToast("已清空反编译代码路径", 2500L);
        } else {
            state.showToast("已设置反编译路径：" + String.join(", ", paths), 3500L);
        }
    }

    // ---- 后台异步任务提交 ----

    private void submitWorker(String name, JavaProcessInfo proc, boolean cancellable,
            BiConsumer<TuiTasks.Task, Long> action) {
        long revision = state.getTargetRevision();
        String scope = proc == null ? "" : "PID " + proc.getPid();
        if (state.getTasks().hasActive(name, scope)) {
            return;
        }
        state.getTasks().submit(workerPool, name, scope, cancellable, null, task -> {
            if (proc != null && (!state.isTargetLocked(proc.getPid()) || state.getTargetRevision() != revision)) {
                task.finish(TuiTasks.Status.CANCELLED, "诊断目标已切换");
                return;
            }
            action.accept(task, revision);
        });
    }

    private boolean publishTarget(TuiTasks.Task task, long revision, Runnable action) {
        if (state.applyToTarget(revision, action)) {
            return true;
        }
        task.finish(TuiTasks.Status.CANCELLED, "诊断目标已切换");
        return false;
    }

    private void submitProcessScan(final boolean initialBoot) {
        submitWorker("扫描 Java 进程", null, false, (task, targetRevision) -> {
            List<JavaProcessInfo> list = diagnosticService.getProcessCollector().listJavaProcesses();
            state.setProcessList(list);
            if (initialBoot && config.getInitialPid() != null) {
                for (int i = 0; i < list.size(); i++) {
                    if (list.get(i).getPid() == config.getInitialPid().intValue()) {
                        state.lockTargetProcess(list.get(i));
                        state.restoreProcessCursor(list.get(i));
                        break;
                    }
                }
                if (!config.getJstackFiles().isEmpty() && state.getSelectedProcess() != null) {
                    loadOfflineFilesInternal(state.getSelectedProcess().getPid(), config.getJstackFiles(),
                            task, state.getTargetRevision());
                }
                if (state.getSelectedProcess() != null) {
                    state.setActiveTab(1);
                    triggerRiskInspection();
                }
            } else if (!list.isEmpty()) {
                triggerDeepResourceIfNeeded(state.getFocusedProcess());
            }
        });
    }

    private void triggerDeepResourceIfNeeded(JavaProcessInfo proc) {
        if (proc == null || state.getDeepLoadedPid() == proc.getPid()
                || pendingResourcePid.getAndSet(proc.getPid()) == proc.getPid()) {
            return;
        }
        workerPool.submit(() -> {
            try {
                if (!isFocusedProcess(proc)) {
                    return;
                }
                ProcessDeepResource deep = diagnosticService.getProcessCollector().collectDeepResource(
                        proc, diagnosticService.getGcCollector(), diagnosticService.getNetworkCollector(), state.getManualPort());
                synchronized (state) {
                    if (deep != null && isFocusedProcess(proc)) {
                        state.setSelectedDeepResource(deep);
                    }
                }
            } finally {
                pendingResourcePid.compareAndSet(proc.getPid(), -1);
            }
        });
    }

    private boolean isFocusedProcess(JavaProcessInfo proc) {
        JavaProcessInfo focused = state.getFocusedProcess();
        return focused == null ? state.isTargetLocked(proc.getPid()) : focused.getPid() == proc.getPid();
    }

    private DiagnosticReport collectInspection(JavaProcessInfo proc, long revision, TuiTasks.Task task,
            boolean full, boolean mask, boolean includeHeap) {
        InspectionInputs inputs;
        synchronized (state) {
            if (state.getTargetRevision() != revision) {
                task.finish(TuiTasks.Status.CANCELLED, "诊断目标已切换");
                return null;
            }
            inputs = new InspectionInputs(state, includeHeap);
        }
        return diagnosticService.runInspection(proc, full, mask, inputs.port, inputs.threadDump,
                inputs.hotThreads, inputs.stackFrames, inputs.gcSamples, inputs.gcSource,
                inputs.network, inputs.heap, inputs.heapDiff);
    }

    private void triggerRiskInspection() {
        final JavaProcessInfo proc = state.getSelectedProcess();
        if (proc == null) {
            return;
        }
        submitWorker("JVM 风险体检", proc, false, (task, targetRevision) -> {
            DiagnosticReport rep = collectInspection(proc, targetRevision, task, false,
                    state.isExportMaskSensitive(), true);
            if (rep == null) {
                return;
            }
            publishTarget(task, targetRevision, () -> {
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
            });
        });
    }

    private void triggerJstackCapture() {
        final JavaProcessInfo proc = state.getSelectedProcess();
        if (proc == null) {
            return;
        }
        submitWorker("采集 JStack", proc, false, (task, targetRevision) -> {
            com.capy.collector.ThreadDumpCollector.DumpCollectResult res =
                    diagnosticService.getThreadDumpCollector().capture(proc);
            if (res.isSuccess()) {
                publishTarget(task, targetRevision, () -> {
                    state.setThreadDump(res.getSnapshot());
                    state.setLockAnalysis(LockAnalyzer.analyze(res.getSnapshot()));
                    task.progress(res.getSnapshot().getTotalThreads() + " 个线程");
                });
            } else {
                task.finish(TuiTasks.Status.FAILED, res.getErrorMessage());
            }
        });
    }

    private void triggerOfflineJstackImport(final String pathInput) {
        final JavaProcessInfo proc = state.getSelectedProcess();
        if (proc == null || pathInput.isEmpty()) {
            return;
        }
        submitWorker("导入离线 JStack", proc, false, (task, targetRevision) -> {
            List<String> paths = Arrays.asList(pathInput.split(","));
            loadOfflineFilesInternal(proc.getPid(), paths, task, targetRevision);
        });
    }

    private void loadOfflineFilesInternal(int pid, List<String> paths, TuiTasks.Task task, long targetRevision) {
        try {
            List<ThreadDumpSnapshot> snaps = diagnosticService.getThreadDumpCollector().loadFromFiles(pid, paths);
            if (snaps.isEmpty()) {
                task.finish(TuiTasks.Status.FAILED, "未能从文件中解析出有效 JStack 线程数据");
                return;
            }
            if (publishTarget(task, targetRevision, () -> {
                for (ThreadDumpSnapshot snapshot : snaps) {
                    addStackSnapshot(snapshot);
                }
            })) {
                task.progress("已导入 " + snaps.size() + " 份堆栈快照");
            }
        } catch (IOException e) {
            task.finish(TuiTasks.Status.FAILED, e.getMessage());
        }
    }

    private void triggerHotThreadCapture() {
        final JavaProcessInfo proc = state.getSelectedProcess();
        if (proc == null) {
            return;
        }
        submitWorker("采集 CPU 热点", proc, false, (task, targetRevision) -> {
            com.capy.model.HotThreadReport report = diagnosticService.getHotThreadCollector().collect(
                    proc, state.getThreadDump());
            publishTarget(task, targetRevision, () -> state.setHotThreadReport(report));
        });
    }

    private void triggerSingleAppendCapture() {
        final JavaProcessInfo proc = state.getSelectedProcess();
        if (proc == null) {
            return;
        }
        submitWorker("追加堆栈快照", proc, false, (task, targetRevision) -> {
            com.capy.collector.ThreadDumpCollector.DumpCollectResult res =
                    diagnosticService.getThreadDumpCollector().capture(proc);
            if (res.isSuccess()) {
                publishTarget(task, targetRevision, () -> {
                    addStackSnapshot(res.getSnapshot());
                    task.progress("对比池已更新至 " + state.getDiffPoolCopy().size() + " 帧");
                });
            } else {
                task.finish(TuiTasks.Status.FAILED, res.getErrorMessage());
            }
        });
    }

    private void triggerMultiStackCapture() {
        final JavaProcessInfo proc = state.getSelectedProcess();
        if (proc == null) {
            return;
        }
        submitWorker("连续采集堆栈", proc, true, (task, targetRevision) -> {
            int count = config.getDiffCount();
            task.progress("0/" + count + " 帧");
            try {
                for (int i = 0; i < count; i++) {
                    if (task.isCancellationRequested() || (i > 0 && !task.waitUntilNextStep(config.getDiffIntervalMs()))) {
                        return;
                    }
                    if (state.getTargetRevision() != targetRevision) {
                        task.finish(TuiTasks.Status.CANCELLED, "诊断目标已切换");
                        return;
                    }
                    com.capy.collector.ThreadDumpCollector.DumpCollectResult res =
                            diagnosticService.getThreadDumpCollector().capture(proc);
                    if (!res.isSuccess()) {
                        task.finish(i == 0 ? TuiTasks.Status.FAILED : TuiTasks.Status.PARTIAL, res.getErrorMessage());
                        return;
                    }
                    if (!publishTarget(task, targetRevision, () -> addStackSnapshot(res.getSnapshot()))) {
                        return;
                    }
                    task.progress((i + 1) + "/" + count + " 帧");
                }
            } catch (InterruptedException e) {
                task.finish(TuiTasks.Status.CANCELLED, "采集已中断");
                Thread.currentThread().interrupt();
            }
        });
    }

    private void addStackSnapshot(ThreadDumpSnapshot snapshot) {
        List<ThreadDumpSnapshot> pool = state.getDiffPoolCopy();
        pool.add(snapshot);
        StackDiffResult diff = pool.size() >= 2 ? StackDiffAnalyzer.analyze(pool) : null;
        state.addDiffSnapshot(snapshot, diff);
        state.setThreadDump(snapshot);
        state.setLockAnalysis(LockAnalyzer.analyze(snapshot));
    }

    private void triggerSingleGcSample() {
        final JavaProcessInfo proc = state.getSelectedProcess();
        if (proc == null) {
            return;
        }
        submitWorker("采集 GC", proc, false, (task, targetRevision) -> {
            GcCollector.GcCollectResult res = diagnosticService.getGcCollector().collectSingle(proc);
            if (res.isSuccess()) {
                publishTarget(task, targetRevision, () -> state.appendGcPoints(res.getLogSeries(), res.getSourceNote()));
            } else {
                task.finish(TuiTasks.Status.FAILED, res.getErrorMessage());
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
                long revision = state.getTargetRevision();
                JavaProcessInfo proc = state.getSelectedProcess();
                if (proc == null) {
                    return;
                }
                GcCollector.GcCollectResult res = diagnosticService.getGcCollector().collectSingle(proc);
                if (res.isSuccess()) {
                    state.applyToTarget(revision, () -> {
                        if (state.isGcRecording()) {
                            state.appendGcPoints(res.getLogSeries(), res.getSourceNote());
                        }
                    });
                }
            }
        }, config.getGcIntervalMs(), config.getGcIntervalMs(), TimeUnit.MILLISECONDS);
    }

    private void triggerNetworkCapture() {
        final JavaProcessInfo proc = state.getSelectedProcess();
        if (proc == null) {
            return;
        }
        submitWorker("采集网络连接", proc, false, (task, targetRevision) -> {
            NetworkAnalysisResult net = diagnosticService.getNetworkCollector().collect(
                    proc, state.getManualPort());
            publishTarget(task, targetRevision, () -> state.setNetworkResult(net));
        });
    }

    private void triggerManualHeapHistogram() {
        final JavaProcessInfo proc = state.getSelectedProcess();
        if (proc == null) {
            return;
        }
        submitWorker("采集堆直方图", proc, false, (task, targetRevision) -> {
            HeapHistogramSnapshot prev = state.getHeapSnapshot();
            HeapHistogramSnapshot cur = diagnosticService.getHeapHistogramCollector().capture(proc);
            HeapDiffResult diff = (prev != null && !prev.getItems().isEmpty() && !cur.getItems().isEmpty())
                    ? HeapHistogramParser.diff(prev, cur)
                    : null;
            if (publishTarget(task, targetRevision, () -> state.setHeapSnapshot(cur, diff))) {
                if (cur.getItems().isEmpty() && !cur.getNote().isEmpty()) {
                    task.finish(TuiTasks.Status.FAILED, cur.getNote());
                } else {
                    task.progress(cur.getNote().isEmpty() ? cur.getItems().size() + " 个类" : cur.getNote());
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
        submitWorker("导出 HTML 巡检报告", proc, true, (task, targetRevision) -> {
            try {
                DiagnosticReport rep = collectInspection(proc, targetRevision, task, full, mask, true);
                if (rep == null || !task.beginCommit()) {
                    return;
                }
                File file = ReportExporter.exportHtml(rep, config.getExportDir());
                task.progress(file.getAbsolutePath());
            } catch (IOException e) {
                task.finish(TuiTasks.Status.FAILED, e.getMessage());
            }
        });
    }

    private void triggerHostTuningAnalysis() {
        submitWorker("宿主机容量评估", null, false, (task, targetRevision) -> {
            HostCapacityTuningReport report = diagnosticService.runHostCapacityTuning(state.getProcessList());
            state.setHostTuningReport(report);
            state.showToast("容量与参数评估完成（共 " + report.getVmCount() + " 个 VM，承诺占比 "
                    + FormatUtils.formatPercent(report.getMemoryOversubscribePct()) + "）", 3000L);
        });
    }

    private void triggerHostTuningExport() {
        submitWorker("导出容量调优报告", null, true, (task, targetRevision) -> {
            try {
                HostCapacityTuningReport rep = state.getHostTuningReport();
                if (rep == null) {
                    rep = diagnosticService.runHostCapacityTuning(state.getProcessList());
                    state.setHostTuningReport(rep);
                }
                if (!task.beginCommit()) {
                    return;
                }
                File file = ReportExporter.exportHostTuningHtml(rep, config.getExportDir());
                task.progress(file.getAbsolutePath());
            } catch (IOException e) {
                task.finish(TuiTasks.Status.FAILED, e.getMessage());
            }
        });
    }

    private void openAiDiagnosisForCurrentTarget() {
        AiDiagnosisSession active = state.getAiSession();
        if (hasAiWork(active)) {
            state.setActiveModal(AppState.ModalType.AI_DIAGNOSIS);
            state.setAiInputFocused(false);
            return;
        }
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

    private static boolean isAiPromptModal(AppState.ModalType modal) {
        return modal == AppState.ModalType.AI_CHAT || modal == AppState.ModalType.AI_DIAGNOSIS;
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
        if (kt == KeyType.Tab || kt == KeyType.ReverseTab) {
            state.setAiInputFocused(!state.isAiInputFocused());
            return;
        }
        if (state.isAiInputFocused() && kt != KeyType.PageUp && kt != KeyType.PageDown) {
            handleAiPromptKey(modal, key);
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
        if (kt == KeyType.Home || kt == KeyType.End) {
            scrollAiModal(kt == KeyType.Home ? -state.getAiModalLastMaxScroll() : state.getAiModalLastMaxScroll());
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
            state.showToast("已请求停止当前 AI 生成", 2000L);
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

    private void handleAiPromptKey(AppState.ModalType modal, KeyStroke key) {
        AiPromptEditor editor = state.getAiPromptEditor();
        switch (key.getKeyType()) {
            case ArrowLeft:
                editor.moveLeft();
                break;
            case ArrowRight:
                editor.moveRight();
                break;
            case ArrowUp:
                editor.moveVertically(-1);
                break;
            case ArrowDown:
                editor.moveVertically(1);
                break;
            case Home:
                editor.moveToLineStart();
                break;
            case End:
                editor.moveToLineEnd();
                break;
            case Backspace:
                editor.backspace();
                break;
            case Delete:
                editor.delete();
                break;
            case Enter:
                if (key.isShiftDown() || key.isAltDown()) {
                    editor.insert("\n");
                } else {
                    String userText = editor.getText();
                    if (!userText.trim().isEmpty()) {
                        submitAiFollowUpMessage(modal, userText);
                    }
                }
                break;
            case Character:
                char ch = key.getCharacter();
                if (key.isCtrlDown()) {
                    handleAiPromptShortcut(modal, editor, Character.toLowerCase(ch));
                } else if (!key.isAltDown() && !Character.isISOControl(ch)) {
                    editor.insert(String.valueOf(ch));
                }
                break;
            default:
                break;
        }
    }

    private void handleAiPromptShortcut(AppState.ModalType modal, AiPromptEditor editor, char key) {
        if (key == 'g') {
            editor.insert("\n");
        } else if (key == 'a') {
            editor.moveToLineStart();
        } else if (key == 'e') {
            editor.moveToLineEnd();
        } else if (key == 'u') {
            editor.setText("");
        } else if (key == 's') {
            cancelActiveAiDiagnosis();
            state.showToast("已请求停止当前 AI 生成", 2000L);
        } else if (key == 'n' && modal == AppState.ModalType.AI_CHAT) {
            startNewAiChatSession();
        } else if (key == 'l' && modal == AppState.ModalType.AI_CHAT) {
            openAiChatHistoryView();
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
                state.showToast("已请求停止当前 AI 对话", 2000L);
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
                state.showToast("已请求停止当前 AI 对话", 2000L);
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
        cancelAi(target);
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
        if (hasAiWork(state.getAiSession())) {
            state.showToast("已有 AI 诊断正在执行，按 u 查看任务", 2500L);
            return;
        }
        final long targetRevision = state.getTargetRevision();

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
        submitAiTask(session, handle, task -> {
            if (state.getTargetRevision() != targetRevision) {
                session.markCancelled();
                task.finish(TuiTasks.Status.CANCELLED, "诊断目标已切换");
                return;
            }
            DiagnosticReport report = collectInspection(proc, targetRevision, task, false,
                    state.isExportMaskSensitive(), false);
            if (report == null || handle.isCancelled()) {
                session.markCancelled();
                return;
            }

            // 同步回写本次补采到的非堆维度数据，供各视图复用
            state.applyToTarget(targetRevision, () -> {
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
            });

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
        if (hasAiWork(session)) {
            state.showToast("该会话已有任务，完成后可继续追问", 2500L);
            return;
        }
        if (modal == AppState.ModalType.AI_CHAT) {
            session.setSystemPrompt(AiDiagnosticContextBuilder.buildFreeChatSystemPrompt(state.getAiToolMode()));
            session.setDraftInput("");
        } else {
            session.setSystemPrompt(AiDiagnosticContextBuilder.buildDiagnosisSystemPrompt(state.getAiToolMode()));
        }
        state.setAiInputBuffer("");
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
        if (hasAiWork(chatSession)) {
            state.showToast("该会话已有任务，完成后可重试", 2500L);
            return;
        }
        chatSession.setSystemPrompt(AiDiagnosticContextBuilder.buildFreeChatSystemPrompt(state.getAiToolMode()));
        String retried = chatSession.prepareRetryLastUserTurn("正在重试最后一次提问");
        if (retried.isEmpty()) {
            return;
        }
        state.setAiModalAutoFollow(true);
        dispatchAsyncSessionStream(chatSession, aiConfig);
    }

    private void dispatchAsyncSessionStream(AiDiagnosisSession session, AiConfig aiConfig) {
        OpenAiChatStreamClient.StreamHandle handle = new OpenAiChatStreamClient.StreamHandle();
        AiToolMode toolMode = state.getAiToolMode();
        submitAiTask(session, handle, task -> aiAgentHarness.runTurn(aiConfig, session, toolMode, handle));
    }

    private void submitAiTask(AiDiagnosisSession session, OpenAiChatStreamClient.StreamHandle handle,
            AiAction action) {
        AiWork work = new AiWork(session);
        AiDiagnosisSession.Snapshot snapshot = session.snapshot();
        boolean chat = snapshot.getMode() == AiDiagnosisSession.Mode.FREE_CHAT;
        String name = chat ? "AI 对话" : "AI 诊断";
        String target = chat ? "会话 #" + snapshot.getSequenceNo() : "PID " + snapshot.getTargetPid();
        synchronized (aiWork) {
            aiWork.add(work);
            try {
                work.task = state.getTasks().submit(aiExecutor, name, target, true, () -> {
                    handle.cancelAsync();
                    session.markCancelled();
                }, task -> {
                    try {
                        if (!task.isCancellationRequested()) {
                            task.observe(() -> session.snapshot().getStatusMessage());
                            action.run(task);
                        }
                    } catch (IOException | RuntimeException e) {
                        if (!handle.isCancelled()) {
                            session.markFailed(e.getMessage());
                        }
                    } finally {
                        AiDiagnosisSession.Snapshot result = session.snapshot();
                        if (task.isCancellationRequested() || result.getStatus() == AiDiagnosisSession.Status.CANCELLED) {
                            task.finish(TuiTasks.Status.CANCELLED, result.getStatusMessage());
                        } else if (result.getStatus() == AiDiagnosisSession.Status.FAILED) {
                            task.finish(TuiTasks.Status.FAILED, result.getErrorMessage());
                        } else {
                            task.finish(TuiTasks.Status.DONE, result.getStatusMessage());
                        }
                        synchronized (aiWork) {
                            aiWork.remove(work);
                        }
                    }
                });
                work.task.enableSessionLink();
            } catch (java.util.concurrent.RejectedExecutionException e) {
                aiWork.remove(work);
                session.markFailed("AI 执行器已关闭");
            }
        }
    }

    private boolean hasAiWork(AiDiagnosisSession session) {
        synchronized (aiWork) {
            return aiWork.stream().anyMatch(work -> work.session == session);
        }
    }

    private void cancelAi(AiDiagnosisSession session) {
        synchronized (aiWork) {
            for (AiWork work : aiWork) {
                if (work.session == session) {
                    work.task.cancel();
                    return;
                }
            }
        }
    }

    private void cancelActiveAiDiagnosis() {
        state.setAiApprovalInputBuffer("");
        cancelAi(state.getActiveModal() == AppState.ModalType.AI_CHAT ? state.getAiChatSession() : state.getAiSession());
    }

    private void cancelAllAi() {
        synchronized (aiWork) {
            for (AiWork work : aiWork) {
                work.task.cancel();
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
