package com.systool.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * JVM 级死锁详情模型。
 */
public class DeadlockInfo {

    private final int index;
    private final List<String> threadNames;
    private final List<String> lockAddresses;
    private final String rawBlock;

    public DeadlockInfo(int index, List<String> threadNames, List<String> lockAddresses, String rawBlock) {
        this.index = index;
        this.threadNames = threadNames == null
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(threadNames));
        this.lockAddresses = lockAddresses == null
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(lockAddresses));
        this.rawBlock = rawBlock == null ? "" : rawBlock;
    }

    public int getIndex() {
        return index;
    }

    public List<String> getThreadNames() {
        return threadNames;
    }

    public List<String> getLockAddresses() {
        return lockAddresses;
    }

    public String getRawBlock() {
        return rawBlock;
    }
}
