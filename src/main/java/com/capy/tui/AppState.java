package com.capy.tui;

import com.capy.ai.AiDiagnosisSession;
import com.capy.ai.AiToolMode;
import com.capy.config.AppConfig;
import com.capy.model.GcAnalysisSummary;
import com.capy.model.GcSamplePoint;
import com.capy.model.HeapDiffResult;
import com.capy.model.HeapHistogramSnapshot;
import com.capy.model.HostCapacityTuningReport;
import com.capy.model.HotThreadReport;
import com.capy.model.JavaProcessInfo;
import com.capy.model.LockAnalysisResult;
import com.capy.model.NetworkAnalysisResult;
import com.capy.model.ProcessDeepResource;
import com.capy.model.RiskDiagnosisResult;
import com.capy.model.StackDiffResult;
import com.capy.model.ThreadDumpSnapshot;
import com.capy.model.ThreadInfo;
import com.capy.otlp.OtlpReceiver;
import com.capy.parser.GcAnalyzer;
import com.capy.tui.view.ViewUtils;
import com.capy.tui.view.NetworkView;
import com.capy.util.OsDetector;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * TUI 全局共享状态机（线程安全读写，管理选中进程、采集缓存、GC 录制状态与各视图光标）。
 */
public class AppState {

    public static final String[] TAB_TITLES = new String[]{
            "[1]应用发现", "[2]一键体检", "[3]JStack", "[4]CPU热点",
            "[5]锁分析", "[6]堆栈对比", "[7]GC采样", "[8]网络聚合", "[9]堆直方图", "[0]容量调优"
    };

    public enum SortMode {
        CPU("CPU%"),
        MEM("内存%"),
        PID("PID");

        private final String label;

        SortMode(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }

        public SortMode next() {
            SortMode[] vals = values();
            return vals[(ordinal() + 1) % vals.length];
        }
    }

    public enum ModalType {
        NONE,
        HELP,
        COMMANDS,
        TASKS,
        EXPORT,
        OTLP_CAPTURE,
        INPUT_FILTER,
        INPUT_OFFLINE_JSTACK,
        INPUT_PORT,
        INPUT_APP_PACKAGES,
        INPUT_CODE_PATHS,
        AI_DIAGNOSIS,
        AI_CHAT
    }

    private final AppConfig config;

    // 当前导航与焦点
    private volatile int activeTab = 0;
    private final boolean[] detailFocus = new boolean[TAB_TITLES.length];
    private volatile ModalType activeModal = ModalType.NONE;
    private int modalScroll;
    private int modalScrollLimit;
    private final TuiTasks tasks = new TuiTasks();
    private ModalType utilityParent = ModalType.NONE;
    private int utilityParentScroll;
    private int commandCursor;
    private TuiTasks.Task selectedTask;
    private volatile String inputBuffer = "";
    private volatile String toastMessage = "";
    private volatile long toastExpireMs = 0L;
    private volatile OtlpReceiver otlpReceiver;
    private volatile List<String> otlpAgentArguments = Collections.emptyList();
    private volatile boolean otlpArgumentsVisible;
    private volatile Path otlpReport;
    private volatile String otlpWebUrl = "";
    private volatile List<String> otlpAppPackages = Collections.emptyList();
    private volatile List<String> otlpCodePaths = Collections.emptyList();
    private volatile boolean otlpAiRunning = false;
    private volatile String otlpAiStatus = "";

    // 导出弹窗选项
    private volatile boolean exportFullMode = false;
    private volatile boolean exportMaskSensitive;

    // 进程发现与目标锁定
    private volatile List<JavaProcessInfo> processList = Collections.emptyList();
    private volatile int processCursor = 0;
    private volatile int processDetailScroll = 0;
    private volatile SortMode processSortMode = SortMode.CPU;
    private volatile String processFilter = "";
    private volatile JavaProcessInfo selectedProcess = null;
    private volatile long targetRevision;
    private volatile ProcessDeepResource selectedDeepResource = null;
    private volatile int deepLoadedPid = -1;

    // 一键体检
    private volatile RiskDiagnosisResult riskResult = null;
    private volatile int riskCursor = 0;
    private volatile int riskDetailScroll = 0;

    // JStack & 线程池
    private volatile ThreadDumpSnapshot threadDump = null;
    private volatile boolean jstackPoolSubView = false;
    private volatile ThreadInfo.ThreadState jstackStateFilter = null;
    private volatile String jstackFilter = "";
    private volatile int jstackCursor = 0;
    private volatile int jstackDetailScroll = 0;

    // CPU 热点
    private volatile HotThreadReport hotThreadReport = null;
    private volatile int hotCursor = 0;
    private volatile int hotDetailScroll = 0;

