package com.systool.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 多次堆栈对比中的单线程变化详情模型。
 */
public class ThreadDiffItem {

    public enum ChangeCategory {
        STUCK_BLOCKED("持续阻塞"),
        STUCK_RUNNABLE("同栈疑似卡死"),
        STATE_CHANGED("状态迁移"),
        NEW_THREAD("新增线程"),
        EXITED_THREAD("已退出线程"),
        STABLE("稳定");

        private final String label;

        ChangeCategory(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }
    }

    private final String identityKey;
    private final String threadName;
    private final ChangeCategory category;
    private final String stateSequence;
    private final List<ThreadInfo> frameSnapshots;
    private final String summary;

    public ThreadDiffItem(
            String identityKey,
            String threadName,
            ChangeCategory category,
            String stateSequence,
            List<ThreadInfo> frameSnapshots,
            String summary) {
        this.identityKey = identityKey == null ? "" : identityKey;
        this.threadName = threadName == null ? "" : threadName;
        this.category = category == null ? ChangeCategory.STABLE : category;
        this.stateSequence = stateSequence == null ? "" : stateSequence;
        this.frameSnapshots = frameSnapshots == null
                ? Collections.<ThreadInfo>emptyList()
                : Collections.unmodifiableList(new ArrayList<ThreadInfo>(frameSnapshots));
        this.summary = summary == null ? "" : summary;
    }

    public String getIdentityKey() {
        return identityKey;
    }

    public String getThreadName() {
        return threadName;
    }

    public ChangeCategory getCategory() {
        return category;
    }

    public String getStateSequence() {
        return stateSequence;
    }

    public List<ThreadInfo> getFrameSnapshots() {
        return frameSnapshots;
    }

    public String getSummary() {
        return summary;
    }

    public ThreadInfo getLatestFrame() {
        for (int i = frameSnapshots.size() - 1; i >= 0; i--) {
            if (frameSnapshots.get(i) != null) {
                return frameSnapshots.get(i);
            }
        }
        return null;
    }
}
