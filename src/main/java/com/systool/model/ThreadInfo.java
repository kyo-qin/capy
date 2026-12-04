package com.systool.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * JStack 单线程完整模型。
 */
public class ThreadInfo {

    public enum ThreadState {
        RUNNABLE("RUNNABLE"),
        BLOCKED("BLOCKED"),
        WAITING("WAITING"),
        TIMED_WAITING("TIMED_WAITING"),
        NEW("NEW"),
        TERMINATED("TERMINATED"),
        UNKNOWN("UNKNOWN");

        private final String displayName;

        ThreadState(String displayName) {
            this.displayName = displayName;
        }

        public String getDisplayName() {
            return displayName;
        }

        public static ThreadState fromText(String text) {
            if (text == null) {
                return UNKNOWN;
            }
            for (int i = 0; i < values().length; i++) {
                if (values()[i].name().equalsIgnoreCase(text.trim())) {
                    return values()[i];
                }
            }
            return UNKNOWN;
        }
    }

    private final String name;
    private final String threadNum;
    private final boolean daemon;
    private final int prio;
    private final int osPrio;
    private final double cpuMs;
    private final double elapsedSec;
    private final String tidHex;
    private final String nidHex;
    private final long nidDec;
    private final ThreadState state;
    private final String stateDetail;
    private final List<String> stackFrames;
    private final List<LockReference> lockReferences;

    public ThreadInfo(
            String name,
            String threadNum,
            boolean daemon,
            int prio,
            int osPrio,
            double cpuMs,
            double elapsedSec,
            String tidHex,
            String nidHex,
            long nidDec,
            ThreadState state,
            String stateDetail,
            List<String> stackFrames,
            List<LockReference> lockReferences) {
        this.name = name == null ? "" : name;
        this.threadNum = threadNum == null ? "" : threadNum;
        this.daemon = daemon;
        this.prio = prio;
        this.osPrio = osPrio;
        this.cpuMs = cpuMs;
        this.elapsedSec = elapsedSec;
        this.tidHex = tidHex == null ? "" : tidHex;
        this.nidHex = nidHex == null ? "" : nidHex;
        this.nidDec = nidDec;
        this.state = state == null ? ThreadState.UNKNOWN : state;
        this.stateDetail = stateDetail == null ? "" : stateDetail;
        this.stackFrames = stackFrames == null
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(stackFrames));
        this.lockReferences = lockReferences == null
                ? Collections.<LockReference>emptyList()
                : Collections.unmodifiableList(new ArrayList<LockReference>(lockReferences));
    }

    public String getName() {
        return name;
    }

    public String getThreadNum() {
        return threadNum;
    }

    public boolean isDaemon() {
        return daemon;
    }

    public int getPrio() {
        return prio;
    }

    public int getOsPrio() {
        return osPrio;
    }

    public double getCpuMs() {
        return cpuMs;
    }

    public double getElapsedSec() {
        return elapsedSec;
    }

    public String getTidHex() {
        return tidHex;
    }

    public String getNidHex() {
        return nidHex;
    }

    public long getNidDec() {
        return nidDec;
    }

    public ThreadState getState() {
        return state;
    }

    public String getStateDetail() {
        return stateDetail;
    }

    public List<String> getStackFrames() {
        return stackFrames;
    }

    public List<LockReference> getLockReferences() {
        return lockReferences;
    }

    public String getTopFrame() {
        return stackFrames.isEmpty() ? "(无堆栈帧)" : stackFrames.get(0);
    }

    /**
     * 用于在多次堆栈对比与 CPU 关联时生成稳定唯一键。
     */
    public String getIdentityKey() {
        if (!nidHex.isEmpty()) {
            return nidHex;
        }
        if (!tidHex.isEmpty()) {
            return tidHex;
        }
        return name;
    }
}
