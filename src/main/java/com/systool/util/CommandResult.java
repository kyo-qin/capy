package com.systool.util;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 外部命令执行结果封装。
 */
public class CommandResult {

    private final List<String> command;
    private final int exitCode;
    private final String stdout;
    private final String stderr;
    private final boolean timedOut;
    private final long durationMs;
    private final String errorMessage;

    public CommandResult(
            List<String> command,
            int exitCode,
            String stdout,
            String stderr,
            boolean timedOut,
            long durationMs,
            String errorMessage) {
        this.command = command == null
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(command));
        this.exitCode = exitCode;
        this.stdout = stdout == null ? "" : stdout;
        this.stderr = stderr == null ? "" : stderr;
        this.timedOut = timedOut;
        this.durationMs = durationMs;
        this.errorMessage = errorMessage == null ? "" : errorMessage;
    }

    public boolean isSuccess() {
        return !timedOut && exitCode == 0 && errorMessage.isEmpty();
    }

    public List<String> getCommand() {
        return command;
    }

    public int getExitCode() {
        return exitCode;
    }

    public String getStdout() {
        return stdout;
    }

    public String getStderr() {
        return stderr;
    }

    public boolean isTimedOut() {
        return timedOut;
    }

    public long getDurationMs() {
        return durationMs;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    /**
     * 获取对用户友好的失败摘要（自动过滤 JAVA_TOOL_OPTIONS 等 JVM 环境提示噪音）。
     */
    public String getFailureReason() {
        if (timedOut) {
            return "命令执行超时 (" + durationMs + " ms)";
        }
        if (!errorMessage.isEmpty()) {
            return errorMessage;
        }
        String errLine = firstMeaningfulLine(stderr);
        if (errLine != null) {
            return errLine;
        }
        String outFailure = findFailureInStdout(stdout);
        if (outFailure != null) {
            return outFailure;
        }
        return "退出码 " + exitCode;
    }

    private static boolean isJvmNoiseLine(String line) {
        if (line == null) {
            return true;
        }
        String t = line.trim();
        if (t.isEmpty()) {
            return true;
        }
        if (t.startsWith("Picked up JAVA_TOOL_OPTIONS:") || t.startsWith("Picked up _JAVA_OPTIONS:")) {
            return true;
        }
        if (t.startsWith("OpenJDK 64-Bit Server VM warning:")) {
            return true;
        }
        return t.startsWith("Java HotSpot") && t.toLowerCase().contains("warning");
    }

    private static String firstMeaningfulLine(String text) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        String[] lines = text.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        for (int i = 0; i < lines.length; i++) {
            String trimmed = lines[i].trim();
            if (!isJvmNoiseLine(trimmed)) {
                return trimmed;
            }
        }
        return null;
    }

    private static String findFailureInStdout(String text) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        String[] lines = text.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        for (int i = 0; i < lines.length; i++) {
            String trimmed = lines[i].trim();
            if (isJvmNoiseLine(trimmed)) {
                continue;
            }
            if (trimmed.contains("[ERROR]")
                    || trimmed.contains("Connect to telnet server error")
                    || trimmed.contains("attach fail")
                    || trimmed.contains("Exception")
                    || trimmed.contains("Error:")) {
                if (i + 1 < lines.length) {
                    String next = lines[i + 1].trim();
                    if (!next.isEmpty() && !isJvmNoiseLine(next)
                            && (next.contains("Exception") || next.contains("Error") || next.contains("Caused by"))) {
                        return trimmed + " | " + next;
                    }
                }
                return trimmed;
            }
        }
        return null;
    }
}
