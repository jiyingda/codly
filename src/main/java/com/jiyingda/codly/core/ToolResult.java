package com.jiyingda.codly.core;

/** 状态供客户端使用，正文原样返回给模型。 */
public record ToolResult(ToolEvent.State state, String text) {
    public static ToolResult success(String text) {
        return new ToolResult(ToolEvent.State.RETURNED, text);
    }

    public static ToolResult failure(String text) {
        return new ToolResult(ToolEvent.State.FAILED, text);
    }
}
