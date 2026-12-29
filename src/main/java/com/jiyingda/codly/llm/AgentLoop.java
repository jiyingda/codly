package com.jiyingda.codly.llm;

import com.alibaba.fastjson.JSON;
import com.jiyingda.codly.core.ConversationContext;
import com.jiyingda.codly.core.CancellationToken;
import com.jiyingda.codly.core.TraceEvent;
import com.jiyingda.codly.data.FunctionCall;
import com.jiyingda.codly.data.Message;
import com.jiyingda.codly.data.StreamChoice;
import com.jiyingda.codly.data.StreamDelta;
import com.jiyingda.codly.data.StreamResponse;
import com.jiyingda.codly.data.ToolCall;
import okhttp3.Call;
import okhttp3.Response;
import okhttp3.ResponseBody;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** 一轮用户请求的执行循环。工具前的模型文字只进入本轮请求和轨迹。 */
final class AgentLoop {
    private final AbstractLlmClient client;

    AgentLoop(AbstractLlmClient client) { this.client = client; }

    String run(ConversationContext ctx, List<Message> messages, Consumer<String> onToken) {
        messages = new ArrayList<>(messages);
        ExecutionBudget limits = new ExecutionBudget(ctx.executionOptions());
        ToolExecutor executor = new ToolExecutor(client.functionManager, ctx, limits);
        String model = client.getModel();
        int depth = 0;
        var progress = ctx.progress();
        int last = messages.size() - 1;
        if (last > 0 && "user".equals(messages.get(last).getRole())) {
            messages.set(last, Message.fromUser(progress.instructions() + "\n本轮用户输入\n" + messages.get(last).getContent()));
        }
        int[] cumulativeUsage = new int[3];
        Integer cumulativeHits = 0;

        CancellationToken cancellation = ctx.cancellation();
        while (true) {
            if (ctx.shouldQuit() || cancellation.isCancelled()) {
                break;
            }
            limits.request();
            if (!progress.planning()) client.functionManager.prepareMcp(ctx);
            String extra = progress.take();
            if (!extra.isEmpty()) {
                messages.add(Message.fromUser(extra));
                ctx.emitTrace(TraceEvent.of(TraceEvent.newId(), TraceEvent.Kind.INPUT, TraceEvent.Phase.COMPLETE, "追加要求已生效", extra));
            }
            progress.budget(limits.describe());
            if (cancellation.isCancelled()) break;
            String jsonBody = RequestContext.fit(client, messages, ctx);
            if(cancellation.isCancelled())break;
            String requestId = TraceEvent.newId();
            long started = System.nanoTime();
            String thinkingId = TraceEvent.newId();
            boolean[] thinkingStarted = {false};
            ctx.emitTrace(TraceEvent.of(requestId, TraceEvent.Kind.MODEL_REQUEST, TraceEvent.Phase.START,
                    "模型请求 " + (depth + 1) + " · " + model, AbstractLlmClient.requestDetails(messages, jsonBody)));
            client.logger.info("模型请求 id={} model={} chars={}", requestId, model, jsonBody.length());

            StringBuilder fullContent = new StringBuilder();
            StringBuilder reasoningContent = new StringBuilder();
            Map<Integer, StringBuilder> toolCallArgsBuffer = new HashMap<>();
            List<ToolCall> finalToolCalls = new ArrayList<>();
            Integer cacheHits = null;
            int[] usageInfo = new int[3]; // [prompt_tokens, completion_tokens, total_tokens]
            boolean reasoningOpen = false;
            boolean contentRecorded = false;

            StreamParser parser = new StreamParser();
            Call call = client.httpClient.newCall(client.newRequest(jsonBody));
            call.timeout().deadline(limits.remaining(), java.util.concurrent.TimeUnit.NANOSECONDS);
            Runnable cancelRequest = call::cancel;
            cancellation.register(cancelRequest);
            try (Response response = call.execute()) {
                if (!response.isSuccessful()) {
                    String error = client.safeErrorBody(response);
                    ctx.emitTrace(TraceEvent.of(requestId, TraceEvent.Kind.MODEL_REQUEST, TraceEvent.Phase.APPEND, "模型请求 " + (depth + 1), "\nHTTP " + response.code() + "\n" + error));
                    client.logger.error("模型请求失败 HTTP {}", response.code());
                    throw new IllegalStateException("模型请求失败，HTTP " + response.code());
                }

                ResponseBody body = response.body();
                if (body == null) {
                    throw new IllegalStateException("模型响应为空");
                }

                try (BufferedReader reader = new BufferedReader(new InputStreamReader(body.byteStream(), java.nio.charset.StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (cancellation.isCancelled()) break;
                        if (line.startsWith("event:") && line.substring(6).strip().equals("error"))
                            throw StreamParser.invalid("服务返回错误");
                        if (!line.startsWith("data:")) continue;
                        StreamResponse streamResponse = parser.accept(line.substring(5).strip());
                        if (parser.done()) break;
                        if (streamResponse == null) {
                            continue;
                        }
                        // 捕获 usage（通常在最后一个 chunk）
                        if (streamResponse.getUsage() != null) {
                            cacheHits = streamResponse.getUsage().cachedTokens();
                            usageInfo[0] = streamResponse.getUsage().getPrompt_tokens();
                            usageInfo[1] = streamResponse.getUsage().getCompletion_tokens();
                            usageInfo[2] = streamResponse.getUsage().getTotal_tokens();
                        }
                        if (streamResponse.getChoices() == null || streamResponse.getChoices().length == 0) {
                            continue;
                        }
                        StreamChoice choice = streamResponse.getChoices()[0];
                        if (choice == null || choice.getDelta() == null) {
                            continue;
                        }
                        StreamDelta delta = choice.getDelta();

                        // 处理 tool_calls — 累积 arguments
                        if (delta.getTool_calls() != null && !delta.getTool_calls().isEmpty()) {
                            for (ToolCall tc : delta.getTool_calls()) {
                                int index = tc.getIndex() != null ? tc.getIndex() : 0;
                                if (index < 0 || index >= 256 || tc.getFunction() == null)
                                    throw StreamParser.invalid("工具索引或函数异常");
                                while (finalToolCalls.size() <= index) {
                                    finalToolCalls.add(new ToolCall());
                                }
                                ToolCall existing = finalToolCalls.get(index);

                                if (existing.getId() != null && tc.getId() != null && !existing.getId().equals(tc.getId()))
                                    throw StreamParser.invalid("工具 ID 冲突");
                                if (tc.getId() != null && existing.getId() == null) {
                                    existing.setId(tc.getId());
                                }
                                if (tc.getType() != null && existing.getType() == null) {
                                    existing.setType(tc.getType());
                                }
                                if (existing.getFunction() == null) {
                                    existing.setFunction(new FunctionCall());
                                }
                                if (tc.getFunction().getName() != null && existing.getFunction().getName() != null
                                        && !tc.getFunction().getName().equals(existing.getFunction().getName()))
                                    throw StreamParser.invalid("工具名称冲突");
                                if (tc.getFunction().getName() != null && existing.getFunction().getName() == null) {
                                    existing.getFunction().setName(tc.getFunction().getName());
                                }
                                if (tc.getFunction().getArguments() != null) {
                                    toolCallArgsBuffer
                                        .computeIfAbsent(index, k -> new StringBuilder())
                                        .append(tc.getFunction().getArguments());
                                }
                            }
                        }

                        // 处理思考过程（thinking 模式），以哨兵告知调用方进入/退出灰色输出
                        String reasoning = delta.getReasoning_content();
                        if (reasoning != null && !reasoning.isEmpty()) {
                            ctx.emitTrace(TraceEvent.of(thinkingId, TraceEvent.Kind.THINKING,
                                    thinkingStarted[0] ? TraceEvent.Phase.APPEND : TraceEvent.Phase.START, "思考过程", reasoning));
                            thinkingStarted[0] = true;
                            reasoningContent.append(reasoning);
                            if (onToken != null) {
                                if (!reasoningOpen) {
                                    onToken.accept(AbstractLlmClient.REASONING_START);
                                    reasoningOpen = true;
                                }
                                onToken.accept(reasoning);
                            }
                        }

                        // 处理普通文本内容
                        String content = delta.getContent();
                        if (content != null && !content.isEmpty()) {
                            if (reasoningOpen && onToken != null) {
                                onToken.accept(AbstractLlmClient.REASONING_END);
                                reasoningOpen = false;
                            }
                            if (onToken != null) {
                                onToken.accept(content);
                            }
                            fullContent.append(content);
                        }
                    }
                }

                if (reasoningOpen && onToken != null) {
                    onToken.accept(AbstractLlmClient.REASONING_END);
                }

                // 将累积的 arguments 写回 finalToolCalls
                for (Map.Entry<Integer, StringBuilder> entry : toolCallArgsBuffer.entrySet()) {
                    if (finalToolCalls.size() > entry.getKey()) {
                        ToolCall tc = finalToolCalls.get(entry.getKey());
                        if (tc.getFunction() != null) {
                            tc.getFunction().setArguments(entry.getValue().toString());
                        }
                    }
                }
                if (cancellation.isCancelled()) {
                    ctx.emitTrace(TraceEvent.of(requestId, TraceEvent.Kind.MODEL_REQUEST, TraceEvent.Phase.CANCELLED, "模型请求已取消", ""));
                    if (thinkingStarted[0]) ctx.emitTrace(TraceEvent.of(thinkingId, TraceEvent.Kind.THINKING, TraceEvent.Phase.CANCELLED, "思考过程", ""));
                    return "";
                }
                parser.validate(fullContent, finalToolCalls);
                client.logger.info("模型响应 id={} model={} purpose=主任务 tools={} tokens={} ms={}", requestId, model,
                        finalToolCalls.size(), usageInfo[2] > 0 ? usageInfo[2] : "unknown", (System.nanoTime() - started) / 1000000);
                if (thinkingStarted[0]) ctx.emitTrace(TraceEvent.of(thinkingId, TraceEvent.Kind.THINKING,
                        cancellation.isCancelled() ? TraceEvent.Phase.CANCELLED : TraceEvent.Phase.COMPLETE, "思考过程", ""));
                ctx.emitTrace(TraceEvent.of(requestId, TraceEvent.Kind.MODEL_REQUEST,
                        cancellation.isCancelled() ? TraceEvent.Phase.CANCELLED : TraceEvent.Phase.COMPLETE,
                        "模型请求 " + (depth + 1) + " · " + model, "\nHTTP " + response.code()));
                Map<String, Object> resultDetails = new java.util.LinkedHashMap<>();
                resultDetails.put("content", fullContent.toString());
                resultDetails.put("tool_calls", finalToolCalls);
                var usage = new java.util.LinkedHashMap<String, Integer>();
                usage.put("prompt_tokens", usageInfo[0]);
                usage.put("completion_tokens", usageInfo[1]);
                usage.put("total_tokens", usageInfo[2]);
                if (cacheHits != null) {
                    usage.put("prompt_cache_hit_tokens", cacheHits);
                    usage.put("prompt_cache_miss_tokens", usageInfo[0] - cacheHits);
                }
                resultDetails.put("usage", usage);
                ctx.emitTrace(TraceEvent.of(TraceEvent.newId(), TraceEvent.Kind.MODEL_RESPONSE,
                        cancellation.isCancelled() ? TraceEvent.Phase.CANCELLED : TraceEvent.Phase.COMPLETE,
                        "模型响应 " + (depth + 1), JSON.toJSONString(resultDetails, true)));

                limits.account(usageInfo[2]);
                progress.budget(limits.describe());
                contentRecorded = true;
                if (cacheHits == null || usageInfo[2] <= 0) cumulativeHits = null;
                else if (cumulativeHits != null) cumulativeHits += cacheHits;
                if (usageInfo[2] > 0) {
                    for (int i = 0; i < 3; i++) cumulativeUsage[i] += usageInfo[i];
                    if (onToken != null) onToken.accept(AbstractLlmClient.USAGE_PREFIX + cumulativeUsage[0] + ":" + cumulativeUsage[1] + ":" + cumulativeUsage[2]
                            + (cumulativeHits == null ? "" : ":" + cumulativeHits));
                }
                // 执行所有 tool_calls，收集结果后继续循环
                if (!finalToolCalls.isEmpty()) {
                    // 先将 assistant 的 tool_calls 回复加入消息列表
                    Message assistantMsg = new Message();
                    assistantMsg.setRole("assistant");
                    assistantMsg.setContent(fullContent.toString());
                    assistantMsg.setTool_calls(finalToolCalls);
                    if (client.replayReasoningContent() && !reasoningContent.isEmpty()) {
                        assistantMsg.setReasoning_content(reasoningContent.toString());
                    }
                    messages.add(assistantMsg);

                    limits.batch(finalToolCalls);
                    executor.execute(finalToolCalls, messages, onToken);
                    progress.budget(limits.describe());
                    depth++;
                    continue;
                }
                return fullContent.toString();
            } catch (RuntimeException e) {
                if (!contentRecorded) {
                    ctx.emitTrace(TraceEvent.of(requestId, TraceEvent.Kind.MODEL_REQUEST, TraceEvent.Phase.FAILED, "模型请求 " + (depth + 1), "\n" + e.getMessage()));
                    if (thinkingStarted[0]) ctx.emitTrace(TraceEvent.of(thinkingId, TraceEvent.Kind.THINKING, TraceEvent.Phase.FAILED, "思考过程", ""));
                }
                throw e;
            } catch (IOException e) {
                TraceEvent.Phase phase = cancellation.isCancelled() ? TraceEvent.Phase.CANCELLED : TraceEvent.Phase.FAILED;
                ctx.emitTrace(TraceEvent.of(requestId, TraceEvent.Kind.MODEL_REQUEST, phase, "模型请求 " + (depth + 1), "\n" + e.getMessage()));
                if (thinkingStarted[0]) ctx.emitTrace(TraceEvent.of(thinkingId, TraceEvent.Kind.THINKING, phase, "思考过程", ""));
                if (!contentRecorded && !fullContent.isEmpty()) ctx.emitTrace(TraceEvent.of(TraceEvent.newId(), TraceEvent.Kind.MODEL_RESPONSE, phase, "未完成的模型响应", fullContent.toString()));
                if (!cancellation.isCancelled()) {
                    limits.remaining();
                    client.logger.error("模型请求失败 {}", e.getClass().getSimpleName());
                    throw new IllegalStateException("模型连接失败：" + e.getMessage(), e);
                }

            } finally {
                cancellation.unregister(cancelRequest);
            }
            // 用户取消了阻塞中的请求。
            break;
        }

        return "";
    }
}
