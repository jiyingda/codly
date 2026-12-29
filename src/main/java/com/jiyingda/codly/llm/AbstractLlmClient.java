package com.jiyingda.codly.llm;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.jiyingda.codly.core.ConversationContext;
import com.jiyingda.codly.core.CancellationToken;
import com.jiyingda.codly.core.TraceEvent;
import com.jiyingda.codly.config.Config;
import com.jiyingda.codly.config.ConfigException;
import com.jiyingda.codly.data.Message;
import com.jiyingda.codly.function.FunctionManager;
import com.jiyingda.codly.prompt.SystemPrompt;
import com.jiyingda.codly.util.HttpClientUtil;
import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * OpenAI 兼容协议的 LLM 客户端基类。
 * <p>
 * 负责请求构造、同步补全与模型配置，流式请求交给 AgentLoop。
 * 各 provider 子类只需提供请求体构造与可用模型列表。
 */
public abstract class AbstractLlmClient implements LlmProvider {

    /** 流式回调中携带 usage 的哨兵前缀，格式：\0USAGE:prompt:completion:total[:cached] */
    public static final String USAGE_PREFIX = "\u0000USAGE:";
    /** 流式回调中标记思考过程开始的哨兵 */
    public static final String REASONING_START = "\u0000REASONING:START";
    /** 流式回调中标记思考过程结束的哨兵 */
    public static final String REASONING_END = "\u0000REASONING:END";

    protected static final MediaType JSON_MEDIA_TYPE = MediaType.parse("application/json; charset=utf-8");

    protected final Logger logger = LoggerFactory.getLogger(getClass());

    protected final String apiUrl;
    protected final String apiKey;
    protected final OkHttpClient httpClient;
    protected final FunctionManager functionManager;
    @Override public int estimateRequestTokens(ConversationContext context,List<Message> messages){return com.jiyingda.codly.context.ContextBudget.estimate(buildChatRequestBody(messages));}
    @Override public void close() { functionManager.close(); }
    @Override public String mcpStatus(ConversationContext context,JSONObject refreshed){return functionManager.mcpStatus(context,refreshed);}
    protected volatile ThinkingDepth thinkingDepth;
    protected String model;

    protected AbstractLlmClient(String apiUrl, String apiKey, String model, boolean enableThinking) {
        this.apiUrl = apiUrl;
        this.apiKey = apiKey;
        this.httpClient = HttpClientUtil.createOptimizedHttpClient();
        this.functionManager = new FunctionManager();
        this.model = model;
        this.thinkingDepth = enableThinking ? ThinkingDepth.HIGH : ThinkingDepth.OFF;
    }

    /**
     * 校验配置文件已加载，未加载则抛出 {@link ConfigException}
     */
    protected static void requireConfigLoaded() {
        Config config = Config.getInstance();
        if (config.isNotConfigLoaded()) {
            throw new ConfigException("配置文件加载失败：" + config.getLoadError());
        }
    }

    @Override
    public String getModel() {
        return model;
    }

    @Override
    public void setModel(String model) {
        this.model = model;
    }

    @Override public ThinkingDepth getThinkingDepth() { return thinkingDepth; }
    @Override public void setThinkingDepth(ThinkingDepth depth) { thinkingDepth = java.util.Objects.requireNonNull(depth); }
    @Override public boolean supportsThinkingDepth() { return true; }

    @Override
    public String chat(ConversationContext ctx, Consumer<String> onToken) {
        List<Message> messages = new ArrayList<>();
        messages.add(ctx.getSystemPrompt());
        messages.addAll(ctx.getMemory());
        return new AgentLoop(this).run(ctx, messages, onToken);
    }

    @Override
    public String chat(ConversationContext ctx, List<Message> messages, Consumer<String> onToken) {
        return new AgentLoop(this).run(ctx, messages, onToken);
    }

    @Override
    public String complete(List<Message> messages) {
        return complete(messages, null, "辅助模型请求");
    }

