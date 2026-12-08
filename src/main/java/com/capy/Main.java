package com.capy;

import com.capy.collector.DiagnosticService;
import com.capy.config.AiConfig;
import com.capy.config.AppConfig;
import com.capy.model.DiagnosticReport;
import com.capy.model.HostCapacityTuningReport;
import com.capy.model.JavaProcessInfo;
import com.capy.otlp.OtlpAgentArguments;
import com.capy.otlp.OtlpReceiver;
import com.capy.report.ConsoleInspectionPrinter;
import com.capy.report.ReportExporter;
import com.capy.tui.TuiApp;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Capy — 终端 AIOps 与 Shell AI Harness（内置 Java 8 跨平台零侵入 JVM 诊断与巡检）。
 */
public final class Main {

    private static final String DEFAULT_VERSION = "0.1.0-preview.4";
    private static final String VERSION = resolveVersion();

    private Main() {
    }

    private static String resolveVersion() {
        Package pkg = Main.class.getPackage();
        if (pkg != null) {
            String implVersion = pkg.getImplementationVersion();
            if (implVersion != null && !implVersion.trim().isEmpty()) {
                return implVersion.trim();
            }
        }
        return DEFAULT_VERSION;
    }

    public static void main(String[] args) {
        AppConfig config;
        try {
            config = parseArgs(args);
        } catch (IllegalArgumentException e) {
            System.err.println("参数错误: " + e.getMessage());
            printHelp();
            System.exit(2);
            return;
        }
        if (config == null) {
            return;
        }

        if (config.getRunMode() == AppConfig.RunMode.INSPECT) {
            runSingleInspect(config);
            return;
        }
        if (config.getRunMode() == AppConfig.RunMode.INSPECT_ALL) {
            runInspectAll(config);
            return;
        }
        if (config.getRunMode() == AppConfig.RunMode.TUNE) {
            runHostTune(config);
            return;
        }
        if (config.getRunMode() == AppConfig.RunMode.OTLP_RECEIVER) {
            runOtlpReceiver(config);
            return;
        }

        try {
            new TuiApp(config).run();
        } catch (IOException e) {
            System.err.println("启动 TUI 终端界面失败: " + e.getMessage());
            System.exit(1);
        }
    }

    private static void runOtlpReceiver(AppConfig config) {
        try {
            Path agent = OtlpAgentArguments.getAgentPath();
            OtlpReceiver receiver = new OtlpReceiver(config.getOtlpPort(), Paths.get(config.getExportDir()), System.out);
            Runtime.getRuntime().addShutdownHook(new Thread(receiver::close, "capy-otlp-shutdown"));
            receiver.start();

            System.out.println("OTLP/HTTP 接收地址：" + receiver.getEndpoint());
            System.out.println("采集目录：" + receiver.getCaptureDirectory().toAbsolutePath());
            if (!Files.isRegularFile(agent)) {
                System.out.println("请将 OpenTelemetry Java Agent JAR 放到：" + agent);
            }
            System.out.println("在被测应用的 -jar 之前加入以下 JVM 参数：");
            for (String argument : OtlpAgentArguments.forReceiver(receiver, agent)) {
                System.out.println("  " + argument);
            }
            System.out.println("按 Ctrl+C 停止接收。");
        } catch (IOException | URISyntaxException e) {
            System.err.println("启动 OTLP/HTTP 接收服务失败：" + e.getMessage());
            System.exit(1);
        }
    }