    // 锁分析
    private volatile LockAnalysisResult lockAnalysis = null;
    private volatile boolean lockShowConditionWaits = false;
    private volatile int lockCursor = 0;
    private volatile int lockDetailScroll = 0;

    // 多次堆栈对比
    private final List<ThreadDumpSnapshot> diffPool = new ArrayList<ThreadDumpSnapshot>();
    private volatile StackDiffResult stackDiffResult = null;
    private volatile boolean diffHotMethodSubView = false;
    private volatile int diffCursor = 0;
    private volatile int diffDetailScroll = 0;

    // GC 采样（支持后台录制）
    private final List<GcSamplePoint> gcSamples = new ArrayList<GcSamplePoint>();
    private volatile String gcSourceDescription = "";
    private volatile GcAnalysisSummary gcSummary = null;
    private volatile boolean gcRecording = false;
    private volatile int gcCursor = 0;

    // 网络四维聚合
    private volatile NetworkAnalysisResult networkResult = null;
    private volatile int networkSubView = 0; // 0=远端IP:端口, 1=远端IP汇总, 2=本地监听, 3=原始明细
    private volatile String networkFilter = "";
    private volatile Integer manualPort;
    private volatile int networkCursor = 0;

    // 堆直方图（手动触发）
    private volatile HeapHistogramSnapshot heapSnapshot = null;
    private volatile HeapHistogramSnapshot previousHeapSnapshot = null;
    private volatile HeapDiffResult heapDiffResult = null;
    private volatile boolean heapDiffSubView = false;
    private volatile int heapCursor = 0;

    // 宿主机容量与多 VM 参数调优
    private volatile HostCapacityTuningReport hostTuningReport = null;
    private volatile int tuningCursor = 0;
    private volatile int tuningDetailScroll = 0;

    // AI 流式辅助诊断与自由多轮对话会话、输入与滚动控制
    private volatile AiDiagnosisSession aiSession = null;
    private final List<AiDiagnosisSession> aiChatSessions = new ArrayList<AiDiagnosisSession>();
    private volatile int activeAiChatSessionIndex = -1;
    private volatile boolean aiChatHistoryView = false;
    private volatile int aiChatHistoryCursor = 0;
    private final AiPromptEditor aiPromptEditor = new AiPromptEditor();
    private volatile String aiApprovalInputBuffer = "";
    private volatile boolean aiInputFocused = false;
    private volatile int aiModalScroll = 0;
    private volatile boolean aiModalAutoFollow = true;
    private volatile int aiModalLastMaxScroll = 0;
    private volatile AiToolMode aiToolMode = AiToolMode.READ_AND_APPROVE_OPS;

    public AppState(AppConfig config) {
        this.config = config == null ? AppConfig.defaults() : config;
        this.exportMaskSensitive = this.config.isMaskSensitiveArgs();
        this.manualPort = this.config.getManualPort();
        this.otlpAppPackages = this.config.getAppPackages();
        this.otlpCodePaths = this.config.getCodePaths();
    }

    public synchronized void lockTargetProcess(JavaProcessInfo proc) {
        if (proc == null) {
            return;
        }
        boolean changed = (selectedProcess == null || selectedProcess.getPid() != proc.getPid());
        this.selectedProcess = proc;
        if (changed) {
            targetRevision++;
            this.gcRecording = false;
            if (this.selectedDeepResource == null || this.selectedDeepResource.getPid() != proc.getPid()) {
                this.selectedDeepResource = null;
                this.deepLoadedPid = -1;
            }
            resetTargetDiagnosticCaches();
        }
    }

    /**
     * 解除当前已锁定的目标进程并清空其关联诊断缓存。
     */
    public synchronized void unlockTargetProcess() {
        targetRevision++;
        this.selectedProcess = null;
        this.gcRecording = false;
        resetTargetDiagnosticCaches();
    }

    public boolean isTargetLocked(int pid) {
        JavaProcessInfo proc = this.selectedProcess;
        return proc != null && proc.getPid() == pid;
    }

    public long getTargetRevision() {
        return targetRevision;
    }

    public synchronized boolean applyToTarget(long revision, Runnable action) {
        if (targetRevision != revision) {
            return false;
        }
        action.run();
        return true;
    }

