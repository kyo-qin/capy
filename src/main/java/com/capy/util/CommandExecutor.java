package com.capy.util;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 带超时与并发排空流的外部命令执行器，支持 Linux root 自动切换进程属主执行。
 */
public final class CommandExecutor {

    private static final int MAX_CAPTURE_BYTES = 8 * 1024 * 1024;
    private static final long CANCEL_POLL_STEP_MS = 100L;

    /**
     * 外部命令执行期间的取消检查回调。
     */
    public interface CancelCheck {
        boolean isCancelled();
    }

    private CommandExecutor() {
    }

    public static CommandResult execute(List<String> command, long timeoutMs) {
        return execute(command, timeoutMs, null);
    }

    public static CommandResult execute(List<String> command, long timeoutMs, CancelCheck cancelCheck) {
        long start = System.currentTimeMillis();
        if (command == null || command.isEmpty()) {
            return new CommandResult(command, -1, "", "", false, 0L, "空命令");
        }
        if (cancelCheck != null && cancelCheck.isCancelled()) {
            return new CommandResult(command, -1, "", "", false, 0L, "命令执行已被用户中断");
        }
        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            process = pb.start();

            StreamGobbler stdoutGobbler = new StreamGobbler(process.getInputStream());
            StreamGobbler stderrGobbler = new StreamGobbler(process.getErrorStream());
            Thread tOut = new Thread(stdoutGobbler, "capy-cmd-out");
            Thread tErr = new Thread(stderrGobbler, "capy-cmd-err");
            tOut.setDaemon(true);
            tErr.setDaemon(true);
            tOut.start();
            tErr.start();

            boolean finished = false;
            boolean cancelled = false;
            if (cancelCheck == null) {
                finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            } else {
                long deadline = start + Math.max(0L, timeoutMs);
                while (true) {
                    if (cancelCheck.isCancelled()) {
                        cancelled = true;
                        break;
                    }
                    long remaining = deadline - System.currentTimeMillis();
                    if (remaining <= 0L) {
                        break;
                    }
                    long step = Math.min(CANCEL_POLL_STEP_MS, remaining);
                    if (process.waitFor(step, TimeUnit.MILLISECONDS)) {
                        finished = true;
                        break;
                    }
                }
            }

            if (cancelled) {
                process.destroyForcibly();
                tOut.join(500);
                tErr.join(500);
                long elapsed = System.currentTimeMillis() - start;
                return new CommandResult(
                        command,
                        -1,
                        stdoutGobbler.getContent(),
                        stderrGobbler.getContent(),
                        false,
                        elapsed,
                        "命令执行已被用户中断");
            }

            if (!finished) {
                process.destroyForcibly();
                tOut.join(500);
                tErr.join(500);
                long elapsed = System.currentTimeMillis() - start;
                return new CommandResult(
                        command,
                        -1,
                        stdoutGobbler.getContent(),
                        stderrGobbler.getContent(),
                        true,
                        elapsed,
                        "命令执行超时 (" + timeoutMs + " ms)");
            }

            tOut.join(2000);
            tErr.join(2000);
            int code = process.exitValue();
            long elapsed = System.currentTimeMillis() - start;
            return new CommandResult(
                    command,
                    code,
                    stdoutGobbler.getContent(),
                    stderrGobbler.getContent(),
                    false,
                    elapsed,
                    "");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (process != null) {
                process.destroyForcibly();
            }
            return new CommandResult(
                    command, -1, "", "", false, System.currentTimeMillis() - start, "命令执行被中断");
        } catch (IOException e) {
            return new CommandResult(
                    command,
                    -1,
                    "",
                    "",
                    false,
                    System.currentTimeMillis() - start,
                    "无法启动命令: " + e.getMessage());
        }
    }

    public static CommandResult execute(long timeoutMs, String... args) {
        return execute(Arrays.asList(args), timeoutMs);
    }

    /**
     * 若当前为 Linux root 且目标进程属于其他非 root 用户，自动通过 sudo -n -u / su 切换属主执行。
     */
    public static CommandResult executeAsUser(String targetUser, List<String> command, long timeoutMs) {
        if (!OsDetector.shouldSwitchUser(targetUser)) {
            return execute(command, timeoutMs);
        }
        String cleanUser = targetUser.trim();
        List<String> sudoCmd = new ArrayList<String>();
        sudoCmd.add("sudo");
        sudoCmd.add("-n");
        sudoCmd.add("-u");
        sudoCmd.add(cleanUser);
        sudoCmd.add("--");
        sudoCmd.addAll(command);
        CommandResult sudoResult = execute(sudoCmd, timeoutMs);
        if (sudoResult.isSuccess()) {
            return sudoResult;
        }
        List<String> suCmd = new ArrayList<String>();
        suCmd.add("su");
        suCmd.add("-s");
        suCmd.add("/bin/sh");
        suCmd.add(cleanUser);
        suCmd.add("-c");
        suCmd.add(joinShellCommand(command));
        CommandResult suResult = execute(suCmd, timeoutMs);
        if (suResult.isSuccess()) {
            return suResult;
        }
        return suResult.getStderr().isEmpty() ? sudoResult : suResult;
    }

    private static String joinShellCommand(List<String> args) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < args.size(); i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(shellSingleQuote(args.get(i)));
        }
        return sb.toString();
    }

    private static String shellSingleQuote(String s) {
        if (s == null) {
            return "''";
        }
        return "'" + s.replace("'", "'\"'\"'") + "'";
    }

    private static final class StreamGobbler implements Runnable {
        private final InputStream inputStream;
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

        private StreamGobbler(InputStream inputStream) {
            this.inputStream = inputStream;
        }

        @Override
        public void run() {
            byte[] chunk = new byte[8192];
            int total = 0;
            try {
                int len;
                while ((len = inputStream.read(chunk)) != -1) {
                    if (total < MAX_CAPTURE_BYTES) {
                        int writable = Math.min(len, MAX_CAPTURE_BYTES - total);
                        buffer.write(chunk, 0, writable);
                        total += writable;
                    }
                }
            } catch (IOException ignored) {
            } finally {
                try {
                    inputStream.close();
                } catch (IOException ignored) {
                }
            }
        }

        private String getContent() {
            return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
