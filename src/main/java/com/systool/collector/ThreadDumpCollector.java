package com.systool.collector;

import com.systool.model.JavaProcessInfo;
import com.systool.model.ThreadDumpSnapshot;
import com.systool.parser.JStackParser;
import com.systool.util.CommandExecutor;
import com.systool.util.CommandResult;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * JStack 线程快照采集器（支持在线 jstack/jcmd + Linux root 切属主 + view 只读离线文件导入）。
 */
public class ThreadDumpCollector {

    public static final class DumpCollectResult {
        private final ThreadDumpSnapshot snapshot;
        private final String errorMessage;

        public DumpCollectResult(ThreadDumpSnapshot snapshot, String errorMessage) {
            this.snapshot = snapshot;
            this.errorMessage = errorMessage == null ? "" : errorMessage;
        }

        public boolean isSuccess() {
            return snapshot != null && !snapshot.getThreads().isEmpty();
        }

        public ThreadDumpSnapshot getSnapshot() {
            return snapshot;
        }

        public String getErrorMessage() {
            return errorMessage;
        }
    }

    private final JdkToolLocator toolLocator;

    public ThreadDumpCollector(JdkToolLocator toolLocator) {
        this.toolLocator = toolLocator;
    }

    public DumpCollectResult capture(JavaProcessInfo proc) {
        if (proc == null) {
            return new DumpCollectResult(null, "未指定目标 Java 进程");
        }
        String pidStr = String.valueOf(proc.getPid());
        String owner = proc.getOwnerUser();

        JdkToolLocator.ToolLocateResult jstackTool = toolLocator.locate("jstack", proc);
        String firstError = "";

        if (jstackTool.isFound()) {
            CommandResult res = CommandExecutor.executeAsUser(
                    owner, Arrays.asList(jstackTool.getExecutablePath(), "-l", pidStr), 15000L);
            if (res.isSuccess() && !res.getStdout().trim().isEmpty()) {
                ThreadDumpSnapshot snap = JStackParser.parse(
                        UUID.randomUUID().toString().substring(0, 8),
                        System.currentTimeMillis(),
                        proc.getPid(),
                        "jstack -l (" + jstackTool.getSourceNote() + ")",
                        false,
                        res.getStdout());
                if (!snap.getThreads().isEmpty()) {
                    return new DumpCollectResult(snap, "");
                }
            }
            firstError = "jstack 执行失败: " + res.getFailureReason();
        } else {
            firstError = "未找到 jstack（已探测 " + jstackTool.getSearchedDirs().size() + " 个目录）";
        }

        // 自动回退 jcmd Thread.print -l
        JdkToolLocator.ToolLocateResult jcmdTool = toolLocator.locate("jcmd", proc);
        if (jcmdTool.isFound()) {
            CommandResult res = CommandExecutor.executeAsUser(
                    owner, Arrays.asList(jcmdTool.getExecutablePath(), pidStr, "Thread.print", "-l"), 15000L);
            if (res.isSuccess() && !res.getStdout().trim().isEmpty()) {
                ThreadDumpSnapshot snap = JStackParser.parse(
                        UUID.randomUUID().toString().substring(0, 8),
                        System.currentTimeMillis(),
                        proc.getPid(),
                        "jcmd Thread.print (" + jcmdTool.getSourceNote() + ")",
                        false,
                        res.getStdout());
                if (!snap.getThreads().isEmpty()) {
                    return new DumpCollectResult(snap, "");
                }
            }
            firstError += "; jcmd 回退失败: " + res.getFailureReason();
        }

        return new DumpCollectResult(null, firstError);
    }

    /**
     * 从只读离线堆栈文件中加载一份或多份线程转储（供 view 只读降级模式使用）。
     */
    public List<ThreadDumpSnapshot> loadFromFiles(int targetPid, List<String> filePaths) throws IOException {
        List<ThreadDumpSnapshot> result = new ArrayList<ThreadDumpSnapshot>();
        if (filePaths == null || filePaths.isEmpty()) {
            return result;
        }
        for (int i = 0; i < filePaths.size(); i++) {
            String pathStr = filePaths.get(i).trim();
            if (pathStr.isEmpty()) {
                continue;
            }
            File f = new File(pathStr);
            if (!f.isFile() || !f.canRead()) {
                throw new IOException("无法读取堆栈文件: " + pathStr);
            }
            byte[] bytes = Files.readAllBytes(f.toPath());
            String content = new String(bytes, StandardCharsets.UTF_8);
            List<ThreadDumpSnapshot> parts = JStackParser.parseMultiSnapshots(
                    targetPid, "离线文件:" + f.getName(), f.lastModified(), content);
            result.addAll(parts);
        }
        return result;
    }
}
