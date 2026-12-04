package com.systool.model;

/**
 * 热点方法统计模型。
 */
public class HotMethodItem {

    private final String methodSignature;
    private final int hitCount;
    private final double percentage;
    private final int threadCount;

    public HotMethodItem(String methodSignature, int hitCount, double percentage, int threadCount) {
        this.methodSignature = methodSignature == null ? "" : methodSignature;
        this.hitCount = hitCount;
        this.percentage = percentage;
        this.threadCount = threadCount;
    }

    public String getMethodSignature() {
        return methodSignature;
    }

    public int getHitCount() {
        return hitCount;
    }

    public double getPercentage() {
        return percentage;
    }

    public int getThreadCount() {
        return threadCount;
    }
}
