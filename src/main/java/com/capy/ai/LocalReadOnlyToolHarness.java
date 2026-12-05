package com.capy.ai;

import com.capy.collector.DiagnosticService;
import com.capy.model.DiagnosticReport;
import com.capy.model.HostCapacityTuningReport;
import com.capy.model.HostResourceSnapshot;
import com.capy.model.JavaProcessInfo;
import com.capy.util.CommandExecutor;
import com.capy.util.CommandResult;
import com.capy.util.FormatUtils;
import com.capy.util.OsDetector;
import com.capy.util.SensitiveArgMasker;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 本地系统工具 Harness：封装只读自动巡检与分级受控运维指令审批执行（始终直调 ProcessBuilder，严禁 sh -c）。
 */
public class LocalReadOnlyToolHarness {

    public static final long CMD_TIMEOUT_MS = 8000L;
    public static final long OPS_CMD_TIMEOUT_MS = 30000L;
    public static final int MAX_OUTPUT_CHARS = 6000;
    private static final int MAX_PREVIEW_LINES = 6;
    private static final int MAX_TCPDUMP_PACKETS = 1000;
    private static final int MAX_DOCKER_LOG_TAIL = 500;

    /**
     * 需要人工确认中高危运维指令的回调接口。
     */
    public interface ToolApprovalCallback {
        ToolApprovalDecision requestApproval(PendingToolApproval approval);
    }

