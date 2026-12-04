package com.systool.ai;

/**
 * OpenAI Function Calling 单次工具调用描述不可变 DTO。
 */
public final class AiToolCall {

    private final String id;
    private final String name;
    private final String argumentsJson;

    public AiToolCall(String id, String name, String argumentsJson) {
        this.id = id == null ? "" : id;
        this.name = name == null ? "" : name;
        this.argumentsJson = argumentsJson == null ? "{}" : argumentsJson;
    }

    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getArgumentsJson() {
        return argumentsJson;
    }
}
