/**
 * @(#)EditFileFunctionCall.java, 4 月 7, 2026.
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

import java.util.Map;
import java.util.Objects;

/**
 * 局部编辑文件函数实现
 * 通过 oldText/newText 替换方式对文件进行局部修改，避免重写整个文件
 */
@SuppressWarnings("unused")
public class EditFileFunctionCall implements FunctionCallApi {

    private static final Parameters PARAMETERS = Parameters.create()
            .addProperty("filePath", "string", "启动目录内文件路径，支持相对路径或绝对路径")
            .addProperty("oldText", "string", "要替换的原始文本（必须在文件中唯一存在）")
            .addProperty("newText", "string", "替换后的新文本")
            .addRequired("filePath")
            .addRequired("oldText")
            .addRequired("newText");

    @Override
    public String getName() {
        return "edit_file";
    }

    @Override
    public String getDescription() {
        return "对文件进行局部编辑，将文件中唯一出现的 oldText 替换为 newText，避免重写整个文件";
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
            Map<String, String> args = JSON.parseObject(argsJson, new TypeReference<>() {});
            String filePath = args == null ? null : args.get("filePath");
            return "编辑文件: " + Objects.requireNonNullElse(filePath, argsJson);
        } catch (Exception e) {
            return "编辑文件: " + argsJson;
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
            return file.edit(args.getString("oldText"), args.getString("newText"));
        } catch (java.io.IOException | RuntimeException e) {
            return ToolResult.failure("执行 " + getName() + " 失败：" + e.getMessage());
        }
    }
}
