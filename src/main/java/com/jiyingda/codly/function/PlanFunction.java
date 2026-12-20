package com.jiyingda.codly.function;

import com.alibaba.fastjson.JSON;
import com.jiyingda.codly.core.ConversationContext;
import com.jiyingda.codly.core.ToolResult;
import com.jiyingda.codly.data.Parameters;

final class PlanFunction implements FunctionCallApi {
    public String getName() { return "update_plan"; }
    public String getDescription() { return "记录或更新完整计划和已完成的步骤数。每行一个步骤，按顺序执行。"; }
    public Parameters getParameters() {
        return Parameters.create().addProperty("steps", "string", "完整步骤，每行一个")
                .addProperty("completed", "integer", "从头开始已完成的步骤数")
                .addRequired("steps").addRequired("completed");
    }
    public String execute(String args, ConversationContext context) { return executeResult(args, context).text(); }
    public ToolResult executeResult(String args, ConversationContext context) {
        var value = JSON.parseObject(args);
        if (!(value.get("completed") instanceof Integer count) || !(value.get("steps") instanceof String steps))
            return ToolResult.failure("需要 steps 字符串和 completed 整数");
        return context.progress().update(steps, count);
    }
}
