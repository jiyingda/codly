/**
 * @(#)ReadFileFunction.java, 4 月 2, 2026.
 * <p>
 * Copyright 2026 chapaof.com. All rights reserved.
 * chapaof.COM PROPRIETARY/CONFIDENTIAL. Use is subject to license terms.
 */
package com.jiyingda.codly.function;

import com.alibaba.fastjson.JSON;
import com.jiyingda.codly.core.ConversationContext;
import com.jiyingda.codly.core.ToolResult;
import com.jiyingda.codly.data.Parameters;


/**
 * 读取文件函数实现
 */
@SuppressWarnings("unused")
public class ReadFileFunctionCall implements FunctionCallApi {

    private static final Parameters PARAMETERS = Parameters.create()
            .addProperty("filePath", "string", "启动目录内文件路径，支持相对路径或绝对路径")
            .addRequired("filePath");

    @Override
    public String getName() {
        return "read_file";
    }

    @Override
    public String getDescription() {
        return "用来读取指定的文件内容";
    }

    @Override
    public Parameters getParameters() {
        return PARAMETERS;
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
            return file.read();
        } catch (java.io.IOException | RuntimeException e) {
            return ToolResult.failure("执行 " + getName() + " 失败：" + e.getMessage());
        }
    }
}