    private static final Set<String> ALLOWED_EXECUTABLES = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "uname", "hostname", "uptime", "date", "whoami", "id", "env", "arch", "sw_vers",
            "free", "vmstat", "iostat", "mpstat", "sar", "df", "lscpu", "lsblk", "vm_stat", "sysctl",
            "top", "ps", "pgrep",
            "ss", "netstat", "lsof", "ifconfig", "ip", "route", "arp", "scutil",
            "jps", "jstat", "jinfo", "jstack", "jcmd",
            "ls", "stat", "file", "wc", "head", "tail", "cat", "grep", "du", "which"
    )));

    private static final Set<String> FILE_INSPECT_EXECUTABLES = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "cat", "head", "tail", "grep", "ls", "stat", "du", "file", "wc"
    )));

    private static final Set<String> ALLOWED_IP_SUBCOMMANDS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "addr", "a", "address", "link", "route", "r", "neigh", "netns"
    )));

    private static final Set<String> ALLOWED_JCMD_SUBCOMMANDS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "VM.version", "VM.flags", "VM.system_properties", "VM.uptime",
            "VM.command_line", "Thread.print", "GC.heap_info", "PerfCounter.print", "help"
    )));

    private static final Set<String> OPS_MEDIUM_JCMD_SUBCOMMANDS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "GC.run", "GC.heap_dump", "GC.class_histogram", "VM.native_memory",
            "JFR.start", "JFR.stop", "JFR.dump", "JFR.check", "Thread.dump_to_file"
    )));

    private static final Set<String> OPS_ALLOWED_EXECUTABLES = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "jmap", "jcmd", "jinfo", "jstack",
            "kill", "pkill", "systemctl", "service", "launchctl", "docker",
            "truncate", "rm", "mv", "cp", "tar", "gzip", "zip",
            "curl", "wget", "tcpdump",
            "sysctl", "chmod", "chown", "mkdir", "touch"
    )));

    private static final Set<String> FORBIDDEN_SYSTEMCTL_ACTIONS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "poweroff", "reboot", "halt", "suspend", "hibernate", "hybrid-sleep",
            "kexec", "mask", "disable", "emergency", "rescue", "isolate", "default"
    )));

    private static final Set<String> ALLOWED_SYSTEMCTL_ACTIONS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "start", "stop", "restart", "reload", "try-restart", "reload-or-restart"
    )));

    private static final Set<String> ALLOWED_SERVICE_ACTIONS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "start", "stop", "restart", "reload", "force-reload"
    )));

    private static final Set<String> ALLOWED_LAUNCHCTL_ACTIONS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "start", "stop", "kickstart", "bootout", "bootstrap"
    )));

    private static final Set<String> CORE_PROCESS_NAMES = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "init", "systemd", "sshd", "launchd", "kernel", "kthreadd", "login",
            "bash", "zsh", "sh", "dash", ".", ".*"
    )));

    private static final Set<String> KILL_SIGNAL_NAMES = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "HUP", "INT", "QUIT", "ILL", "TRAP", "ABRT", "BUS", "FPE", "KILL",
            "USR1", "SEGV", "USR2", "PIPE", "ALRM", "TERM", "CHLD", "CONT", "STOP",
            "TSTP", "TTIN", "TTOU", "URG", "XCPU", "XFSZ", "VTALRM", "PROF", "WINCH",
            "SIGHUP", "SIGINT", "SIGQUIT", "SIGKILL", "SIGUSR1", "SIGUSR2", "SIGTERM", "SIGSTOP"
    )));

    private static final Set<String> PROTECTED_EXACT_PATHS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "/", "/bin", "/sbin", "/usr", "/usr/bin", "/usr/sbin", "/usr/lib", "/usr/local",
            "/etc", "/lib", "/lib64", "/boot", "/dev", "/proc", "/sys", "/var", "/var/log",
            "/root", "/home", "/System", "/Library", "/Applications", "/Users",
            "/private", "/private/etc", "/private/var", "/tmp", "/var/tmp"
    )));

    private static final List<String> PROTECTED_SUBTREE_PREFIXES = Collections.unmodifiableList(Arrays.asList(
            "/bin/", "/sbin/", "/usr/", "/etc/", "/lib/", "/lib64/",
            "/boot/", "/dev/", "/proc/", "/sys/", "/System/", "/Library/", "/private/etc/"
    ));

    private static final List<String> SENSITIVE_PATH_KEYWORDS = Collections.unmodifiableList(Arrays.asList(
            "/etc/shadow", "/etc/gshadow", "/etc/sudoers",
            "/.ssh", ".ssh/", "id_rsa", "id_ed25519", "id_ecdsa", "id_dsa",
            ".aws", ".kube", ".netrc", "keychain", ".env",
            "secret", "token", "password", "credentials"
    ));

    private static final String READONLY_TOOLS_ITEMS_JSON = ""
            + "{\"type\":\"function\",\"function\":{"
            + "\"name\":\"list_java_processes\","
            + "\"description\":\"列出当前主机正在运行的全部 Java 进程（PID、属主、应用名、CPU%、均CPU%、RSS内存、线程数、堆与GC配置、运行时长）。\","
            + "\"parameters\":{\"type\":\"object\",\"properties\":{},\"required\":[]}"
            + "}},"
            + "{\"type\":\"function\",\"function\":{"
            + "\"name\":\"get_host_resources\","
            + "\"description\":\"采集当前宿主机或容器环境的有效内存、可用内存、Swap、CPU核数、1分钟负载及系统摘要。\","
            + "\"parameters\":{\"type\":\"object\",\"properties\":{},\"required\":[]}"
            + "}},"
            + "{\"type\":\"function\",\"function\":{"
            + "\"name\":\"inspect_jvm_process\","
            + "\"description\":\"对指定 PID 的本地 Java 进程执行非堆综合排查（系统资源、JStack/线程池、锁竞争、CPU热点、GC状态、网络连接与参数评估），自动排除堆直方图。\","
            + "\"parameters\":{\"type\":\"object\",\"properties\":{\"pid\":{\"type\":\"integer\",\"description\":\"目标 Java 进程的 PID\"}},\"required\":[\"pid\"]}"
            + "}},"
            + "{\"type\":\"function\",\"function\":{"
            + "\"name\":\"run_readonly_cmd\","
            + "\"description\":\"直接执行单条只读系统或 JDK 诊断命令（不经过 Shell，禁止管道/重定向/分号）。允许列表：uname,hostname,uptime,date,whoami,id,arch,sw_vers,free,vmstat,iostat,mpstat,sar,df,lscpu,lsblk,vm_stat,sysctl,top(需非交互参数),ps,pgrep,ss,netstat,lsof,ifconfig,ip,route,arp,scutil,jps,jstat,jinfo(只读),jstack(禁-F),jcmd(只读子命令),ls,stat,file,wc,head,tail(禁-f),cat,grep,du(需限深度),which。\","
            + "\"parameters\":{\"type\":\"object\",\"properties\":{"
            + "\"executable\":{\"type\":\"string\",\"description\":\"白名单内的可执行命令名，如 uname、df、ps、ss、lsof、jstat\"},"
            + "\"args\":{\"type\":\"array\",\"items\":{\"type\":\"string\"},\"description\":\"命令参数数组，例如 [\\\"-h\\\"] 或 [\\\"-an\\\"]\"}"
            + "},\"required\":[\"executable\"]}"
            + "}}";

    private static final String OPS_TOOL_ITEM_JSON = ""
            + ",{\"type\":\"function\",\"function\":{"
            + "\"name\":\"run_ops_cmd\","
            + "\"description\":\"执行受控的中高危运维或 JVM 深度操作指令（不经过 Shell，每次执行前均会暂停并向用户展示完整命令、风险级别与 reason 等待人工确认）。允许范围：JVM深度干预(jmap/jcmd/jinfo调参/jstack -F)、进程与服务治理(kill/pkill/systemctl/service/launchctl/docker)、磁盘清理归档(truncate/rm/mv/cp/tar/gzip/zip)、网络探测抓包(curl/wget/tcpdump -c)、系统与权限变更(sysctl -w/chmod/chown/mkdir/touch)。严禁路径穿越(..)、系统关键目录破坏及敏感凭证访问。\","
            + "\"parameters\":{\"type\":\"object\",\"properties\":{"
            + "\"executable\":{\"type\":\"string\",\"description\":\"受控白名单内的命令名，如 jmap、jcmd、kill、systemctl、docker、truncate、curl、tcpdump\"},"
            + "\"args\":{\"type\":\"array\",\"items\":{\"type\":\"string\"},\"description\":\"命令参数数组，禁止含管道/重定向/控制符\"},"
            + "\"reason\":{\"type\":\"string\",\"description\":\"必填：简明说明执行该指令的目的、作用对象与潜在影响，将直接展示给用户审批\"}"
            + "},\"required\":[\"executable\",\"reason\"]}"
            + "}}";

    private static final String TOOLS_SCHEMA_JSON = "[" + READONLY_TOOLS_ITEMS_JSON + "]";
    private static final String TOOLS_SCHEMA_WITH_OPS_JSON = "[" + READONLY_TOOLS_ITEMS_JSON + OPS_TOOL_ITEM_JSON + "]";

    private final DiagnosticService diagnosticService;
    private final boolean maskSensitiveArgs;
    private final OpsAuditLogger opsAuditLogger;

    public LocalReadOnlyToolHarness(DiagnosticService diagnosticService, boolean maskSensitiveArgs) {
        this(diagnosticService, maskSensitiveArgs, null);
    }

    public LocalReadOnlyToolHarness(
            DiagnosticService diagnosticService,
            boolean maskSensitiveArgs,
            OpsAuditLogger opsAuditLogger) {
        this.diagnosticService = diagnosticService;
        this.maskSensitiveArgs = maskSensitiveArgs;
        this.opsAuditLogger = opsAuditLogger;
    }

    public String buildToolsSchemaJson() {
        return buildToolsSchemaJson(AiToolMode.READ_ONLY);
    }

    public String buildToolsSchemaJson(AiToolMode mode) {
        AiToolMode effective = mode == null ? AiToolMode.READ_ONLY : mode;
        if (effective == AiToolMode.DISABLED) {
            return null;
        }
        if (effective == AiToolMode.READ_AND_APPROVE_OPS) {
            return TOOLS_SCHEMA_WITH_OPS_JSON;
        }
        return TOOLS_SCHEMA_JSON;
    }

    /**
     * 安全验证结果专有 DTO。
     */
    public static final class ValidationResult {
        private final boolean allowed;
        private final String reason;

        private ValidationResult(boolean allowed, String reason) {
            this.allowed = allowed;
            this.reason = reason == null ? "" : reason;
        }

        public static ValidationResult allow() {
            return new ValidationResult(true, "");
        }

        public static ValidationResult deny(String reason) {
            return new ValidationResult(false, reason);
        }

        public boolean isAllowed() {
            return allowed;
        }

        public String getReason() {
            return reason;
        }
    }

    /**
     * 中高危运维指令分级验证结果专有 DTO。
     */
    public static final class OpsValidationResult {
        private final ToolRiskLevel riskLevel;
        private final String reason;
        private final String policyHint;
        private final List<String> normalizedArgv;

        private OpsValidationResult(
                ToolRiskLevel riskLevel,
                String reason,
                String policyHint,
                List<String> normalizedArgv) {
            this.riskLevel = riskLevel == null ? ToolRiskLevel.DENY : riskLevel;
            this.reason = reason == null ? "" : reason;
            this.policyHint = policyHint == null ? "" : policyHint;
            this.normalizedArgv = normalizedArgv == null
                    ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(normalizedArgv));
        }

        public static OpsValidationResult medium(String policyHint, List<String> normalizedArgv) {
            return new OpsValidationResult(ToolRiskLevel.MEDIUM, "", policyHint, normalizedArgv);
        }

        public static OpsValidationResult high(String policyHint, List<String> normalizedArgv) {
            return new OpsValidationResult(ToolRiskLevel.HIGH, "", policyHint, normalizedArgv);
        }

        public static OpsValidationResult deny(String reason) {
            return new OpsValidationResult(ToolRiskLevel.DENY, reason, "", Collections.<String>emptyList());
        }

        public ToolRiskLevel getRiskLevel() {
            return riskLevel;
        }

        public String getReason() {
            return reason;
        }

        public String getPolicyHint() {
            return policyHint;
        }

        public List<String> getNormalizedArgv() {
            return normalizedArgv;
        }

        public boolean isExecutable() {
            return riskLevel == ToolRiskLevel.MEDIUM || riskLevel == ToolRiskLevel.HIGH;
        }
    }

    public AiToolExecutionResult execute(AiToolCall toolCall) {
        return execute(toolCall, AiToolMode.READ_ONLY, 0, null, null);
    }

    public AiToolExecutionResult execute(
            AiToolCall toolCall,
            AiToolMode mode,
            int sessionSeq,
            ToolApprovalCallback approvalCallback,
            OpenAiChatStreamClient.StreamHandle streamHandle) {
        long start = System.currentTimeMillis();
        if (toolCall == null) {
            return new AiToolExecutionResult("", "", "", false, false, 0L, "空工具调用", "空工具调用");
        }
        AiToolMode effectiveMode = mode == null ? AiToolMode.READ_ONLY : mode;
        String name = toolCall.getName();
        String argsJson = toolCall.getArgumentsJson();

        if ("list_java_processes".equals(name)) {
            return executeListJavaProcesses(toolCall, start);
        }
        if ("get_host_resources".equals(name)) {
            return executeGetHostResources(toolCall, start);
        }
        if ("inspect_jvm_process".equals(name)) {
            return executeInspectJvmProcess(toolCall, argsJson, start);
        }
        if ("run_readonly_cmd".equals(name)) {
            return executeRunReadOnlyCmd(toolCall, argsJson, effectiveMode, start, streamHandle);
        }
        if ("run_ops_cmd".equals(name)) {
            return executeRunOpsCmd(toolCall, argsJson, effectiveMode, sessionSeq, approvalCallback, streamHandle, start);
        }

        String msg = "未知工具名称: " + name;
        return new AiToolExecutionResult(
                toolCall.getId(), name, name, false, false,
                System.currentTimeMillis() - start, msg, msg);
    }

    private AiToolExecutionResult executeListJavaProcesses(AiToolCall call, long start) {
        if (diagnosticService == null) {
            return unavailableServiceResult(call, "list_java_processes", start);
        }
        List<JavaProcessInfo> list = diagnosticService.getProcessCollector().listJavaProcesses();
        StringBuilder sb = new StringBuilder();
        sb.append("当前发现本地 Java 进程数: ").append(list.size()).append('\n');
        for (int i = 0; i < list.size(); i++) {
            JavaProcessInfo p = list.get(i);
            sb.append("- PID=").append(p.getPid())
                    .append(" | 属主=").append(p.getOwnerUser().isEmpty() ? "-" : p.getOwnerUser())
                    .append(" | 应用=").append(p.getAppName())
                    .append(" | CPU=").append(FormatUtils.formatPercent(p.getCpuPercent()))
                    .append(" | 均CPU=").append(FormatUtils.formatPercent(p.getAvgCpuPercent()))
                    .append(" | RSS=").append(FormatUtils.formatKb(p.getRssKb()))
                    .append(" | 线程=").append(p.getThreadCount() >= 0 ? p.getThreadCount() : "-")
                    .append(" | 堆/GC=").append(p.getHeapSummary()).append(' ').append(p.getGcCollector())
                    .append(" | 运行=").append(p.getElapsedTime())
                    .append('\n');
        }
        String output = sanitizeAndTruncate(sb.toString());
        return new AiToolExecutionResult(
                call.getId(), call.getName(), "list_java_processes",
                true, true, System.currentTimeMillis() - start, output, buildPreview(output));
    }

    private AiToolExecutionResult executeGetHostResources(AiToolCall call, long start) {
        if (diagnosticService == null) {
            return unavailableServiceResult(call, "get_host_resources", start);
        }
        HostCapacityTuningReport tuning = diagnosticService.runHostCapacityTuning(null);
        HostResourceSnapshot host = tuning.getHostResource();
        StringBuilder sb = new StringBuilder();
        sb.append("主机名: ").append(tuning.getHostName())
                .append(" | 环境: ").append(tuning.getEnvironmentInfo()).append('\n');
        if (host != null) {
            sb.append("物理内存: ").append(FormatUtils.formatKb(host.getTotalPhysicalMemKb()))
                    .append(" | 有效内存上限: ").append(FormatUtils.formatKb(host.getEffectiveMemLimitKb()))
                    .append(" | 可用内存: ").append(FormatUtils.formatKb(host.getAvailableMemKb()))
                    .append('\n');
            sb.append("Swap: ").append(FormatUtils.formatKb(host.getUsedSwapKb()))
                    .append("/").append(FormatUtils.formatKb(host.getTotalSwapKb()))
                    .append(" | CPU核数: ").append(host.getEffectiveCpuCores())
                    .append(" (物理 ").append(host.getPhysicalCpuCores()).append(" 核)")
                    .append(" | Load1m: ").append(FormatUtils.formatDouble(host.getLoadAverage1m(), 2))
                    .append('\n');
            if (!host.getDataSourceNote().isEmpty()) {
                sb.append("数据来源: ").append(host.getDataSourceNote()).append('\n');
            }
        }
        sb.append("当前部署 Java VM 数: ").append(tuning.getVmCount())
                .append(" | 实际 RSS 合计: ").append(FormatUtils.formatKb(tuning.getTotalActualRssKb()))
                .append(" | 承诺内存占比: ").append(FormatUtils.formatPercent(tuning.getMemoryOversubscribePct()))
                .append('\n');
        String output = sanitizeAndTruncate(sb.toString());
        return new AiToolExecutionResult(
                call.getId(), call.getName(), "get_host_resources",
                true, true, System.currentTimeMillis() - start, output, buildPreview(output));
    }

    private AiToolExecutionResult executeInspectJvmProcess(AiToolCall call, String argsJson, long start) {
        if (diagnosticService == null) {
            return unavailableServiceResult(call, "inspect_jvm_process", start);
        }
        int pid = OpenAiChatStreamClient.extractIntArg(argsJson, "pid", -1);
        if (pid <= 0) {
            String err = "参数错误：请提供有效的正整数 pid";
            return new AiToolExecutionResult(
                    call.getId(), call.getName(), "inspect_jvm_process(pid=" + pid + ")",
                    false, false, System.currentTimeMillis() - start, err, err);
        }

        List<JavaProcessInfo> list = diagnosticService.getProcessCollector().listJavaProcesses();
        JavaProcessInfo target = null;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).getPid() == pid) {
                target = list.get(i);
                break;
            }
        }
        if (target == null) {
            String err = "未找到 PID=" + pid + " 的本地 Java 进程";
            return new AiToolExecutionResult(
                    call.getId(), call.getName(), "inspect_jvm_process(pid=" + pid + ")",
                    true, false, System.currentTimeMillis() - start, err, err);
        }

        DiagnosticReport report = diagnosticService.runInspection(
                target, false, maskSensitiveArgs, null,
                null, null, null, null, "", null, null, null);
        AiDiagnosticContextBuilder.BuiltPrompt built = AiDiagnosticContextBuilder.buildUserPrompt(report);
        String output = sanitizeAndTruncate(built.getPromptText());
        return new AiToolExecutionResult(
                call.getId(), call.getName(), "inspect_jvm_process(pid=" + pid + ")",
                true, true, System.currentTimeMillis() - start, output, buildPreview(output));
    }

    private AiToolExecutionResult executeRunReadOnlyCmd(
            AiToolCall call,
            String argsJson,
            AiToolMode mode,
            long start,
            final OpenAiChatStreamClient.StreamHandle streamHandle) {
        List<String> argv = parseArgvFromArgsJson(argsJson);
        if (argv == null) {
            String rawCommand = OpenAiChatStreamClient.extractStringArg(argsJson, "command");
            if (rawCommand.isEmpty()) {
                return rejectedCmdResult(call, "(empty)", "缺少必填参数 executable", start);
            }
            return rejectedCmdResult(call, rawCommand, "检测到 Shell 管道/重定向/串联控制符，已拒绝执行", start);
        }
        String executable = OpenAiChatStreamClient.extractStringArg(argsJson, "executable");
        if (!executable.isEmpty() && containsShellInjection(executable)) {
            return rejectedCmdResult(call, executable, "可执行名包含非法 Shell 控制符，已拒绝执行", start);
        }
        if (argv.isEmpty()) {
            return rejectedCmdResult(call, "(empty)", "缺少必填参数 executable", start);
        }

        String summary = SensitiveArgMasker.maskCommandLine(formatArgvSummary(argv), maskSensitiveArgs);
        ValidationResult validation = validateReadOnlyCommand(argv);
        if (!validation.isAllowed()) {
            String reason = validation.getReason();
            if (mode == AiToolMode.READ_AND_APPROVE_OPS && validateOpsCommand(argv).isExecutable()) {
                reason = reason + "（提示：当前已开启审批运维模式，如需申请用户确认执行，请改用 run_ops_cmd 并填写 reason）";
            }
            return rejectedCmdResult(call, summary, reason, start);
        }

        CommandExecutor.CancelCheck cancelCheck = toCancelCheck(streamHandle);
        CommandResult res = CommandExecutor.execute(argv, CMD_TIMEOUT_MS, cancelCheck);
        String output = formatCommandOutput(summary, res);
        return new AiToolExecutionResult(
                call.getId(), call.getName(), summary,
                true, res.isSuccess(), System.currentTimeMillis() - start, output, buildPreview(output),
                ToolRiskLevel.LOW, AiToolExecutionResult.ExecutionStatus.EXECUTED);
    }

    private AiToolExecutionResult executeRunOpsCmd(
            AiToolCall call,
            String argsJson,
            AiToolMode mode,
            int sessionSeq,
            ToolApprovalCallback approvalCallback,
            OpenAiChatStreamClient.StreamHandle streamHandle,
            long start) {
        String reason = OpenAiChatStreamClient.extractStringArg(argsJson, "reason").trim();
        if (reason.isEmpty()) {
            reason = "(模型未填写执行目的说明)";
        }

        if (mode != AiToolMode.READ_AND_APPROVE_OPS) {
            String msg = "当前工具模式为「" + mode.getLabel() + "」，未开启运维审批执行（用户可按 t / Ctrl+T 切换至「只读+审批运维」模式）";
            return new AiToolExecutionResult(
                    call.getId(), call.getName(), "run_ops_cmd",
                    false, false, System.currentTimeMillis() - start,
                    "命令被安全策略拒绝: " + msg, msg,
                    ToolRiskLevel.DENY, AiToolExecutionResult.ExecutionStatus.POLICY_BLOCKED);
        }

        List<String> argv = parseArgvFromArgsJson(argsJson);
        if (argv == null) {
            String rawCommand = OpenAiChatStreamClient.extractStringArg(argsJson, "command");
            String summary = rawCommand.isEmpty() ? "(empty)" : rawCommand;
            String err = "检测到 Shell 管道/重定向/串联控制符，严禁经过 Shell 执行";
            recordAudit(sessionSeq, ToolRiskLevel.DENY, summary, reason,
                    OpsAuditLogger.Outcome.POLICY_BLOCKED, -1, System.currentTimeMillis() - start, err);
            return rejectedCmdResult(call, summary, err, start);
        }
        String executable = OpenAiChatStreamClient.extractStringArg(argsJson, "executable");
        if (!executable.isEmpty() && containsShellInjection(executable)) {
            String err = "可执行名包含非法 Shell 控制符，已拒绝执行";
            recordAudit(sessionSeq, ToolRiskLevel.DENY, executable, reason,
                    OpsAuditLogger.Outcome.POLICY_BLOCKED, -1, System.currentTimeMillis() - start, err);
            return rejectedCmdResult(call, executable, err, start);
        }
        if (argv.isEmpty()) {
            return rejectedCmdResult(call, "(empty)", "缺少必填参数 executable", start);
        }

        OpsValidationResult validation = validateOpsCommand(argv);
        List<String> finalArgv = validation.isExecutable() ? validation.getNormalizedArgv() : argv;
        String summary = SensitiveArgMasker.maskCommandLine(formatArgvSummary(finalArgv), maskSensitiveArgs);
        if (!validation.isExecutable()) {
            recordAudit(sessionSeq, ToolRiskLevel.DENY, summary, reason,
                    OpsAuditLogger.Outcome.POLICY_BLOCKED, -1, System.currentTimeMillis() - start, validation.getReason());
            return rejectedCmdResult(call, summary, validation.getReason(), start);
        }

        PendingToolApproval approval = new PendingToolApproval(
                call.getId(),
                call.getName(),
                validation.getRiskLevel(),
                summary,
                reason,
                validation.getPolicyHint());

        ToolApprovalDecision decision = approvalCallback == null
                ? ToolApprovalDecision.DENIED
                : approvalCallback.requestApproval(approval);
        if (decision == null) {
            decision = ToolApprovalDecision.DENIED;
        }

        if (decision == ToolApprovalDecision.CANCELLED || (streamHandle != null && streamHandle.isCancelled())) {
            long cost = System.currentTimeMillis() - start;
            recordAudit(sessionSeq, validation.getRiskLevel(), summary, reason,
                    OpsAuditLogger.Outcome.CANCELLED, -1, cost, "审批期间已停止");
            String msg = "操作已取消：用户在审批阶段停止了当前对话或指令。";
            return new AiToolExecutionResult(
                    call.getId(), call.getName(), summary,
                    false, false, cost, msg, msg,
                    validation.getRiskLevel(), AiToolExecutionResult.ExecutionStatus.CANCELLED);
        }

        if (decision == ToolApprovalDecision.DENIED) {
            long cost = System.currentTimeMillis() - start;
            recordAudit(sessionSeq, validation.getRiskLevel(), summary, reason,
                    OpsAuditLogger.Outcome.DENIED, -1, cost, "用户手动拒绝");
            String msg = "用户已拒绝执行该" + validation.getRiskLevel().getLabel() + "运维指令（命令: " + summary
                    + "）。请尊重用户决定，不要重复发起同一指令，改为提供替代只读排查思路或手动操作步骤。";
            return new AiToolExecutionResult(
                    call.getId(), call.getName(), summary,
                    false, false, cost, msg, "用户拒绝执行: " + summary,
                    validation.getRiskLevel(), AiToolExecutionResult.ExecutionStatus.USER_DENIED);
        }

        CommandResult res = CommandExecutor.execute(finalArgv, OPS_CMD_TIMEOUT_MS, toCancelCheck(streamHandle));
        long cost = System.currentTimeMillis() - start;
        String note = res.isTimedOut() ? "命令超时" : res.getFailureReason();
        recordAudit(sessionSeq, validation.getRiskLevel(), summary, reason,
                OpsAuditLogger.Outcome.APPROVED, res.getExitCode(), cost, note);

        String output = formatCommandOutput(summary, res);
        return new AiToolExecutionResult(
                call.getId(), call.getName(), summary,
                true, res.isSuccess(), cost, output, buildPreview(output),
                validation.getRiskLevel(), AiToolExecutionResult.ExecutionStatus.EXECUTED);
    }

    private List<String> parseArgvFromArgsJson(String argsJson) {
        String executable = OpenAiChatStreamClient.extractStringArg(argsJson, "executable");
        List<String> args = OpenAiChatStreamClient.extractStringArrayArg(argsJson, "args");
        List<String> argv = new ArrayList<String>();
        if (!executable.isEmpty()) {
            argv.add(executable.trim());
            for (int i = 0; i < args.size(); i++) {
                argv.add(args.get(i));
            }
            return argv;
        }
        String rawCommand = OpenAiChatStreamClient.extractStringArg(argsJson, "command");
        if (rawCommand.isEmpty()) {
            return argv;
        }
        if (containsShellInjection(rawCommand)) {
            return null;
        }
        argv.addAll(splitCommandTokens(rawCommand));
        return argv;
    }

    private String formatCommandOutput(String summary, CommandResult res) {
        StringBuilder sb = new StringBuilder();
        sb.append("命令: ").append(summary)
                .append(" | 退出码=").append(res.getExitCode())
                .append(" | 耗时=").append(res.getDurationMs()).append("ms");
        if (res.isTimedOut()) {
            sb.append(" [超时]");
        }
        sb.append('\n');
        if (!res.getFailureReason().isEmpty() && !res.isSuccess()) {
            sb.append("执行提示: ").append(res.getFailureReason()).append('\n');
        }
        if (!res.getStdout().isEmpty()) {
            sb.append(res.getStdout());
            if (!res.getStdout().endsWith("\n")) {
                sb.append('\n');
            }
        }
        if (!res.getStderr().isEmpty()) {
            sb.append("[stderr]\n").append(res.getStderr());
        }
        return sanitizeAndTruncate(sb.toString());
    }

    private void recordAudit(
            int sessionSeq,
            ToolRiskLevel level,
            String commandSummary,
            String reason,
            OpsAuditLogger.Outcome outcome,
            int exitCode,
            long durationMs,
            String note) {
        if (opsAuditLogger == null) {
            return;
        }
        opsAuditLogger.record(new OpsAuditLogger.OpsAuditEntry(
                System.currentTimeMillis(),
                sessionSeq,
                level,
                commandSummary,
                reason,
                outcome,
                exitCode,
                durationMs,
                note));
    }

    private static CommandExecutor.CancelCheck toCancelCheck(final OpenAiChatStreamClient.StreamHandle streamHandle) {
        if (streamHandle == null) {
            return null;
        }
        return new CommandExecutor.CancelCheck() {
            @Override
            public boolean isCancelled() {
                return streamHandle.isCancelled();
            }
        };
    }

    /**
     * 对即将直调的 argv 执行严格只读白名单与危险参数校验。
     */
    public static ValidationResult validateReadOnlyCommand(List<String> argv) {
        if (argv == null || argv.isEmpty()) {
            return ValidationResult.deny("空命令不可执行");
        }
        String exeRaw = argv.get(0);
        if (exeRaw == null || exeRaw.trim().isEmpty()) {
            return ValidationResult.deny("可执行文件名为空");
        }
        exeRaw = exeRaw.trim();
        if (hasControlChars(exeRaw)) {
            return ValidationResult.deny("可执行文件名包含非法控制字符");
        }
        if (exeRaw.contains("..")) {
            return ValidationResult.deny("可执行路径禁止包含 ..");
        }
        String baseExe = extractBaseName(exeRaw);
        if (!ALLOWED_EXECUTABLES.contains(baseExe)) {
            return ValidationResult.deny("命令 '" + baseExe + "' 不在只读白名单中");
        }

        for (int i = 1; i < argv.size(); i++) {
            String arg = argv.get(i);
            if (arg == null) {
                return ValidationResult.deny("命令包含空参数");
            }
            if (hasControlChars(arg)) {
                return ValidationResult.deny("命令参数包含换行或 NUL 控制字符");
            }
        }

        if ("sysctl".equals(baseExe)) {
            for (int i = 1; i < argv.size(); i++) {
                String arg = argv.get(i);
                if ("-w".equals(arg) || "--write".equals(arg) || arg.contains("=")) {
                    return ValidationResult.deny("sysctl 禁止写参数 (-w / =)");
                }
            }
        } else if ("ip".equals(baseExe)) {
            String sub = findFirstNonFlagArg(argv);
            if (!sub.isEmpty() && !ALLOWED_IP_SUBCOMMANDS.contains(sub)) {
                return ValidationResult.deny("ip 仅允许 addr/link/route/neigh/netns 只读子命令");
            }
            for (int i = 1; i < argv.size(); i++) {
                String arg = argv.get(i);
                if ("add".equals(arg) || "del".equals(arg) || "delete".equals(arg)
                        || "set".equals(arg) || "change".equals(arg)
                        || "replace".equals(arg) || "flush".equals(arg)) {
                    return ValidationResult.deny("ip 禁止修改或删除网络配置参数: " + arg);
                }
            }
        } else if ("top".equals(baseExe)) {
            if (OsDetector.isMacOs()) {
                if (!hasFlagPrefix(argv, "-l")) {
                    return ValidationResult.deny("macOS 下 top 必须使用 -l <N> 非交互模式（例如 top -l 1）");
                }
            } else {
                boolean hasBatch = hasShortFlagChar(argv, 'b');
                boolean hasCount = hasFlagPrefix(argv, "-n");
                if (!hasBatch || !hasCount) {
                    return ValidationResult.deny("Linux 下 top 必须同时指定 -b 与 -n <N> 非交互模式");
                }
            }
        } else if ("tail".equals(baseExe) || "vmstat".equals(baseExe) || "iostat".equals(baseExe)
                || "mpstat".equals(baseExe) || "sar".equals(baseExe) || "jstat".equals(baseExe)) {
            for (int i = 1; i < argv.size(); i++) {
                String arg = argv.get(i);
                if ("-f".equals(arg) || "-F".equals(arg) || "--follow".equals(arg)
                        || arg.startsWith("--follow=")) {
                    return ValidationResult.deny(baseExe + " 禁止持续跟踪模式 (-f / -F / --follow)");
                }
            }
        } else if ("jinfo".equals(baseExe)) {
            for (int i = 1; i < argv.size(); i++) {
                String arg = argv.get(i);
                if ("-flag".equals(arg)) {
                    if (i + 1 < argv.size()) {
                        String next = argv.get(i + 1);
                        if (next.startsWith("+") || next.startsWith("-") || next.contains("=")) {
                            return ValidationResult.deny("jinfo 禁止修改 JVM 运行期标志");
                        }
                    }
                } else if (arg.startsWith("-flag+") || arg.startsWith("-flag-") || arg.contains("=")) {
                    return ValidationResult.deny("jinfo 禁止修改 JVM 运行期标志");
                }
            }
        } else if ("jstack".equals(baseExe)) {
            for (int i = 1; i < argv.size(); i++) {
                String arg = argv.get(i);
                if ("-F".equals(arg)) {
                    return ValidationResult.deny("jstack 禁止使用强制挂起参数 -F");
                }
            }
        } else if ("jcmd".equals(baseExe)) {
            String sub = findJcmdSubcommand(argv);
            if (!sub.isEmpty() && !ALLOWED_JCMD_SUBCOMMANDS.contains(sub)) {
                return ValidationResult.deny("jcmd 子命令 '" + sub + "' 不在只读白名单内");
            }
        } else if ("du".equals(baseExe)) {
            boolean hasBound = false;
            for (int i = 1; i < argv.size(); i++) {
                String arg = argv.get(i);
                if ("-s".equals(arg) || "-d".equals(arg) || arg.startsWith("-d")
                        || "--summarize".equals(arg) || arg.startsWith("--max-depth")
                        || (arg.startsWith("-") && !arg.startsWith("--") && arg.indexOf('s') >= 0)) {
                    hasBound = true;
                    break;
                }
            }
            if (!hasBound) {
                return ValidationResult.deny("du 必须携带深度限制参数（如 -sh、-d 1 或 --max-depth=1）");
            }
        }

        if (FILE_INSPECT_EXECUTABLES.contains(baseExe)) {
            for (int i = 1; i < argv.size(); i++) {
                String arg = argv.get(i);
                if (arg.startsWith("-")) {
                    continue;
                }
                if (arg.contains("..")) {
                    return ValidationResult.deny("文件查看参数禁止包含路径穿越 ..");
                }
                if (isSensitivePath(arg)) {
                    return ValidationResult.deny("禁止读取潜在敏感凭证或受保护路径: " + arg);
                }
            }
        }

        return ValidationResult.allow();
    }

    /**
     * 对中高危受控运维命令执行分层风险分级与硬红线拦截校验。
     */
    public static OpsValidationResult validateOpsCommand(List<String> argv) {
        if (argv == null || argv.isEmpty()) {
            return OpsValidationResult.deny("空命令不可执行");
        }
        String exeRaw = argv.get(0);
        if (exeRaw == null || exeRaw.trim().isEmpty()) {
            return OpsValidationResult.deny("可执行文件名为空");
        }
        exeRaw = exeRaw.trim();
        if (hasControlChars(exeRaw) || containsShellInjection(exeRaw)) {
            return OpsValidationResult.deny("可执行文件名包含非法控制字符或 Shell 元字符");
        }
        if (exeRaw.contains("..")) {
            return OpsValidationResult.deny("可执行路径禁止包含 ..");
        }
        String baseExe = extractBaseName(exeRaw);
        if (!OPS_ALLOWED_EXECUTABLES.contains(baseExe)) {
            return OpsValidationResult.deny("命令 '" + baseExe + "' 不在受控运维白名单内（禁止直接调用 shell/提权/格式化/关机等指令）");
        }

        List<String> cleanArgv = new ArrayList<String>(argv.size());
        cleanArgv.add(baseExe);
        for (int i = 1; i < argv.size(); i++) {
            String arg = argv.get(i);
            if (arg == null) {
                return OpsValidationResult.deny("命令包含空参数");
            }
            if (hasControlChars(arg) || containsShellInjection(arg)) {
                return OpsValidationResult.deny("命令参数包含换行、控制符或 Shell 注入元字符");
            }
            if (arg.contains("..")) {
                return OpsValidationResult.deny("参数禁止包含路径穿越 .. : " + arg);
            }
            cleanArgv.add(arg);
        }

        if ("jmap".equals(baseExe)) {
            return validateJmapOps(cleanArgv);
        }
        if ("jcmd".equals(baseExe)) {
            return validateJcmdOps(cleanArgv);
        }
        if ("jinfo".equals(baseExe)) {
            return validateJinfoOps(cleanArgv);
        }
        if ("jstack".equals(baseExe)) {
            return validateJstackOps(cleanArgv);
        }
        if ("kill".equals(baseExe)) {
            return validateKillOps(cleanArgv);
        }
        if ("pkill".equals(baseExe)) {
            return validatePkillOps(cleanArgv);
        }
        if ("systemctl".equals(baseExe) || "service".equals(baseExe) || "launchctl".equals(baseExe)) {
            return validateServiceOps(baseExe, cleanArgv);
        }
        if ("docker".equals(baseExe)) {
            return validateDockerOps(cleanArgv);
        }
        if ("rm".equals(baseExe) || "truncate".equals(baseExe) || "mv".equals(baseExe)
                || "cp".equals(baseExe) || "tar".equals(baseExe) || "gzip".equals(baseExe)
                || "zip".equals(baseExe) || "mkdir".equals(baseExe) || "touch".equals(baseExe)) {
            return validateFileAndArchiveOps(baseExe, cleanArgv);
        }
        if ("curl".equals(baseExe) || "wget".equals(baseExe)) {
            return validateNetworkProbeOps(baseExe, cleanArgv);
        }
        if ("tcpdump".equals(baseExe)) {
            return validateTcpdumpOps(cleanArgv);
        }
        if ("sysctl".equals(baseExe)) {
            return validateSysctlOps(cleanArgv);
        }
        if ("chmod".equals(baseExe) || "chown".equals(baseExe)) {
            return validatePermOps(baseExe, cleanArgv);
        }
        return OpsValidationResult.deny("未匹配到命令安全策略: " + baseExe);
    }

    private static OpsValidationResult validateJmapOps(List<String> argv) {
        if (argv.size() < 3) {
            return OpsValidationResult.deny("jmap 需要指定操作参数与目标 PID（例如 jmap -histo:live <PID>）");
        }
        boolean hasOp = false;
        boolean hasPid = false;
        for (int i = 1; i < argv.size(); i++) {
            String arg = argv.get(i);
            if ("-F".equals(arg)) {
                return OpsValidationResult.deny("jmap 禁止使用强行挂起参数 -F");
            }
            if ("-histo".equals(arg) || "-histo:live".equals(arg)
                    || "-heap".equals(arg) || "-clstats".equals(arg)) {
                hasOp = true;
            } else if (arg.startsWith("-dump:")) {
                hasOp = true;
                String dumpErr = validateKeyPathInSpec(arg, "file=");
                if (dumpErr != null) {
                    return OpsValidationResult.deny(dumpErr);
                }
            } else if (isPositiveInteger(arg)) {
                hasPid = true;
            } else if (arg.startsWith("-")) {
                return OpsValidationResult.deny("jmap 不支持的参数: " + arg);
            }
        }
        if (!hasOp || !hasPid) {
            return OpsValidationResult.deny("jmap 必须同时指定合法诊断选项(-histo:live/-dump/-heap/-clstats)和正整数 PID");
        }
        return OpsValidationResult.medium("JVM 堆深度采样/转储（可能短暂停顿目标进程 STW）", argv);
    }

    private static OpsValidationResult validateJcmdOps(List<String> argv) {
        String sub = findJcmdSubcommand(argv);
        if (sub.isEmpty()) {
            return OpsValidationResult.deny("jcmd 必须指定 PID 与明确子命令");
        }
        for (int i = 1; i < argv.size(); i++) {
            String arg = argv.get(i);
            if (isSensitivePath(arg)) {
                return OpsValidationResult.deny("jcmd 参数禁止涉及敏感凭证路径: " + arg);
            }
            String kvPathErr = validateKeyPathInSpec(arg, "filename=");
            if (kvPathErr != null) {
                return OpsValidationResult.deny(kvPathErr);
            }
            if (( "GC.heap_dump".equals(sub) || "Thread.dump_to_file".equals(sub) )
                    && i > 2 && !arg.startsWith("-") && !arg.contains("=")) {
                String pathErr = checkOutputPathSafety(arg);
                if (pathErr != null) {
                    return OpsValidationResult.deny(pathErr);
                }
            }
        }
        if ("VM.set_flag".equals(sub)) {
            return OpsValidationResult.high("动态修改 JVM 运行期标志（VM.set_flag）", argv);
        }
        if (OPS_MEDIUM_JCMD_SUBCOMMANDS.contains(sub)) {
            return OpsValidationResult.medium("JVM 干预诊断指令: " + sub, argv);
        }
        if (ALLOWED_JCMD_SUBCOMMANDS.contains(sub)) {
            return OpsValidationResult.medium("jcmd 只读子命令（亦可直接走 run_readonly_cmd）", argv);
        }
        return OpsValidationResult.deny("jcmd 子命令 '" + sub + "' 不在受控白名单内");
    }

    private static OpsValidationResult validateJinfoOps(List<String> argv) {
        boolean hasFlagEdit = false;
        boolean hasPid = false;
        for (int i = 1; i < argv.size(); i++) {
            String arg = argv.get(i);
            if ("-flag".equals(arg)) {
                if (i + 1 >= argv.size()) {
                    return OpsValidationResult.deny("jinfo -flag 缺少参数值");
                }
                String next = argv.get(++i);
                if (next.startsWith("+") || next.startsWith("-") || next.contains("=")) {
                    hasFlagEdit = true;
                }
            } else if (arg.startsWith("-flag+") || arg.startsWith("-flag-")
                    || (arg.startsWith("-flag") && arg.contains("="))) {
                hasFlagEdit = true;
            } else if (isPositiveInteger(arg)) {
                hasPid = true;
            }
        }
        if (!hasFlagEdit || !hasPid) {
            return OpsValidationResult.deny("jinfo 运维工具仅用于修改 JVM 运行期 flag（例如 jinfo -flag +PrintGC <PID>），只读查询请用 run_readonly_cmd");
        }
        return OpsValidationResult.high("动态修改 JVM 运行期开关参数（jinfo -flag）", argv);
    }

    private static OpsValidationResult validateJstackOps(List<String> argv) {
        boolean hasForce = false;
        boolean hasPid = false;
        for (int i = 1; i < argv.size(); i++) {
            String arg = argv.get(i);
            if ("-F".equals(arg)) {
                hasForce = true;
            } else if (isPositiveInteger(arg)) {
                hasPid = true;
            }
        }
        if (!hasPid) {
            return OpsValidationResult.deny("jstack 需要指定有效的正整数 PID");
        }
        if (!hasForce) {
            return OpsValidationResult.deny("普通 jstack 无需审批，请直接调用 run_readonly_cmd；仅 jstack -F 需审批");
        }
        return OpsValidationResult.high("强制挂起目标 JVM 抓取线程栈（jstack -F 会暂停目标进程）", argv);
    }

    private static OpsValidationResult validateKillOps(List<String> argv) {
        if (argv.size() < 2) {
            return OpsValidationResult.deny("kill 必须指定目标 PID");
        }
        boolean afterDoubleDash = false;
        int pidCount = 0;
        for (int i = 1; i < argv.size(); i++) {
            String arg = argv.get(i);
            if ("--".equals(arg)) {
                afterDoubleDash = true;
                continue;
            }
            if (!afterDoubleDash && ("-s".equals(arg) || "-n".equals(arg))) {
                if (i + 1 >= argv.size()) {
                    return OpsValidationResult.deny("kill " + arg + " 缺少信号名");
                }
                String sig = argv.get(++i).toUpperCase(Locale.ROOT);
                if (!KILL_SIGNAL_NAMES.contains(sig) && !isPositiveInteger(sig)) {
                    return OpsValidationResult.deny("kill 不合法的信号参数: " + sig);
                }
                continue;
            }
            if (!afterDoubleDash && arg.startsWith("-") && !"-1".equals(arg)) {
                String sig = arg.substring(1).toUpperCase(Locale.ROOT);
                if (KILL_SIGNAL_NAMES.contains(sig) || isNonNegativeInteger(sig)) {
                    continue;
                }
                return OpsValidationResult.deny("kill 不合法的信号或参数: " + arg);
            }
            int pid;
            try {
                pid = Integer.parseInt(arg);
            } catch (NumberFormatException e) {
                return OpsValidationResult.deny("kill 目标必须是明确的整数 PID: " + arg);
            }
            if (pid <= 1) {
                return OpsValidationResult.deny("安全红线拦截：严禁对 PID <= 1 或 -1 进程组发送 kill 信号 (" + pid + ")");
            }
            pidCount++;
        }
        if (pidCount == 0) {
            return OpsValidationResult.deny("kill 未指定任何有效的目标 PID");
        }
        return OpsValidationResult.high("向指定进程发送终止/信号（kill）", argv);
    }

    private static OpsValidationResult validatePkillOps(List<String> argv) {
        List<String> patterns = new ArrayList<String>();
        for (int i = 1; i < argv.size(); i++) {
            String arg = argv.get(i);
            if ("-u".equals(arg) || "-U".equals(arg) || "-t".equals(arg)
                    || "-g".equals(arg) || "-P".equals(arg) || "-s".equals(arg) || "--signal".equals(arg)) {
                if (i + 1 < argv.size()) {
                    i++;
                }
                continue;
            }
            if (arg.startsWith("-") && !"-1".equals(arg)) {
                continue;
            }
            patterns.add(arg);
        }
        if (patterns.isEmpty()) {
            return OpsValidationResult.deny("pkill 必须指定明确的进程匹配模式");
        }
        for (int i = 0; i < patterns.size(); i++) {
            String p = patterns.get(i).trim();
            String lower = p.toLowerCase(Locale.ROOT);
            if ("-1".equals(p) || p.length() < 2 || CORE_PROCESS_NAMES.contains(lower)) {
                return OpsValidationResult.deny("安全红线拦截：严禁 pkill 匹配过宽或系统核心进程 (" + p + ")");
            }
        }
        return OpsValidationResult.high("按进程名批量发送信号（pkill）", argv);
    }

    private static OpsValidationResult validateServiceOps(String exe, List<String> argv) {
        List<String> pos = collectPositionalArgs(argv);
        if (pos.isEmpty()) {
            return OpsValidationResult.deny(exe + " 缺少子命令与目标服务名");
        }
        for (int i = 0; i < pos.size(); i++) {
            if (FORBIDDEN_SYSTEMCTL_ACTIONS.contains(pos.get(i).toLowerCase(Locale.ROOT))) {
                return OpsValidationResult.deny("安全红线拦截：严禁执行系统电源/禁用操作 (" + pos.get(i) + ")");
            }
        }
        if ("systemctl".equals(exe)) {
            if (pos.size() < 2) {
                return OpsValidationResult.deny("systemctl 需要指定动作与服务名（例如 systemctl restart app.service）");
            }
            String action = pos.get(0).toLowerCase(Locale.ROOT);
            if (!ALLOWED_SYSTEMCTL_ACTIONS.contains(action)) {
                return OpsValidationResult.deny("systemctl 仅允许 start/stop/restart/reload 等受控动作，禁止: " + action);
            }
            return OpsValidationResult.high("系统服务状态变更（systemctl " + action + " " + pos.get(1) + "）", argv);
        }
        if ("service".equals(exe)) {
            if (pos.size() < 2) {
                return OpsValidationResult.deny("service 需要指定服务名与动作（例如 service nginx restart）");
            }
            String action = pos.get(1).toLowerCase(Locale.ROOT);
            if (!ALLOWED_SERVICE_ACTIONS.contains(action)) {
                return OpsValidationResult.deny("service 仅允许 start/stop/restart/reload，禁止: " + action);
            }
            return OpsValidationResult.high("系统服务状态变更（service " + pos.get(0) + " " + action + "）", argv);
        }
        if (pos.size() < 2) {
            return OpsValidationResult.deny("launchctl 需要指定动作与服务目标");
        }
        String action = pos.get(0).toLowerCase(Locale.ROOT);
        if (!ALLOWED_LAUNCHCTL_ACTIONS.contains(action)) {
            return OpsValidationResult.deny("launchctl 仅允许 start/stop/kickstart/bootout/bootstrap，禁止: " + action);
        }
        return OpsValidationResult.high("macOS 服务生命周期变更（launchctl " + action + "）", argv);
    }

    private static OpsValidationResult validateDockerOps(List<String> argv) {
        String sub = findFirstNonFlagArg(argv);
        if (sub.isEmpty()) {
            return OpsValidationResult.deny("docker 需要指定子命令");
        }
        if ("logs".equals(sub)) {
            boolean hasTail = false;
            int tailVal = -1;
            int containerCount = 0;
            boolean pastSub = false;
            for (int i = 1; i < argv.size(); i++) {
                String arg = argv.get(i);
                if (!pastSub) {
                    if (sub.equals(arg)) {
                        pastSub = true;
                    }
                    continue;
                }
                if ("-f".equals(arg) || "--follow".equals(arg)) {
                    return OpsValidationResult.deny("docker logs 禁止 -f/--follow 持续阻塞跟踪");
                }
                if ("--tail".equals(arg)) {
                    if (i + 1 >= argv.size()) {
                        return OpsValidationResult.deny("docker logs --tail 缺少行数参数");
                    }
                    tailVal = parsePositiveIntOrMinusOne(argv.get(++i));
                    hasTail = true;
                } else if (arg.startsWith("--tail=")) {
                    tailVal = parsePositiveIntOrMinusOne(arg.substring("--tail=".length()));
                    hasTail = true;
                } else if (!arg.startsWith("-")) {
                    containerCount++;
                }
            }
            if (!hasTail || tailVal <= 0 || tailVal > MAX_DOCKER_LOG_TAIL) {
                return OpsValidationResult.deny("docker logs 必须带 --tail <N> 且 1 <= N <= " + MAX_DOCKER_LOG_TAIL);
            }
            if (containerCount == 0) {
                return OpsValidationResult.deny("docker logs 必须指定容器名或 ID");
            }
            return OpsValidationResult.medium("读取容器近期日志（docker logs --tail " + tailVal + "）", argv);
        }
        if ("start".equals(sub) || "stop".equals(sub) || "restart".equals(sub)) {
            List<String> pos = collectPositionalArgs(argv);
            if (pos.size() < 2) {
                return OpsValidationResult.deny("docker " + sub + " 必须指定至少一个容器名或 ID");
            }
            return OpsValidationResult.high("容器启停变更（docker " + sub + "）", argv);
        }
        return OpsValidationResult.deny("docker 仅允许 logs(--tail)/start/stop/restart，禁止子命令: " + sub);
    }

    private static OpsValidationResult validateFileAndArchiveOps(String exe, List<String> argv) {
        List<String> paths = new ArrayList<String>();
        boolean hasTruncateSize = false;
        for (int i = 1; i < argv.size(); i++) {
            String arg = argv.get(i);
            if ("truncate".equals(exe) && ("-s".equals(arg) || "--size".equals(arg))) {
                hasTruncateSize = true;
                if (i + 1 < argv.size()) {
                    i++;
                }
                continue;
            }
            if ("truncate".equals(exe) && (arg.startsWith("-s") || arg.startsWith("--size="))) {
                hasTruncateSize = true;
                continue;
            }
            if (arg.startsWith("-")) {
                continue;
            }
            paths.add(arg);
        }

        if ("truncate".equals(exe) && !hasTruncateSize) {
            return OpsValidationResult.deny("truncate 必须明确指定 -s / --size（例如 truncate -s 0 app.log）");
        }
        int minPaths = ("mv".equals(exe) || "cp".equals(exe)) ? 2 : 1;
        if (paths.size() < minPaths) {
            return OpsValidationResult.deny(exe + " 需要至少 " + minPaths + " 个目标路径参数");
        }

        boolean destructive = "rm".equals(exe) || "truncate".equals(exe) || "mv".equals(exe);
        for (int i = 0; i < paths.size(); i++) {
            String p = paths.get(i);
            if ((destructive || "cp".equals(exe)) && hasWildcard(p)) {
                return OpsValidationResult.deny("安全红线拦截：" + exe + " 禁止使用通配符 * 或 ? (" + p + ")");
            }
            if (isSensitivePath(p)) {
                return OpsValidationResult.deny("安全红线拦截：禁止对敏感凭证路径执行 " + exe + " (" + p + ")");
            }
            String pathErr = checkOutputPathSafety(p);
            if (pathErr != null) {
                if (destructive || "mkdir".equals(exe) || "touch".equals(exe) || i == paths.size() - 1) {
                    return OpsValidationResult.deny(pathErr);
                }
            }
            if ("tar".equals(exe) || "gzip".equals(exe) || "zip".equals(exe)) {
                if (isProtectedExactOrSubtree(p)) {
                    return OpsValidationResult.deny("安全红线拦截：禁止对系统关键目录执行归档或压缩覆盖 (" + p + ")");
                }
            }
        }

        if (destructive) {
            return OpsValidationResult.high("文件删除/截断/移动操作（" + exe + "）", argv);
        }
        return OpsValidationResult.medium("文件复制/归档/目录创建操作（" + exe + "）", argv);
    }

    private static OpsValidationResult validateNetworkProbeOps(String exe, List<String> argv) {
        boolean hasUrl = false;
        boolean hasTimeout = false;
        for (int i = 1; i < argv.size(); i++) {
            String arg = argv.get(i);
            String lower = arg.toLowerCase(Locale.ROOT);
            if (lower.startsWith("file:") || lower.contains("://") && !lower.startsWith("http://") && !lower.startsWith("https://")) {
                return OpsValidationResult.deny(exe + " 仅允许 http:// 或 https:// 协议，禁止: " + arg);
            }
            if (lower.startsWith("http://") || lower.startsWith("https://")) {
                hasUrl = true;
            }
            if (arg.startsWith("@")) {
                String localFile = arg.substring(1);
                if (isSensitivePath(localFile) || isProtectedExactOrSubtree(localFile)) {
                    return OpsValidationResult.deny("安全红线拦截：禁止通过 @ 读取本地敏感或系统文件: " + localFile);
                }
            }
            if ("-o".equals(arg) || "--output".equals(arg) || "-O".equals(arg) || "--output-document".equals(arg)) {
                if ("-O".equals(arg) && "curl".equals(exe)) {
                    continue;
                }
                if (i + 1 < argv.size()) {
                    String outTarget = argv.get(++i);
                    String err = checkOutputPathSafety(outTarget);
                    if (err != null) {
                        return OpsValidationResult.deny(err);
                    }
                }
            }
            if ("curl".equals(exe) && ("-m".equals(arg) || "--max-time".equals(arg) || arg.startsWith("--max-time="))) {
                hasTimeout = true;
            }
            if ("wget".equals(exe) && ("-T".equals(arg) || "--timeout".equals(arg) || arg.startsWith("--timeout="))) {
                hasTimeout = true;
            }
            if (isSensitivePath(arg)) {
                return OpsValidationResult.deny("安全红线拦截：参数包含敏感关键字或受保护路径: " + arg);
            }
        }
        if (!hasUrl) {
            return OpsValidationResult.deny(exe + " 必须提供明确的 http:// 或 https:// 请求地址");
        }
        List<String> normalized = new ArrayList<String>(argv.size() + 3);
        normalized.add(argv.get(0));
        if (!hasTimeout) {
            if ("curl".equals(exe)) {
                normalized.add("--max-time");
                normalized.add("15");
            } else {
                normalized.add("--timeout=15");
                normalized.add("-t");
                normalized.add("2");
            }
        }
        for (int i = 1; i < argv.size(); i++) {
            normalized.add(argv.get(i));
        }
        return OpsValidationResult.medium("HTTP 网络探测（" + exe + "，已确保超时保护）", normalized);
    }

    private static OpsValidationResult validateTcpdumpOps(List<String> argv) {
        int count = -1;
        for (int i = 1; i < argv.size(); i++) {
            String arg = argv.get(i);
            if ("-c".equals(arg)) {
                if (i + 1 >= argv.size()) {
                    return OpsValidationResult.deny("tcpdump -c 缺少抓包数量");
                }
                count = parsePositiveIntOrMinusOne(argv.get(++i));
            } else if (arg.startsWith("-c") && arg.length() > 2) {
                count = parsePositiveIntOrMinusOne(arg.substring(2));
            } else if ("-w".equals(arg) && i + 1 < argv.size()) {
                String outFile = argv.get(++i);
                String err = checkOutputPathSafety(outFile);
                if (err != null) {
                    return OpsValidationResult.deny(err);
                }
            }
        }
        if (count <= 0 || count > MAX_TCPDUMP_PACKETS) {
            return OpsValidationResult.deny("tcpdump 必须显式指定 -c <N> 抓包上限且 1 <= N <= " + MAX_TCPDUMP_PACKETS);
        }
        return OpsValidationResult.medium("有限抓包采样（tcpdump -c " + count + "）", argv);
    }

    private static OpsValidationResult validateSysctlOps(List<String> argv) {
        boolean hasWrite = false;
        boolean hasAssignment = false;
        for (int i = 1; i < argv.size(); i++) {
            String arg = argv.get(i);
            if ("-w".equals(arg) || "--write".equals(arg)) {
                hasWrite = true;
            } else if (arg.contains("=") && !arg.startsWith("-")) {
                hasAssignment = true;
                if (isSensitivePath(arg)) {
                    return OpsValidationResult.deny("sysctl 参数包含敏感关键字");
                }
            }
        }
        if (!hasWrite || !hasAssignment) {
            return OpsValidationResult.deny("sysctl 修改内核参数需使用 -w key=value；只读查看请用 run_readonly_cmd");
        }
        return OpsValidationResult.high("动态修改内核参数（sysctl -w）", argv);
    }

    private static OpsValidationResult validatePermOps(String exe, List<String> argv) {
        List<String> pos = collectPositionalArgs(argv);
        if (pos.size() < 2) {
            return OpsValidationResult.deny(exe + " 需要指定权限/属主与至少一个目标路径");
        }
        for (int i = 1; i < pos.size(); i++) {
            String p = pos.get(i);
            if (hasWildcard(p)) {
                return OpsValidationResult.deny("安全红线拦截：" + exe + " 禁止使用通配符 (" + p + ")");
            }
            if (isSensitivePath(p)) {
                return OpsValidationResult.deny("安全红线拦截：禁止修改敏感路径权限 (" + p + ")");
            }
            String err = checkOutputPathSafety(p);
            if (err != null) {
                return OpsValidationResult.deny(err);
            }
        }
        return OpsValidationResult.high("文件权限/属主变更（" + exe + "）", argv);
    }

    private static String validateKeyPathInSpec(String spec, String keyPrefix) {
        int idx = spec.indexOf(keyPrefix);
        if (idx < 0) {
            return null;
        }
        String rest = spec.substring(idx + keyPrefix.length());
        int comma = rest.indexOf(',');
        String path = comma >= 0 ? rest.substring(0, comma) : rest;
        if (path.trim().isEmpty()) {
            return "参数 " + keyPrefix + " 缺少目标路径";
        }
        return checkOutputPathSafety(path.trim());
    }

    private static String checkOutputPathSafety(String rawPath) {
        if (rawPath == null || rawPath.trim().isEmpty()) {
            return "目标路径不能为空";
        }
        if (isSensitivePath(rawPath)) {
            return "安全红线拦截：禁止操作敏感凭证路径 (" + rawPath + ")";
        }
        if (isProtectedExactOrSubtree(rawPath)) {
            return "安全红线拦截：禁止破坏或覆盖系统关键目录 (" + rawPath + ")";
        }
        return null;
    }

    private static boolean isProtectedExactOrSubtree(String rawPath) {
        String norm = normalizePath(rawPath);
        if (norm.isEmpty()) {
            return false;
        }
        if (PROTECTED_EXACT_PATHS.contains(norm)) {
            return true;
        }
        for (int i = 0; i < PROTECTED_SUBTREE_PREFIXES.size(); i++) {
            if (norm.startsWith(PROTECTED_SUBTREE_PREFIXES.get(i))) {
                return true;
            }
        }
        return false;
    }

    private static String normalizePath(String rawPath) {
        if (rawPath == null) {
            return "";
        }
        String s = rawPath.trim();
        while (s.contains("//")) {
            s = s.replace("//", "/");
        }
        while (s.length() > 1 && s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private static boolean isSensitivePath(String path) {
        if (path == null) {
            return false;
        }
        String lower = path.toLowerCase(Locale.ROOT);
        for (int i = 0; i < SENSITIVE_PATH_KEYWORDS.size(); i++) {
            if (lower.contains(SENSITIVE_PATH_KEYWORDS.get(i))) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasWildcard(String s) {
        return s != null && (s.indexOf('*') >= 0 || s.indexOf('?') >= 0);
    }

    private static boolean hasControlChars(String s) {
        return s.indexOf('\0') >= 0 || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0;
    }

    private static boolean isPositiveInteger(String s) {
        return parsePositiveIntOrMinusOne(s) > 0;
    }

    private static boolean isNonNegativeInteger(String s) {
        if (s == null || s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static int parsePositiveIntOrMinusOne(String s) {
        if (s == null || s.trim().isEmpty()) {
            return -1;
        }
        try {
            int v = Integer.parseInt(s.trim());
            return v > 0 ? v : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static List<String> collectPositionalArgs(List<String> argv) {
        List<String> pos = new ArrayList<String>();
        for (int i = 1; i < argv.size(); i++) {
            String arg = argv.get(i);
            if (!arg.startsWith("-")) {
                pos.add(arg);
            }
        }
        return pos;
    }

    public static boolean containsShellInjection(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        return text.indexOf(';') >= 0
                || text.indexOf('&') >= 0
                || text.indexOf('|') >= 0
                || text.indexOf('`') >= 0
                || text.indexOf('>') >= 0
                || text.indexOf('<') >= 0
                || text.indexOf('\n') >= 0
                || text.indexOf('\r') >= 0
                || text.contains("$(");
    }

    private static List<String> splitCommandTokens(String raw) {
        List<String> tokens = new ArrayList<String>();
        StringBuilder current = new StringBuilder();
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (inSingle) {
                if (ch == '\'') {
                    inSingle = false;
                } else {
                    current.append(ch);
                }
            } else if (inDouble) {
                if (ch == '"') {
                    inDouble = false;
                } else if (ch == '\\' && i + 1 < raw.length()) {
                    current.append(raw.charAt(++i));
                } else {
                    current.append(ch);
                }
            } else if (ch == '\'') {
                inSingle = true;
            } else if (ch == '"') {
                inDouble = true;
            } else if (Character.isWhitespace(ch)) {
                if (current.length() > 0) {
                    tokens.add(current.toString());
                    current.setLength(0);
                }
            } else {
                current.append(ch);
            }
        }
        if (current.length() > 0) {
            tokens.add(current.toString());
        }
        return tokens;
    }

    private static String extractBaseName(String exe) {
        int slash = exe.lastIndexOf('/');
        int bslash = exe.lastIndexOf('\\');
        int idx = Math.max(slash, bslash);
        return idx >= 0 && idx + 1 < exe.length() ? exe.substring(idx + 1) : exe;
    }

    private static String findFirstNonFlagArg(List<String> argv) {
        for (int i = 1; i < argv.size(); i++) {
            String arg = argv.get(i);
            if (!arg.startsWith("-")) {
                return arg;
            }
        }
        return "";
    }

    private static String findJcmdSubcommand(List<String> argv) {
        int positionalCount = 0;
        for (int i = 1; i < argv.size(); i++) {
            String arg = argv.get(i);
            if (arg.startsWith("-")) {
                continue;
            }
            positionalCount++;
            if (positionalCount == 2) {
                return arg;
            }
        }
        return "";
    }

    private static boolean hasFlagPrefix(List<String> argv, String prefix) {
        for (int i = 1; i < argv.size(); i++) {
            if (argv.get(i).startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasShortFlagChar(List<String> argv, char targetFlag) {
        for (int i = 1; i < argv.size(); i++) {
            String arg = argv.get(i);
            if (arg.startsWith("-") && !arg.startsWith("--") && arg.indexOf(targetFlag) >= 0) {
                return true;
            }
        }
        return false;
    }

    private String sanitizeAndTruncate(String text) {
        String masked = SensitiveArgMasker.maskCommandLine(text, maskSensitiveArgs);
        if (masked.length() <= MAX_OUTPUT_CHARS) {
            return masked;
        }
        return masked.substring(0, MAX_OUTPUT_CHARS)
                + "\n...(输出超过 " + MAX_OUTPUT_CHARS + " 字符已安全截断)";
    }

    private static String buildPreview(String output) {
        if (output == null || output.trim().isEmpty()) {
            return "(无输出)";
        }
        String[] lines = output.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (int i = 0; i < lines.length && shown < MAX_PREVIEW_LINES; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) {
                continue;
            }
            if (shown > 0) {
                sb.append('\n');
            }
            sb.append("  ").append(line);
            shown++;
        }
        if (lines.length > MAX_PREVIEW_LINES) {
            sb.append("\n  ...(共 ").append(lines.length).append(" 行，完整输出已提交给 AI)");
        }
        return sb.toString();
    }

    private static String formatArgvSummary(List<String> argv) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < argv.size(); i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(argv.get(i));
        }
        return sb.toString();
    }

    private AiToolExecutionResult unavailableServiceResult(AiToolCall call, String summary, long start) {
        String msg = "当前运行环境未注入 DiagnosticService，无法调用该内部巡检工具";
        return new AiToolExecutionResult(
                call.getId(), call.getName(), summary, false, false,
                System.currentTimeMillis() - start, msg, msg);
    }

    private AiToolExecutionResult rejectedCmdResult(AiToolCall call, String summary, String reason, long start) {
        String msg = "命令被安全策略拒绝: " + reason;
        return new AiToolExecutionResult(
                call.getId(), call.getName(), summary, false, false,
                System.currentTimeMillis() - start, msg, msg,
                ToolRiskLevel.DENY, AiToolExecutionResult.ExecutionStatus.POLICY_BLOCKED);
    }
}