    private static void runSingleInspect(AppConfig config) {
        DiagnosticService service = new DiagnosticService(config);
        Integer pid = config.getInitialPid();
        if (pid == null) {
            System.err.println("请指定要巡检的进程 PID（例如: --inspect 12345）");
            System.exit(2);
            return;
        }

        List<JavaProcessInfo> list = service.getProcessCollector().listJavaProcesses();
        JavaProcessInfo target = null;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).getPid() == pid.intValue()) {
                target = list.get(i);
                break;
            }
        }
        if (target == null) {
            System.err.println("未发现 PID=" + pid + " 的本地 Java 进程，请检查 PID 是否正确。");
            System.exit(1);
            return;
        }

        DiagnosticReport report = service.runInspection(
                target, config.isFullMode(), config.isMaskSensitiveArgs(), config.getManualPort(),
                null, null, null, null, "", null, null, null);
        try {
            File htmlFile = ReportExporter.exportHtml(report, config.getExportDir());
            ConsoleInspectionPrinter.printSingleReport(System.out, report, htmlFile);
        } catch (IOException e) {
            ConsoleInspectionPrinter.printSingleReport(System.out, report, null);
            System.err.println("写入 HTML 报告失败: " + e.getMessage());
            System.exit(1);
        }
    }

    private static void runInspectAll(AppConfig config) {
        DiagnosticService service = new DiagnosticService(config);
        List<JavaProcessInfo> list = service.getProcessCollector().listJavaProcesses();
        if (list.isEmpty()) {
            System.out.println("当前本机未发现运行中的 Java 应用进程。");
            return;
        }

        List<DiagnosticReport> reports = new ArrayList<DiagnosticReport>();
        List<File> files = new ArrayList<File>();
        for (int i = 0; i < list.size(); i++) {
            JavaProcessInfo proc = list.get(i);
            DiagnosticReport report = service.runInspection(
                    proc, config.isFullMode(), config.isMaskSensitiveArgs(), config.getManualPort(),
                    null, null, null, null, "", null, null, null);
            File htmlFile = null;
            try {
                htmlFile = ReportExporter.exportHtml(report, config.getExportDir());
            } catch (IOException e) {
                System.err.println("PID " + proc.getPid() + " 写入 HTML 失败: " + e.getMessage());
            }
            reports.add(report);
            files.add(htmlFile);
            ConsoleInspectionPrinter.printSingleReport(System.out, report, htmlFile);
        }
        ConsoleInspectionPrinter.printInspectAllSummary(System.out, reports, files);
    }

    private static void runHostTune(AppConfig config) {
        DiagnosticService service = new DiagnosticService(config);
        HostCapacityTuningReport report = service.runHostCapacityTuning(null);
        try {
            File htmlFile = ReportExporter.exportHostTuningHtml(report, config.getExportDir());
            ConsoleInspectionPrinter.printHostTuningReport(System.out, report, htmlFile);
        } catch (IOException e) {
            ConsoleInspectionPrinter.printHostTuningReport(System.out, report, null);
            System.err.println("写入调优 HTML 报告失败: " + e.getMessage());
            System.exit(1);
        }
    }

    public static AppConfig parseArgs(String[] args) {
        AppConfig.RunMode mode = AppConfig.RunMode.TUI;
        Integer pid = null;
        String jdkHome = null;
        String exportDir = "./reports";
        boolean mask = true;
        boolean fullMode = true;
        List<String> jstackFiles = new ArrayList<String>();
        Integer port = null;
        long gcInterval = 2000L;
        int diffCount = 3;
        long diffInterval = 2000L;
        String aiUrl = null;
        String aiKey = null;
        String aiModel = null;
        int otlpPort = 4318;
        int otlpWebPort = 8088;

        if (args != null) {
            for (int i = 0; i < args.length; i++) {
                String arg = args[i];
                if ("--help".equals(arg) || "-h".equals(arg)) {
                    printHelp();
                    return null;
                } else if ("--version".equals(arg) || "-v".equals(arg)) {
                    System.out.println("Capy v" + VERSION + " (终端 AIOps 与 Shell AI Harness · 零侵入 JVM 诊断)");
                    return null;
                } else if ("--pid".equals(arg)) {
                    pid = parseIntArg(requireValue(args, ++i, arg), arg);
                } else if ("--inspect".equals(arg) || "--export".equals(arg)) {
                    mode = AppConfig.RunMode.INSPECT;
                    pid = parseIntArg(requireValue(args, ++i, arg), arg);
                } else if ("--inspect-all".equals(arg)) {
                    mode = AppConfig.RunMode.INSPECT_ALL;
                } else if ("--tune".equals(arg)) {
                    mode = AppConfig.RunMode.TUNE;
                } else if ("--otlp-receive".equals(arg)) {
                    mode = AppConfig.RunMode.OTLP_RECEIVER;
                } else if ("--otlp-port".equals(arg)) {
                    otlpPort = parseIntArg(requireValue(args, ++i, arg), arg);
                    if (otlpPort < 0 || otlpPort > 65535) {
                        throw new IllegalArgumentException("--otlp-port 需要 0 到 65535 之间的整数");
                    }
                } else if ("--otlp-web-port".equals(arg)) {
                    otlpWebPort = parseIntArg(requireValue(args, ++i, arg), arg);
                    if (otlpWebPort < 0 || otlpWebPort > 65535) {
                        throw new IllegalArgumentException("--otlp-web-port 需要 0 到 65535 之间的整数");
                    }
                } else if ("--out".equals(arg)) {
                    exportDir = requireValue(args, ++i, arg);
                } else if ("--jdk-home".equals(arg)) {
                    jdkHome = requireValue(args, ++i, arg);
                } else if ("--no-mask".equals(arg)) {
                    mask = false;
                } else if ("--quick".equals(arg)) {
                    fullMode = false;
                } else if ("--jstack-file".equals(arg)) {
                    String val = requireValue(args, ++i, arg);
                    jstackFiles.addAll(Arrays.asList(val.split(",")));
                } else if ("--port".equals(arg)) {
                    port = parseIntArg(requireValue(args, ++i, arg), arg);
                } else if ("--gc-interval".equals(arg)) {
                    gcInterval = parseIntArg(requireValue(args, ++i, arg), arg);
                } else if ("--diff-count".equals(arg)) {
                    diffCount = parseIntArg(requireValue(args, ++i, arg), arg);
                } else if ("--diff-interval".equals(arg)) {
                    diffInterval = parseIntArg(requireValue(args, ++i, arg), arg);
                } else if ("--ai-url".equals(arg)) {
                    aiUrl = requireValue(args, ++i, arg);
                } else if ("--ai-key".equals(arg)) {
                    aiKey = requireValue(args, ++i, arg);
                } else if ("--ai-model".equals(arg)) {
                    aiModel = requireValue(args, ++i, arg);
                } else {
                    throw new IllegalArgumentException("未知参数: " + arg);
                }
            }
        }

        return new AppConfig(
                mode, pid, jdkHome, exportDir, mask, fullMode,
                jstackFiles, port, gcInterval, diffCount, diffInterval,
                AiConfig.resolve(aiUrl, aiKey, aiModel), otlpPort, otlpWebPort);
    }

    private static String requireValue(String[] args, int idx, String flag) {
        if (idx >= args.length) {
            throw new IllegalArgumentException(flag + " 缺少参数值");
        }
        return args[idx];
    }

    private static int parseIntArg(String val, String flag) {
        try {
            return Integer.parseInt(val.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(flag + " 需要整数值，实际为: " + val);
        }
    }

    private static void printHelp() {
        System.out.println("Capy v" + VERSION + " - 终端 AIOps 与 Shell AI Harness（零侵入 JVM 诊断）");
        System.out.println("用法:");
        System.out.println("  java -jar capy.jar [选项]");
        System.out.println("选项:");
        System.out.println("  --pid <PID>              启动 TUI 并直接锁定指定 Java 进程");
        System.out.println("  --inspect <PID>          执行单应用一键 VM 巡检，在屏幕输出风险并导出 HTML 报告（别名 --export）");
        System.out.println("  --inspect-all            对本机全部 Java 应用执行一键 VM 巡检并逐一导出 HTML 报告");
        System.out.println("  --tune                   根据宿主机资源与已部署 VM 数量评估所有启动参数并导出调优 HTML 报告");
        System.out.println("  --otlp-receive           启动本机 OTLP/HTTP 接收服务，采集指标与 Trace");
        System.out.println("  --otlp-port <端口>       OTLP 接收端口（默认 4318，0 表示自动分配）");
        System.out.println("  --otlp-web-port <端口>   TUI 遥测 Web 查看端口（默认 8088，0 表示自动分配）");
        System.out.println("  --out <目录>             HTML 报告或 OTLP 采集目录（默认 ./reports）");
        System.out.println("  --jdk-home <目录>        显式指定 JDK 根目录（PATH 未配置时额外兜底）");
        System.out.println("  --jstack-file <文件列表> 逗号分隔的离线 JStack 文件（供 view 只读降级模式导入分析）");
        System.out.println("  --port <端口>            手动指定服务监听端口（供 view 只读网络过滤使用）");
        System.out.println("  --no-mask                关闭敏感 JVM 启动参数脱敏（默认开启脱敏为 ******）");
        System.out.println("  --quick                  无头巡检时跳过多帧堆栈延时，采用单次快速采样");
        System.out.println("  --diff-count <N>         多次堆栈对比采样帧数（默认 3）");
        System.out.println("  --diff-interval <毫秒>   多次堆栈对比采样间隔毫秒（默认 2000）");
        System.out.println("  --ai-url <URL>           OpenAI Chat Completions 接口地址（默认 DeepSeek 公网地址）");
        System.out.println("  --ai-key <KEY>           AI 接口 API Key（推荐通过 .env.local 或环境变量 CAPY_AI_KEY 传入，兼容 SYSTOOL_AI_KEY）");
        System.out.println("  --ai-model <模型>        AI 模型名称（默认 deepseek-chat，也可用环境变量 CAPY_AI_MODEL）");
        System.out.println("  -h, --help               显示帮助信息");
        System.out.println("  -v, --version            显示版本信息");
    }
}
