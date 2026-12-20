package com.jiyingda.codly.llm;

import com.jiyingda.codly.core.ConversationContext;
import com.jiyingda.codly.core.ToolEvent;
import com.jiyingda.codly.core.ToolResult;
import com.jiyingda.codly.core.TurnLimitException;
import com.jiyingda.codly.data.Message;
import com.jiyingda.codly.data.ToolCall;
import com.jiyingda.codly.function.FunctionManager;
import com.jiyingda.codly.function.ReadFileFunctionCall;
import com.jiyingda.codly.function.SearchFileFunctionCall;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ForkJoinPool;
import java.util.function.Consumer;

/** 只并行相邻、本地且无需审批的读取。事件和工具回复按请求顺序提交。 */
final class ToolExecutor {
    private static final ForkJoinPool READS = new ForkJoinPool(4);
    private final FunctionManager functions;
    private final ConversationContext context;
    private final ExecutionBudget budget;
    private record Version(Object key, long size, java.nio.file.attribute.FileTime modified) {}
    private record Cached(Version version, ToolResult result) {}
    private final java.util.concurrent.ConcurrentMap<String, Cached> cache = new java.util.concurrent.ConcurrentHashMap<>();
    private String failedKey;
    private int failures;

    ToolExecutor(FunctionManager functions, ConversationContext context, ExecutionBudget budget) {
        this.functions = functions;
        this.context = context;
        this.budget = budget;
    }

    private boolean readOnly(ToolCall call) {
        var tool = functions.getFunction(call.getFunction().getName());
        return (tool instanceof ReadFileFunctionCall || tool instanceof SearchFileFunctionCall)
                && !tool.requiresConfirmation();
    }

    // 缓存仅限本轮只读工具，不给编辑、审批及版本校验提供旧正文。
    private Version version(String args) {
        try {
            var root = context.getStartupPath();
            var path = root.resolve(com.alibaba.fastjson.JSON.parseObject(args).getString("filePath").trim()).normalize();
            if (!path.startsWith(root) || !path.equals(path.toRealPath())) return null;
            var attrs = java.nio.file.Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes.class,
                    java.nio.file.LinkOption.NOFOLLOW_LINKS);
            return attrs.isRegularFile() && attrs.fileKey() != null
                    ? new Version(attrs.fileKey(), attrs.size(), attrs.lastModifiedTime()) : null;
        } catch (java.io.IOException | RuntimeException ignored) { return null; }
    }

    private ToolResult invoke(ToolCall call) {
        if (context.cancellation().isCancelled()) return new ToolResult(ToolEvent.State.CANCELLED, "已取消");
        if (context.progress().pending()) return new ToolResult(ToolEvent.State.CANCELLED, "用户追加了要求，请重新评估");
        var fn = call.getFunction();
        try {
            String args = fn.getArguments();
            boolean file = "read_file".equals(fn.getName());
            Version version = file ? version(args) : null;
            if (!readOnly(call)) cache.clear();
            Cached cached = version == null ? null : cache.get(args);
            if (cached != null && cached.version().equals(version)) return cached.result();
            var result = functions.executeResult(fn.getName(), args, context);
            if (version != null && cache.size() < 32 && result.state() == ToolEvent.State.RETURNED
                    && version.equals(version(args))) cache.put(args, new Cached(version, result));
            return result;
        } catch (RuntimeException error) {
            return ToolResult.failure("工具执行异常：" + error.getClass().getSimpleName());
        }
    }

    void execute(List<ToolCall> calls, List<Message> messages, Consumer<String> output) {
        for (int i = 0; i < calls.size();) {
            if (context.cancellation().isCancelled() || context.shouldQuit()) return;
            int end = i + 1;
            boolean read = readOnly(calls.get(i));
            while (read && end < calls.size() && end < i + 4 && readOnly(calls.get(end))) end++;
            var reads = new HashMap<String, CompletableFuture<ToolResult>>();
            for (int j = i; j < end; j++) {
                ToolCall call = calls.get(j);
                budget.tool();
                String name = call.getFunction().getName();
                String args = call.getFunction().getArguments();
                context.emitTool(new ToolEvent(call.getId(), name, args, null, ToolEvent.State.REQUESTED));
                if (read) reads.computeIfAbsent(name + args, key -> CompletableFuture.supplyAsync(() -> invoke(call), READS));
            }
            for (; i < end; i++) {
                ToolCall call = calls.get(i);
                String name = call.getFunction().getName();
                String args = call.getFunction().getArguments();
                var result = read ? reads.get(name + args).join() : invoke(call);
                var state = context.cancellation().isCancelled() ? ToolEvent.State.CANCELLED : result.state();
                var event = new ToolEvent(call.getId(), name, args, result.text(), state);
                context.emitTool(event);
                context.progress().tool(event, read && !event.failed() ? args : result.text());
                if (output != null && !context.hasToolEvents()) output.accept("\n[" + name + " 结果：" + result.text() + "]\n");
                messages.add(Message.fromTool(call.getId(), event.failed() ? "[" + state + "] " + result.text() : result.text()));
                String key = name + args;
                failures = !event.failed() || state == ToolEvent.State.CANCELLED ? 0 : key.equals(failedKey) ? failures + 1 : 1;
                failedKey = key;
                if (failures >= 3 && i + 1 == end) throw new TurnLimitException("相同工具连续失败 3 次，已暂停。请调整参数或换用其他方法。");
            }
        }
    }
}
