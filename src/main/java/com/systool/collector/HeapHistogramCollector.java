package com.systool.collector;

import com.systool.model.HeapClassItem;
import com.systool.model.HeapHistogramSnapshot;
import com.systool.model.JavaProcessInfo;
import com.systool.parser.HeapHistogramParser;
import com.systool.util.CommandExecutor;
import com.systool.util.CommandResult;
import com.systool.util.OsDetector;

import java.util.Arrays;
import java.util.Collections;

/**
 * 堆对象直方图采集器（纯手动触发，绝不带 :live，避免触发 Full GC）。
 */
public class HeapHistogramCollector {

    private final JdkToolLocator toolLocator;

    public HeapHistogramCollector(JdkToolLocator toolLocator) {
        this.toolLocator = toolLocator;
    }

    public HeapHistogramSnapshot capture(JavaProcessInfo proc) {
        if (proc == null) {
            return new HeapHistogramSnapshot(
                    System.currentTimeMillis(), 0, "无目标进程", 0L, 0L,
                    Collections.<HeapClassItem>emptyList(), "请先选择目标 Java 进程");
        }
        if (OsDetector.isReadOnlyFor(proc.getOwnerUser())) {
            return new HeapHistogramSnapshot(
                    System.currentTimeMillis(), proc.getPid(), "受限跳过", 0L, 0L,
                    Collections.<HeapClassItem>emptyList(),
                    "当前处于 view 只读降级模式，无权执行堆直方图 Attach。可由属主执行: jcmd "
                            + proc.getPid() + " GC.class_histogram");
        }

        String pidStr = String.valueOf(proc.getPid());
        String owner = proc.getOwnerUser();
        String firstErr = "";

        // 优先 jcmd GC.class_histogram -all（不触发 Full GC）
        JdkToolLocator.ToolLocateResult jcmd = toolLocator.locate("jcmd", proc);
        if (jcmd.isFound()) {
            CommandResult res = CommandExecutor.executeAsUser(
                    owner, Arrays.asList(jcmd.getExecutablePath(), pidStr, "GC.class_histogram", "-all"), 20000L);
            if (res.isSuccess() && !res.getStdout().trim().isEmpty()) {
                return HeapHistogramParser.parse(
                        System.currentTimeMillis(), proc.getPid(),
                        "jcmd GC.class_histogram -all (" + jcmd.getSourceNote() + ")",
                        res.getStdout(), 300);
            }
            firstErr = "jcmd 失败: " + res.getFailureReason();
        } else {
            firstErr = "未找到 jcmd";
        }

        // 回退 jmap -histo <pid>（严禁添加 :live）
        JdkToolLocator.ToolLocateResult jmap = toolLocator.locate("jmap", proc);
        if (jmap.isFound()) {
            CommandResult res = CommandExecutor.executeAsUser(
                    owner, Arrays.asList(jmap.getExecutablePath(), "-histo", pidStr), 20000L);
            if (res.isSuccess() && !res.getStdout().trim().isEmpty()) {
                return HeapHistogramParser.parse(
                        System.currentTimeMillis(), proc.getPid(),
                        "jmap -histo (" + jmap.getSourceNote() + ")",
                        res.getStdout(), 300);
            }
            firstErr += "；jmap 失败: " + res.getFailureReason();
        } else {
            firstErr += "；未找到 jmap";
        }

        return new HeapHistogramSnapshot(
                System.currentTimeMillis(), proc.getPid(), "采集失败", 0L, 0L,
                Collections.<HeapClassItem>emptyList(), firstErr);
    }
}
