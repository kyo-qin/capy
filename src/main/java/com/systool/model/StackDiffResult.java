package com.systool.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 多次堆栈对比汇总模型。
 */
public class StackDiffResult {

    private final List<ThreadDumpSnapshot> snapshots;
    private final List<ThreadDiffItem> items;
    private final List<HotMethodItem> hotMethods;
    private final int stuckRunnableCount;
    private final int stuckBlockedCount;
    private final int stateChangedCount;
    private final int newThreadCount;
    private final int exitedThreadCount;
    private final List<String> suggestions;

    public StackDiffResult(
            List<ThreadDumpSnapshot> snapshots,
            List<ThreadDiffItem> items,
            List<HotMethodItem> hotMethods,
            int stuckRunnableCount,
            int stuckBlockedCount,
            int stateChangedCount,
            int newThreadCount,
            int exitedThreadCount,
            List<String> suggestions) {
        this.snapshots = snapshots == null
                ? Collections.<ThreadDumpSnapshot>emptyList()
                : Collections.unmodifiableList(new ArrayList<ThreadDumpSnapshot>(snapshots));
        this.items = items == null
                ? Collections.<ThreadDiffItem>emptyList()
                : Collections.unmodifiableList(new ArrayList<ThreadDiffItem>(items));
        this.hotMethods = hotMethods == null
                ? Collections.<HotMethodItem>emptyList()
                : Collections.unmodifiableList(new ArrayList<HotMethodItem>(hotMethods));
        this.stuckRunnableCount = stuckRunnableCount;
        this.stuckBlockedCount = stuckBlockedCount;
        this.stateChangedCount = stateChangedCount;
        this.newThreadCount = newThreadCount;
        this.exitedThreadCount = exitedThreadCount;
        this.suggestions = suggestions == null
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(suggestions));
    }

    public List<ThreadDumpSnapshot> getSnapshots() {
        return snapshots;
    }

    public List<ThreadDiffItem> getItems() {
        return items;
    }

    public List<HotMethodItem> getHotMethods() {
        return hotMethods;
    }

    public int getStuckRunnableCount() {
        return stuckRunnableCount;
    }

    public int getStuckBlockedCount() {
        return stuckBlockedCount;
    }

    public int getStateChangedCount() {
        return stateChangedCount;
    }

    public int getNewThreadCount() {
        return newThreadCount;
    }

    public int getExitedThreadCount() {
        return exitedThreadCount;
    }

    public List<String> getSuggestions() {
        return suggestions;
    }
}