    private void resetTargetDiagnosticCaches() {
        this.riskResult = null;
        this.riskCursor = 0;
        this.riskDetailScroll = 0;
        this.threadDump = null;
        this.jstackCursor = 0;
        this.jstackDetailScroll = 0;
        this.hotThreadReport = null;
        this.hotCursor = 0;
        this.hotDetailScroll = 0;
        this.lockAnalysis = null;
        this.lockCursor = 0;
        this.lockDetailScroll = 0;
        this.diffPool.clear();
        this.stackDiffResult = null;
        this.diffCursor = 0;
        this.diffDetailScroll = 0;
        this.gcSamples.clear();
        this.gcSourceDescription = "";
        this.gcSummary = null;
        this.gcCursor = 0;
        this.networkResult = null;
        this.networkCursor = 0;
        this.heapSnapshot = null;
        this.previousHeapSnapshot = null;
        this.heapDiffResult = null;
        this.heapCursor = 0;
        this.aiSession = null;
        this.aiModalScroll = 0;
        this.aiModalAutoFollow = true;
        this.aiModalLastMaxScroll = 0;
    }

    public boolean isReadOnlyMode() {
        return selectedProcess != null && OsDetector.isReadOnlyFor(selectedProcess.getOwnerUser());
    }

    public synchronized void addDiffSnapshot(ThreadDumpSnapshot snap, StackDiffResult diffResult) {
        if (snap != null) {
            diffPool.add(snap);
        }
        this.stackDiffResult = diffResult;
    }

    public synchronized List<ThreadDumpSnapshot> getDiffPoolCopy() {
        return new ArrayList<ThreadDumpSnapshot>(diffPool);
    }

    public synchronized void clearDiffPool() {
        diffPool.clear();
        stackDiffResult = null;
        diffCursor = 0;
        diffDetailScroll = 0;
    }

    public synchronized void appendGcPoints(List<GcSamplePoint> points, String sourceDesc) {
        if (points == null || points.isEmpty()) {
            return;
        }
        if (sourceDesc != null && !sourceDesc.isEmpty()) {
            this.gcSourceDescription = sourceDesc;
        }
        // 如果是 GC 日志序列直接替换展示，避免反复追加重复日志行
        if (points.size() > 1 && "gc-log".equals(points.get(0).getSourceType())) {
            gcSamples.clear();
            gcSamples.addAll(points);
        } else {
            for (int i = 0; i < points.size(); i++) {
                gcSamples.add(points.get(i));
            }
            while (gcSamples.size() > 180) {
                gcSamples.remove(0);
            }
        }
        this.gcSummary = GcAnalyzer.summarize(gcSamples, this.gcSourceDescription);
    }

    public synchronized void clearGcSamples() {
        gcSamples.clear();
        gcSummary = null;
        gcCursor = 0;
    }

    public synchronized List<GcSamplePoint> getGcSamplesCopy() {
        return new ArrayList<GcSamplePoint>(gcSamples);
    }

    public void showToast(String msg, long durationMs) {
        this.toastMessage = msg == null ? "" : msg;
        this.toastExpireMs = System.currentTimeMillis() + durationMs;
    }

    public String getActiveToast() {
        if (toastMessage.isEmpty() || System.currentTimeMillis() > toastExpireMs) {
            return "";
        }
        return toastMessage;
    }

    // ---- Getters & Setters ----

    public AppConfig getConfig() {
        return config;
    }

    public int getActiveTab() {
        return activeTab;
    }

    public synchronized void setActiveTab(int activeTab) {
        this.activeTab = Math.max(0, Math.min(TAB_TITLES.length - 1, activeTab));
    }

    public synchronized boolean supportsDetailFocus() {
        switch (activeTab) {
            case 0:
                return selectedProcess != null || !processList.isEmpty();
            case 1:
                return riskResult != null;
            case 2:
                return threadDump != null && !jstackPoolSubView;
            case 3:
                return hotThreadReport != null;
            case 4:
                return lockAnalysis != null;
            case 5:
                return stackDiffResult != null && !diffHotMethodSubView;
            case 9:
                return hostTuningReport != null;
            default:
                return false;
        }
    }

    public synchronized boolean isDetailFocus() {
        return detailFocus[activeTab] && supportsDetailFocus();
    }

    public synchronized void setDetailFocus(boolean focused) {
        detailFocus[activeTab] = focused && supportsDetailFocus();
    }

    public ModalType getActiveModal() {
        return activeModal;
    }

    public OtlpReceiver getOtlpReceiver() {
        return otlpReceiver;
    }

    public List<String> getOtlpAgentArguments() {
        return otlpAgentArguments;
    }

    public void setOtlpCapture(OtlpReceiver receiver, List<String> agentArguments) {
        otlpAgentArguments = agentArguments;
        otlpArgumentsVisible = false;
        otlpReport = null;
        otlpAiStatus = "";
        otlpReceiver = receiver;
    }

    public boolean isOtlpArgumentsVisible() {
        return otlpArgumentsVisible;
    }

