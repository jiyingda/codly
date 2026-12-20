package com.jiyingda.codly.llm;

import com.alibaba.fastjson.JSONObject;
import com.jiyingda.codly.core.TurnLimitException;
import com.jiyingda.codly.data.ToolCall;
import java.util.List;
import java.util.concurrent.TimeUnit;

final class ExecutionBudget {
    private final int requests, tools, tokens, repeats;
    private final long deadline;
    private long consumed;
    private boolean unknown;
    private int usedRequests, usedTools, repeated;
    private String last;

    ExecutionBudget(JSONObject options) {
        requests = option(options, "maxRequests", 50);
        tools = option(options, "maxToolCalls", 150);
        tokens = options.getIntValue("maxTokens");
        repeats = option(options, "maxRepeatedBatches", 5);
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(option(options, "maxTurnSeconds", 1800));
    }

    private static int option(JSONObject options, String key, int fallback) {
        return options.get(key) == null ? fallback : options.getIntValue(key);
    }

    long remaining() {
        long nanos = deadline - System.nanoTime();
        if (nanos <= 0) throw limit("耗时");
        return nanos;
    }

    String describe() {
        return "请求 " + usedRequests + "/" + requests + " · 工具 " + usedTools + "/" + tools
                + " · Token " + (unknown ? "未知" : consumed) + (tokens > 0 ? "/" + tokens : "");
    }

    void account(int total) {
        if (total <= 0) unknown = true;
        else consumed += total;
    }

    void request() {
        remaining();
        if (++usedRequests > requests) throw limit("模型请求次数");
    }

    void batch(List<ToolCall> calls) {
        remaining();
        if (tokens > 0 && unknown) throw new TurnLimitException("模型未返回用量，无法核实 Token 预算，已暂停工具调用");
        if (tokens > 0 && consumed >= tokens) throw limit("Token");
        if (usedTools + calls.size() > tools) throw limit("工具调用次数");
        String key = calls.stream().map(c -> c.getFunction().getName() + "\n" + c.getFunction().getArguments())
                .collect(java.util.stream.Collectors.joining("\u0000"));
        repeated = key.equals(last) ? repeated + 1 : 1;
        last = key;
        if (repeated > repeats) throw limit("连续重复工具请求");
    }

    void tool() { remaining(); usedTools++; }

    private TurnLimitException limit(String reason) {
        return new TurnLimitException("已达到本轮" + reason + "上限，已执行 " + usedTools + " 次工具调用，可调整要求后继续");
    }
}
