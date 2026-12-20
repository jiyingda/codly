package com.jiyingda.codly.llm;

import com.alibaba.fastjson.JSON;
import com.jiyingda.codly.data.StreamResponse;
import com.jiyingda.codly.data.ToolCall;
import java.util.HashSet;
import java.util.List;

/** 每次请求独立使用。结束标记、整批调用和参数全部校验后才允许执行。 */
final class StreamParser {
    private boolean done;
    private String finish;

    StreamResponse accept(String data) {
        if ("[DONE]".equals(data)) {
            done = true;
            return null;
        }
        try {
            var value = JSON.parseObject(data);
            if (value == null || value.get("error") != null) throw invalid("服务返回错误");
            var choices = value.getJSONArray("choices");
            if (choices != null && !choices.isEmpty()) {
                if (finish != null || choices.size() != 1) throw invalid("响应分支异常");
                finish = choices.getJSONObject(0).getString("finish_reason");
                if (finish != null && !"stop".equals(finish) && !"tool_calls".equals(finish)) {
                    throw invalid("length".equals(finish) ? "输出达到长度限制" : "响应异常终止");
                }
            }
            return value.toJavaObject(StreamResponse.class);
        } catch (IllegalStateException e) { throw e; }
        catch (RuntimeException e) { throw invalid("响应格式错误"); }
    }

    boolean done() { return done; }

    void validate(StringBuilder content, List<ToolCall> tools) {
        if (!done) throw invalid("连接提前结束");
        if (tools.isEmpty() && content.toString().isBlank()) throw invalid("未收到有效回答");
        if (("tool_calls".equals(finish) && tools.isEmpty()) || ("stop".equals(finish) && !tools.isEmpty()))
            throw invalid("结束原因与工具调用不一致");
        var ids = new HashSet<String>();
        for (var tool : tools) {
            var fn = tool.getFunction();
            if (tool.getId() == null || tool.getId().isBlank() || !ids.add(tool.getId())
                    || fn == null || fn.getName() == null || fn.getName().isBlank()
                    || (tool.getType() != null && !"function".equals(tool.getType()))) throw invalid("工具调用不完整或重复");
            String args = fn.getArguments();
            if (args == null || !args.strip().startsWith("{") || !com.alibaba.fastjson2.JSON.isValidObject(args)) throw invalid("工具参数不是完整 JSON 对象");
            var data = JSON.parseObject(args);
            var required = switch (fn.getName()) {
                case "edit_file" -> List.of("filePath", "oldText", "newText");
                case "write_file" -> List.of("filePath", "content");
                case "Bash" -> List.of("command");
                default -> List.<String>of();
            };
            for (String key : required) {
                if (!(data.get(key) instanceof String text)) throw invalid("写入或命令参数缺失");
                if (("filePath".equals(key) || "command".equals(key)) && text.isBlank()) throw invalid("路径或命令为空");
                if ("oldText".equals(key) && text.isEmpty()) throw invalid("替换目标为空");
            }
            if ("write_file".equals(fn.getName()) && data.containsKey("append") && !(data.get("append") instanceof Boolean))
                throw invalid("追加参数类型错误");
        }
    }

    static IllegalStateException invalid(String reason) {
        return new IllegalStateException("模型响应无效：" + reason + "，本次响应中的工具未执行");
    }
}