    public void toggleOtlpArguments() {
        otlpArgumentsVisible = !otlpArgumentsVisible;
    }

    public Path getOtlpReport() {
        return otlpReport;
    }

    public void setOtlpReport(Path report) {
        otlpReport = report;
    }

    public String getOtlpWebUrl() {
        return otlpWebUrl;
    }

    public void setOtlpWebUrl(String url) {
        otlpWebUrl = url;
    }

    public List<String> getOtlpAppPackages() {
        return otlpAppPackages;
    }

    public void setOtlpAppPackagesFromInput(String rawInput) {
        if (rawInput == null || rawInput.trim().isEmpty()) {
            otlpAppPackages = Collections.emptyList();
            return;
        }
        String[] tokens = rawInput.trim().split("[,，;；\\s]+");
        List<String> cleaned = new ArrayList<String>(tokens.length);
        for (String token : tokens) {
            String pkg = token.trim();
            while (pkg.endsWith(".")) {
                pkg = pkg.substring(0, pkg.length() - 1).trim();
            }
            if (!pkg.isEmpty() && !cleaned.contains(pkg)) {
                cleaned.add(pkg);
            }
        }
        otlpAppPackages = cleaned.isEmpty()
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(cleaned);
    }

    public String formatOtlpAppPackages() {
        return otlpAppPackages.isEmpty() ? "" : String.join(",", otlpAppPackages);
    }

    public List<String> getOtlpCodePaths() {
        return otlpCodePaths;
    }

    public void setOtlpCodePathsFromInput(String rawInput) {
        if (rawInput == null || rawInput.trim().isEmpty()) {
            otlpCodePaths = Collections.emptyList();
            return;
        }
        String[] tokens = rawInput.trim().split("[,，;；]+");
        List<String> cleaned = new ArrayList<String>(tokens.length);
        for (String token : tokens) {
            String path = token.trim();
            if (!path.isEmpty() && !cleaned.contains(path)) {
                cleaned.add(path);
            }
        }
        otlpCodePaths = cleaned.isEmpty()
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(cleaned);
    }

    public String formatOtlpCodePaths() {
        return otlpCodePaths.isEmpty() ? "" : String.join(",", otlpCodePaths);
    }

    public boolean isOtlpAiRunning() {
        return otlpAiRunning;
    }

    public void setOtlpAiRunning(boolean running) {
        this.otlpAiRunning = running;
    }

    public String getOtlpAiStatus() {
        return otlpAiStatus;
    }

    public void setOtlpAiStatus(String status) {
        this.otlpAiStatus = status == null ? "" : status;
    }

    public void setActiveModal(ModalType activeModal) {
        this.activeModal = activeModal;
        modalScroll = 0;
        modalScrollLimit = 0;
    }

    public int getModalScroll() {
        return modalScroll;
    }

    public void setModalScrollLimit(int limit) {
        modalScrollLimit = limit;
        scrollModal(0);
    }

    public void scrollModal(int delta) {
        modalScroll = Math.max(0, (int) Math.min(modalScrollLimit, (long) modalScroll + delta));
    }

    public TuiTasks getTasks() {
        return tasks;
    }

    public ModalType getUtilityParent() {
        return utilityParent;
    }

    public void openUtility(ModalType modal) {
        utilityParent = activeModal;
        utilityParentScroll = modalScroll;
        commandCursor = 0;
        if (modal == ModalType.COMMANDS) {
            inputBuffer = "";
        } else if (modal == ModalType.TASKS) {
            selectedTask = tasks.primary();
        }
        setActiveModal(modal);
    }

    public void closeUtility() {
        setActiveModal(utilityParent);
        modalScroll = utilityParentScroll;
        utilityParent = ModalType.NONE;
    }

    public int getCommandCursor() {
        return commandCursor;
    }

    public void setCommandCursor(int cursor) {
        commandCursor = cursor;
    }

    public TuiTasks.Task getSelectedTask() {
        return selectedTask;
    }

    public void setSelectedTask(TuiTasks.Task task) {
        selectedTask = task;
    }

    public String getInputBuffer() {
        return inputBuffer;
    }

    public void setInputBuffer(String inputBuffer) {
        this.inputBuffer = inputBuffer == null ? "" : inputBuffer;
    }

    public boolean isExportFullMode() {
        return exportFullMode;
    }

    public void setExportFullMode(boolean exportFullMode) {
        this.exportFullMode = exportFullMode;
    }

    public boolean isExportMaskSensitive() {
        return exportMaskSensitive;
    }

    public void setExportMaskSensitive(boolean exportMaskSensitive) {
        this.exportMaskSensitive = exportMaskSensitive;
    }

