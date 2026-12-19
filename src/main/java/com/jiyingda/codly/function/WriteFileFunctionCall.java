/**
 * @(#)WriteFileFunctionCall.java, 4 月 4, 2026.
 * <p>
 * Copyright 2026 chapaof.com. All rights reserved.
 * chapaof.COM PROPRIETARY/CONFIDENTIAL. Use is subject to license terms.
 */
package com.jiyingda.codly.function;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.TypeReference;
import com.jiyingda.codly.core.ConversationContext;
import com.jiyingda.codly.core.ToolResult;
import com.jiyingda.codly.data.Parameters;

import java.util.Objects;
import java.util.Map;

/**
 * 写入文件函数实现
 */
@SuppressWarnings("unused")
public class WriteFileFunctionCall implements FunctionCallApi {

    private static final Parameters PARAMETERS = Parameters.create()
            .addProperty("filePath", "string", "启动目录内文件路径，支持相对路径或绝对路径")
            .addProperty("content", "string", "要写入的文本内容")
            .addProperty("append", "boolean", "是否追加写入，默认 false")
            .addRequired("filePath")
            .addRequired("content");

    @Override
    public String getName() {
        return "write_file";
    }

    @Override
    public String getDescription() {
        return "用来写入指定的文件内容";
    }

    @Override
    public Parameters getParameters() {
        return PARAMETERS;
    }

    @Override
    public boolean requiresConfirmation() {
        return true;
    }

    @Override
    public String confirmationSummary(String argsJson) {
        try {
            Map<String, Object> args = JSON.parseObject(argsJson, new TypeReference<>() {});
            String filePath = args == null ? null : asString(args.get("filePath"));
            boolean append = args != null && asBoolean(args.get("append"));
            String action = append ? "追加写入" : "写入";
            return action + "文件: " + Objects.requireNonNullElse(filePath, argsJson);
        } catch (Exception e) {
            return "写入文件: " + argsJson;
        }
    }

    @Override
    public String execute(String argsJson, ConversationContext ctx) {
        return executeResult(argsJson, ctx).text();
    }

    @Override
    public ToolResult executeResult(String argsJson, ConversationContext ctx) {
        try {
            var args = JSON.parseObject(argsJson);
            if (args == null) return ToolResult.failure("参数解析失败");
            var file = new WorkspaceFile(ctx, args.getString("filePath"));
            return file.write(args.getString("content"), args.getBooleanValue("append"));
        } catch (java.io.IOException | RuntimeException e) {
            return ToolResult.failure("执行 " + getName() + " 失败：" + e.getMessage());
        }
    }
    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static boolean asBoolean(Object value) {
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        return value != null && "true".equalsIgnoreCase(String.valueOf(value));
    }
}