    @Override
    public String complete(List<Message> messages, Consumer<TraceEvent> trace, String purpose) {
        return complete(messages,trace,purpose,new CancellationToken());
    }
    @Override public String complete(List<Message> messages,Consumer<TraceEvent> trace,String purpose,CancellationToken cancellation) {
        String jsonBody = buildSimpleRequestBody(messages);
        String id = TraceEvent.newId();
        long started = System.nanoTime();
        trace(trace, TraceEvent.of(id, TraceEvent.Kind.MODEL_REQUEST, TraceEvent.Phase.START, purpose + " · " + model, requestDetails(messages, jsonBody)));
        logger.info("补全请求 model={} purpose={} chars={}", model, purpose, jsonBody.length());

        Call call=httpClient.newCall(newRequest(jsonBody));Runnable cancel=call::cancel;cancellation.register(cancel);
        try (Response response = call.execute()) {
            if (!response.isSuccessful() || response.body() == null) {
                String error = safeErrorBody(response);
                trace(trace, TraceEvent.of(id, TraceEvent.Kind.MODEL_REQUEST, TraceEvent.Phase.FAILED, purpose + "失败", "\nHTTP " + response.code() + "\n" + error));
                logger.error("补全失败 HTTP {}", response.code());
                return null;
            }
            String body = response.body().string();
            trace(trace, TraceEvent.of(id, TraceEvent.Kind.MODEL_REQUEST, TraceEvent.Phase.COMPLETE, purpose + " · " + model, "\nHTTP " + response.code()));
            trace(trace, TraceEvent.of(TraceEvent.newId(), TraceEvent.Kind.MODEL_RESPONSE, TraceEvent.Phase.COMPLETE, purpose + "响应", pretty(body)));
            var responseData = JSON.parseObject(body);
            var usage = responseData.getJSONObject("usage");
            logger.info("补全结束 id={} model={} purpose={} tokens={} ms={}", id, model, purpose,
                    usage == null ? "unknown" : usage.get("total_tokens"), (System.nanoTime() - started) / 1000000);
            var choice = responseData.getJSONArray("choices").getJSONObject(0);
            String reason = choice.getString("finish_reason");
            return reason == null || "stop".equals(reason) ? extractMessageContent(body) : null;
        } catch (IOException | RuntimeException e) {
            trace(trace, TraceEvent.of(id, TraceEvent.Kind.MODEL_REQUEST, TraceEvent.Phase.FAILED, purpose + "失败", "\n" + e.getMessage()));
            logger.error("补全失败 {}", e.getClass().getSimpleName());
            return null;
        } finally { cancellation.unregister(cancel); }
    }

    @Override
    public void generateTitleAsync(String userMessage, Consumer<String> onTitle) {
        generateTitleAsync(userMessage, onTitle, null);
    }

    @Override
    public void generateTitleAsync(String userMessage, Consumer<String> onTitle, Consumer<TraceEvent> trace) {
        Thread t = new Thread(() -> {
            try {
                logger.debug("开始生成标题");

                int end = userMessage.offsetByCodePoints(0, Math.min(4000, userMessage.codePointCount(0, userMessage.length())));
                List<Message> messages = List.of(
                    Message.fromSystem(SystemPrompt.GEN_TITLE_PROMPT),
                    Message.fromUser(userMessage.substring(0, end))
                );

                String title = complete(messages, trace, "自动命名");
                if (title != null && !title.isBlank()) {
                    logger.debug("标题已生成");
                    onTitle.accept(title.trim());
                }
            } catch (RuntimeException e) {
                logger.warn("生成对话标题失败，保留临时名称：{}", e.getClass().getSimpleName());
            }
        }, "Codly-Conversation-Title");
        t.setDaemon(true);
        t.start();
    }

    private static void trace(Consumer<TraceEvent> listener, TraceEvent event) { if (listener != null) listener.accept(event); }
    private static String pretty(String json) {
        try { return JSON.toJSONString(JSON.parse(json), true); }
        catch (RuntimeException e) { return json; }
    }

    static String requestDetails(List<Message> messages, String json) {
        StringBuilder details = new StringBuilder();
        for (Message message : messages) {
            if ("system".equals(message.getRole()) || "developer".equals(message.getRole())) {
                details.append("提示词（").append(message.getRole()).append("）\n").append(message.getContent()).append("\n\n");
            }
        }
        return details.append("完整请求体（JSON）\n").append(pretty(json)).toString();
    }

    /**
     * 构造主对话请求体：流式 + 携带工具 + 按配置决定是否开启思考。
     */
    protected abstract String buildChatRequestBody(List<Message> messages);

    /**
     * 构造一次性同步请求体：非流式、无工具、关闭思考。
     */
    protected abstract String buildSimpleRequestBody(List<Message> messages);

    /**
     * 带 tool_calls 的 assistant 消息是否需要回传 reasoning_content。
     * <p>
     * DeepSeek 在 thinking 模式下强制要求回传，否则下一轮请求返回 400；
     * 通义千问无此要求，保持 false 以维持原有请求体不变。
     */
    protected boolean replayReasoningContent() {
        return false;
    }

    protected Request newRequest(String jsonBody) {
        return new Request.Builder()
            .url(apiUrl)
            .addHeader("Authorization", "Bearer " + apiKey)
            .addHeader("Content-Type", "application/json")
            .post(RequestBody.create(jsonBody, JSON_MEDIA_TYPE))
            .build();
    }

    /**
     * 从非流式响应体中取出 choices[0].message.content
     */
    protected String extractMessageContent(String body) {
        JSONObject json = JSON.parseObject(body);
        if (json == null) {
            return null;
        }
        JSONArray choices = json.getJSONArray("choices");
        if (choices == null || choices.isEmpty()) {
            return null;
        }
        JSONObject message = choices.getJSONObject(0).getJSONObject("message");
        return message == null ? null : message.getString("content");
    }

    /**
     * 读取失败响应体，便于定位 4xx/5xx 的具体原因（如余额不足、参数不合法）。
     */
    String safeErrorBody(Response response) {
        try {
            ResponseBody body = response.body();
            return body == null ? "<empty>" : body.string().replace(apiKey, "[REDACTED]");
        } catch (IOException e) {
            return "<读取响应体失败: " + e.getMessage() + ">";
        }
    }

}