    public List<JavaProcessInfo> getProcessList() {
        return processList;
    }

    public synchronized void setProcessList(List<JavaProcessInfo> processList) {
        JavaProcessInfo focused = getFocusedProcess();
        this.processList = processList == null ? Collections.<JavaProcessInfo>emptyList() : processList;
        restoreProcessCursor(focused);
    }

    public int getProcessCursor() {
        return processCursor;
    }

    public synchronized void setProcessCursor(int processCursor) {
        this.processCursor = Math.max(0, processCursor);
    }

    public synchronized JavaProcessInfo getFocusedProcess() {
        List<JavaProcessInfo> list = ViewUtils.filterAndSortProcesses(this);
        return list.isEmpty() ? null : list.get(Math.min(processCursor, list.size() - 1));
    }

    public synchronized void restoreProcessCursor(JavaProcessInfo previous) {
        List<JavaProcessInfo> list = ViewUtils.filterAndSortProcesses(this);
        if (previous != null) {
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i).getPid() == previous.getPid()) {
                    processCursor = i;
                    return;
                }
            }
        }
        processCursor = Math.max(0, Math.min(processCursor, list.size() - 1));
        processDetailScroll = 0;
    }

    public int getProcessDetailScroll() {
        return processDetailScroll;
    }

    public void setProcessDetailScroll(int processDetailScroll) {
        this.processDetailScroll = Math.max(0, processDetailScroll);
    }

    public SortMode getProcessSortMode() {
        return processSortMode;
    }

    public synchronized void setProcessSortMode(SortMode processSortMode) {
        JavaProcessInfo focused = getFocusedProcess();
        this.processSortMode = processSortMode;
        restoreProcessCursor(focused);
    }

    public String getProcessFilter() {
        return processFilter;
    }

    public synchronized void setProcessFilter(String processFilter) {
        JavaProcessInfo focused = getFocusedProcess();
        this.processFilter = processFilter == null ? "" : processFilter;
        restoreProcessCursor(focused == null ? selectedProcess : focused);
    }

    public JavaProcessInfo getSelectedProcess() {
        return selectedProcess;
    }

    public ProcessDeepResource getSelectedDeepResource() {
        return selectedDeepResource;
    }

    public void setSelectedDeepResource(ProcessDeepResource selectedDeepResource) {
        this.selectedDeepResource = selectedDeepResource;
        if (selectedDeepResource != null) {
            this.deepLoadedPid = selectedDeepResource.getPid();
        }
    }

    public int getDeepLoadedPid() {
        return deepLoadedPid;
    }

    public RiskDiagnosisResult getRiskResult() {
        return riskResult;
    }

    public void setRiskResult(RiskDiagnosisResult riskResult) {
        this.riskResult = riskResult;
    }

    public int getRiskCursor() {
        return riskCursor;
    }

    public void setRiskCursor(int riskCursor) {
        this.riskCursor = Math.max(0, riskCursor);
    }

    public int getRiskDetailScroll() {
        return riskDetailScroll;
    }

    public void setRiskDetailScroll(int riskDetailScroll) {
        this.riskDetailScroll = Math.max(0, riskDetailScroll);
    }

    public ThreadDumpSnapshot getThreadDump() {
        return threadDump;
    }

    public synchronized void setThreadDump(ThreadDumpSnapshot threadDump) {
        List<ThreadInfo> old = jstackPoolSubView ? Collections.emptyList() : ViewUtils.filterThreads(this);
        ThreadInfo selected = old.isEmpty() ? null : old.get(Math.min(jstackCursor, old.size() - 1));
        this.threadDump = threadDump;
        if (jstackPoolSubView) {
            jstackCursor = threadDump == null ? 0 : Math.max(0, Math.min(jstackCursor, threadDump.getThreadPools().size() - 1));
            return;
        }
        List<ThreadInfo> next = ViewUtils.filterThreads(this);
        if (selected != null) {
            for (int i = 0; i < next.size(); i++) {
                if (selected.getNidHex().equals(next.get(i).getNidHex()) && selected.getName().equals(next.get(i).getName())) {
                    jstackCursor = i;
                    return;
                }
            }
        }
        jstackCursor = Math.max(0, Math.min(jstackCursor, next.size() - 1));
        jstackDetailScroll = 0;
    }

    public boolean isJstackPoolSubView() {
        return jstackPoolSubView;
    }

    public void setJstackPoolSubView(boolean jstackPoolSubView) {
        this.jstackPoolSubView = jstackPoolSubView;
    }

    public ThreadInfo.ThreadState getJstackStateFilter() {
        return jstackStateFilter;
    }

    public void setJstackStateFilter(ThreadInfo.ThreadState jstackStateFilter) {
        this.jstackStateFilter = jstackStateFilter;
    }

    public String getJstackFilter() {
        return jstackFilter;
    }

    public void setJstackFilter(String jstackFilter) {
        this.jstackFilter = jstackFilter == null ? "" : jstackFilter;
    }

    public int getJstackCursor() {
        return jstackCursor;
    }

    public void setJstackCursor(int jstackCursor) {
        this.jstackCursor = Math.max(0, jstackCursor);
    }

    public int getJstackDetailScroll() {
        return jstackDetailScroll;
    }

    public void setJstackDetailScroll(int jstackDetailScroll) {
        this.jstackDetailScroll = Math.max(0, jstackDetailScroll);
    }

    public HotThreadReport getHotThreadReport() {
        return hotThreadReport;
    }

    public void setHotThreadReport(HotThreadReport hotThreadReport) {
        this.hotThreadReport = hotThreadReport;
    }

    public int getHotCursor() {
        return hotCursor;
    }

    public void setHotCursor(int hotCursor) {
        this.hotCursor = Math.max(0, hotCursor);
    }

    public int getHotDetailScroll() {
        return hotDetailScroll;
    }

    public void setHotDetailScroll(int hotDetailScroll) {
        this.hotDetailScroll = Math.max(0, hotDetailScroll);
    }

    public LockAnalysisResult getLockAnalysis() {
        return lockAnalysis;
    }

    public void setLockAnalysis(LockAnalysisResult lockAnalysis) {
        this.lockAnalysis = lockAnalysis;
    }

    public boolean isLockShowConditionWaits() {
        return lockShowConditionWaits;
    }

    public void setLockShowConditionWaits(boolean lockShowConditionWaits) {
        this.lockShowConditionWaits = lockShowConditionWaits;
    }

    public int getLockCursor() {
        return lockCursor;
    }

    public void setLockCursor(int lockCursor) {
        this.lockCursor = Math.max(0, lockCursor);
    }

    public int getLockDetailScroll() {
        return lockDetailScroll;
    }

    public void setLockDetailScroll(int lockDetailScroll) {
        this.lockDetailScroll = Math.max(0, lockDetailScroll);
    }

    public StackDiffResult getStackDiffResult() {
        return stackDiffResult;
    }

    public void setStackDiffResult(StackDiffResult stackDiffResult) {
        this.stackDiffResult = stackDiffResult;
    }

    public boolean isDiffHotMethodSubView() {
        return diffHotMethodSubView;
    }

    public void setDiffHotMethodSubView(boolean diffHotMethodSubView) {
        this.diffHotMethodSubView = diffHotMethodSubView;
    }

    public int getDiffCursor() {
        return diffCursor;
    }

    public void setDiffCursor(int diffCursor) {
        this.diffCursor = Math.max(0, diffCursor);
    }

    public int getDiffDetailScroll() {
        return diffDetailScroll;
    }

    public void setDiffDetailScroll(int diffDetailScroll) {
        this.diffDetailScroll = Math.max(0, diffDetailScroll);
    }

    public String getGcSourceDescription() {
        return gcSourceDescription;
    }

    public GcAnalysisSummary getGcSummary() {
        return gcSummary;
    }

    public boolean isGcRecording() {
        return gcRecording;
    }

    public void setGcRecording(boolean gcRecording) {
        this.gcRecording = gcRecording;
    }

    public int getGcCursor() {
        return gcCursor;
    }

    public void setGcCursor(int gcCursor) {
        this.gcCursor = Math.max(0, gcCursor);
    }

    public NetworkAnalysisResult getNetworkResult() {
        return networkResult;
    }

    public synchronized void setNetworkResult(NetworkAnalysisResult networkResult) {
        String previous = selectedNetworkRow();
        this.networkResult = networkResult;
        restoreNetworkRow(previous);
    }

    public int getNetworkSubView() {
        return networkSubView;
    }

    public void setNetworkSubView(int networkSubView) {
        this.networkSubView = ((networkSubView % 4) + 4) % 4;
        this.networkCursor = 0;
    }

    public String getNetworkFilter() {
        return networkFilter;
    }

    public synchronized void setNetworkFilter(String networkFilter) {
        String previous = selectedNetworkRow();
        this.networkFilter = networkFilter == null ? "" : networkFilter;
        restoreNetworkRow(previous);
    }

    private String selectedNetworkRow() {
        List<String> keys = NetworkView.visibleRowKeys(this);
        return keys.isEmpty() ? null : keys.get(Math.min(networkCursor, keys.size() - 1));
    }

    private void restoreNetworkRow(String previous) {
        List<String> keys = NetworkView.visibleRowKeys(this);
        int index = previous == null ? -1 : keys.indexOf(previous);
        networkCursor = index >= 0 ? index : ViewUtils.clampCursor(networkCursor, 0, keys.size());
    }

    public Integer getManualPort() {
        return manualPort;
    }

    public void setManualPort(Integer manualPort) {
        this.manualPort = manualPort;
    }

    public int getNetworkCursor() {
        return networkCursor;
    }

    public void setNetworkCursor(int networkCursor) {
        this.networkCursor = Math.max(0, networkCursor);
    }

    public HeapHistogramSnapshot getHeapSnapshot() {
        return heapSnapshot;
    }

    public void setHeapSnapshot(HeapHistogramSnapshot nextSnap, HeapDiffResult diffResult) {
        this.previousHeapSnapshot = this.heapSnapshot;
        this.heapSnapshot = nextSnap;
        this.heapDiffResult = diffResult;
    }

    public HeapHistogramSnapshot getPreviousHeapSnapshot() {
        return previousHeapSnapshot;
    }

    public HeapDiffResult getHeapDiffResult() {
        return heapDiffResult;
    }

    public boolean isHeapDiffSubView() {
        return heapDiffSubView;
    }

    public void setHeapDiffSubView(boolean heapDiffSubView) {
        this.heapDiffSubView = heapDiffSubView;
    }

    public int getHeapCursor() {
        return heapCursor;
    }

    public void setHeapCursor(int heapCursor) {
        this.heapCursor = Math.max(0, heapCursor);
    }

    public HostCapacityTuningReport getHostTuningReport() {
        return hostTuningReport;
    }

    public void setHostTuningReport(HostCapacityTuningReport hostTuningReport) {
        this.hostTuningReport = hostTuningReport;
    }

    public int getTuningCursor() {
        return tuningCursor;
    }

    public void setTuningCursor(int tuningCursor) {
        this.tuningCursor = Math.max(0, tuningCursor);
    }

    public int getTuningDetailScroll() {
        return tuningDetailScroll;
    }

    public void setTuningDetailScroll(int tuningDetailScroll) {
        this.tuningDetailScroll = Math.max(0, tuningDetailScroll);
    }

    public AiDiagnosisSession getAiSession() {
        return aiSession;
    }

    public void setAiSession(AiDiagnosisSession aiSession) {
        this.aiSession = aiSession;
    }

    public int getAiModalScroll() {
        return aiModalScroll;
    }

    public void setAiModalScroll(int aiModalScroll) {
        this.aiModalScroll = Math.max(0, aiModalScroll);
    }

    public boolean isAiModalAutoFollow() {
        return aiModalAutoFollow;
    }

    public void setAiModalAutoFollow(boolean aiModalAutoFollow) {
        this.aiModalAutoFollow = aiModalAutoFollow;
    }

    public int getAiModalLastMaxScroll() {
        return aiModalLastMaxScroll;
    }

    public void setAiModalLastMaxScroll(int aiModalLastMaxScroll) {
        this.aiModalLastMaxScroll = Math.max(0, aiModalLastMaxScroll);
    }

    public synchronized AiDiagnosisSession getAiChatSession() {
        if (activeAiChatSessionIndex >= 0 && activeAiChatSessionIndex < aiChatSessions.size()) {
            return aiChatSessions.get(activeAiChatSessionIndex);
        }
        return null;
    }

    public synchronized void setAiChatSession(AiDiagnosisSession aiChatSession) {
        if (aiChatSession == null) {
            this.aiChatSessions.clear();
            this.activeAiChatSessionIndex = -1;
            this.aiChatHistoryView = false;
            this.aiChatHistoryCursor = 0;
            return;
        }
        int existingIdx = findAiChatSessionIndexLocked(aiChatSession);
        if (existingIdx >= 0) {
            this.activeAiChatSessionIndex = existingIdx;
            this.aiChatHistoryCursor = existingIdx;
        } else {
            this.aiChatSessions.add(0, aiChatSession);
            this.activeAiChatSessionIndex = 0;
            this.aiChatHistoryCursor = 0;
        }
    }

    public synchronized List<AiDiagnosisSession> getAiChatSessionsCopy() {
        return new ArrayList<AiDiagnosisSession>(aiChatSessions);
    }

    public synchronized int getAiChatSessionCount() {
        return aiChatSessions.size();
    }

    public synchronized int getActiveAiChatSessionIndex() {
        return activeAiChatSessionIndex;
    }

    public synchronized void addAndActivateAiChatSession(AiDiagnosisSession session) {
        if (session == null) {
            return;
        }
        this.aiChatSessions.add(0, session);
        this.activeAiChatSessionIndex = 0;
        this.aiChatHistoryCursor = 0;
        this.aiChatHistoryView = false;
    }

    public synchronized AiDiagnosisSession switchAiChatSession(int targetIndex) {
        if (aiChatSessions.isEmpty()) {
            return null;
        }
        int clamped = Math.max(0, Math.min(targetIndex, aiChatSessions.size() - 1));
        int oldIdx = this.activeAiChatSessionIndex;
        if (oldIdx >= 0 && oldIdx < aiChatSessions.size()
                && oldIdx != clamped
                && aiChatSessions.size() > 1
                && aiChatSessions.get(oldIdx).isEmptyConversation()) {
            aiChatSessions.remove(oldIdx);
            if (oldIdx < clamped) {
                clamped--;
            }
        }
        this.activeAiChatSessionIndex = clamped;
        this.aiChatHistoryCursor = clamped;
        this.aiChatHistoryView = false;
        return aiChatSessions.get(clamped);
    }

    public synchronized AiDiagnosisSession removeAiChatSessionAt(
            int targetIndex, AiDiagnosisSession fallbackNewSession) {
        if (targetIndex < 0 || targetIndex >= aiChatSessions.size()) {
            return getAiChatSession();
        }
        aiChatSessions.remove(targetIndex);
        if (aiChatSessions.isEmpty()) {
            if (fallbackNewSession != null) {
                aiChatSessions.add(0, fallbackNewSession);
                this.activeAiChatSessionIndex = 0;
                this.aiChatHistoryCursor = 0;
            } else {
                this.activeAiChatSessionIndex = -1;
                this.aiChatHistoryCursor = 0;
            }
        } else {
            if (targetIndex < this.activeAiChatSessionIndex) {
                this.activeAiChatSessionIndex--;
            }
            if (this.activeAiChatSessionIndex < 0
                    || this.activeAiChatSessionIndex >= aiChatSessions.size()) {
                this.activeAiChatSessionIndex = Math.max(0, Math.min(targetIndex, aiChatSessions.size() - 1));
            }
            this.aiChatHistoryCursor = Math.max(0, Math.min(this.aiChatHistoryCursor, aiChatSessions.size() - 1));
        }
        return getAiChatSession();
    }

    private int findAiChatSessionIndexLocked(AiDiagnosisSession target) {
        for (int i = 0; i < aiChatSessions.size(); i++) {
            if (aiChatSessions.get(i) == target) {
                return i;
            }
        }
        return -1;
    }

    public boolean isAiChatHistoryView() {
        return aiChatHistoryView;
    }

    public void setAiChatHistoryView(boolean aiChatHistoryView) {
        this.aiChatHistoryView = aiChatHistoryView;
    }

    public int getAiChatHistoryCursor() {
        return aiChatHistoryCursor;
    }

    public void setAiChatHistoryCursor(int aiChatHistoryCursor) {
        this.aiChatHistoryCursor = Math.max(0, aiChatHistoryCursor);
    }

    public String getAiInputBuffer() {
        return aiPromptEditor.getText();
    }

    public void setAiInputBuffer(String aiInputBuffer) {
        aiPromptEditor.setText(aiInputBuffer);
    }

    public AiPromptEditor getAiPromptEditor() {
        return aiPromptEditor;
    }

    public String getAiApprovalInputBuffer() {
        return aiApprovalInputBuffer;
    }

    public void setAiApprovalInputBuffer(String aiApprovalInputBuffer) {
        this.aiApprovalInputBuffer = aiApprovalInputBuffer == null ? "" : aiApprovalInputBuffer;
    }

    public boolean isAiInputFocused() {
        return aiInputFocused;
    }

    public void setAiInputFocused(boolean aiInputFocused) {
        this.aiInputFocused = aiInputFocused;
    }

    public AiToolMode getAiToolMode() {
        return aiToolMode;
    }

    public void setAiToolMode(AiToolMode aiToolMode) {
        this.aiToolMode = aiToolMode == null ? AiToolMode.READ_AND_APPROVE_OPS : aiToolMode;
    }

    public AiToolMode cycleAiToolMode() {
        AiToolMode next = this.aiToolMode.next();
        this.aiToolMode = next;
        return next;
    }

    public boolean isAiToolsEnabled() {
        return aiToolMode.isToolsEnabled();
    }

    public void setAiToolsEnabled(boolean aiToolsEnabled) {
        this.aiToolMode = aiToolsEnabled ? AiToolMode.READ_AND_APPROVE_OPS : AiToolMode.DISABLED;
    }
}
