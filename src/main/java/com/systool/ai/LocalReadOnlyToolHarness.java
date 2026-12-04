package com.systool.ai;

import com.systool.collector.DiagnosticService;
import com.systool.model.DiagnosticReport;
import com.systool.model.HostCapacityTuningReport;
import com.systool.model.HostResourceSnapshot;
import com.systool.model.JavaProcessInfo;
import com.systool.util.CommandExecutor;
import com.systool.util.CommandResult;
import com.systool.util.FormatUtils;
import com.systool.util.OsDetector;
import com.systool.util.SensitiveArgMasker;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 本地只读系统工具 Harness：封装 SysTool 内部只读巡检能力与严格白名单防注入命令执行器。
 */
public class LocalReadOnlyToolHarness {

    public static final long CMD_TIMEOUT_MS = 8000L;
    public static final int MAX_OUTPUT_CHARS = 6000;
    private static final int MAX_PREVIEW_LINES = 6;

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

    private static final List<String> SENSITIVE_PATH_KEYWORDS = Collections.unmodifiableList(Arrays.asList(
            "/etc/shadow", "/etc/gshadow", "/etc/sudoers",
            "/.ssh", ".ssh/", "id_rsa", "id_ed25519", "id_ecdsa", "id_dsa",
            ".aws", ".kube", ".netrc", "keychain", ".env",
            "secret", "token", "password", "credentials"
    ));

    private static final String TOOLS_SCHEMA_JSON = "["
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
            + "}}"
            + "]";

    private final DiagnosticService diagnosticService;
    private final boolean maskSensitiveArgs;

    public LocalReadOnlyToolHarness(DiagnosticService diagnosticService, boolean maskSensitiveArgs) {
        this.diagnosticService = diagnosticService;
        this.maskSensitiveArgs = maskSensitiveArgs;
    }

    public String buildToolsSchemaJson() {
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

    public AiToolExecutionResult execute(AiToolCall toolCall) {
        long start = System.currentTimeMillis();
        if (toolCall == null) {
            return new AiToolExecutionResult("", "", "", false, false, 0L, "空工具调用", "空工具调用");
        }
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
            return executeRunReadOnlyCmd(toolCall, argsJson, start);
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

    private AiToolExecutionResult executeRunReadOnlyCmd(AiToolCall call, String argsJson, long start) {
        String executable = OpenAiChatStreamClient.extractStringArg(argsJson, "executable");
        List<String> args = OpenAiChatStreamClient.extractStringArrayArg(argsJson, "args");
        List<String> argv = new ArrayList<String>();

        if (!executable.isEmpty()) {
            if (containsShellInjection(executable)) {
                String reason = "可执行名包含非法 Shell 控制符，已拒绝执行";
                return rejectedCmdResult(call, executable, reason, start);
            }
            argv.add(executable.trim());
            for (int i = 0; i < args.size(); i++) {
                argv.add(args.get(i));
            }
        } else {
            String rawCommand = OpenAiChatStreamClient.extractStringArg(argsJson, "command");
            if (rawCommand.isEmpty()) {
                return rejectedCmdResult(call, "(empty)", "缺少必填参数 executable", start);
            }
            if (containsShellInjection(rawCommand)) {
                return rejectedCmdResult(call, rawCommand, "检测到 Shell 管道/重定向/串联控制符，已拒绝执行", start);
            }
            argv.addAll(splitCommandTokens(rawCommand));
        }

        String summary = formatArgvSummary(argv);
        ValidationResult validation = validateReadOnlyCommand(argv);
        if (!validation.isAllowed()) {
            return rejectedCmdResult(call, summary, validation.getReason(), start);
        }

        CommandResult res = CommandExecutor.execute(argv, CMD_TIMEOUT_MS);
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
        String output = sanitizeAndTruncate(sb.toString());
        return new AiToolExecutionResult(
                call.getId(), call.getName(), summary,
                true, res.isSuccess(), System.currentTimeMillis() - start, output, buildPreview(output));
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
        if (exeRaw.indexOf('\0') >= 0 || exeRaw.indexOf('\n') >= 0 || exeRaw.indexOf('\r') >= 0) {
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
            if (arg.indexOf('\0') >= 0 || arg.indexOf('\n') >= 0 || arg.indexOf('\r') >= 0) {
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
                String lower = arg.toLowerCase(Locale.ROOT);
                for (int k = 0; k < SENSITIVE_PATH_KEYWORDS.size(); k++) {
                    if (lower.contains(SENSITIVE_PATH_KEYWORDS.get(k))) {
                        return ValidationResult.deny("禁止读取潜在敏感凭证或受保护路径: " + arg);
                    }
                }
            }
        }

        return ValidationResult.allow();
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
                System.currentTimeMillis() - start, msg, msg);
    }
}
