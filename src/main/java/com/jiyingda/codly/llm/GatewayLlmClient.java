package com.jiyingda.codly.llm;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.jiyingda.codly.config.Config;
import com.jiyingda.codly.config.GatewaySettings;
import com.jiyingda.codly.data.Message;
import okhttp3.OkHttpClient;
import okhttp3.Request;

import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** OpenAI Chat Completions 网关。模型专有字段只发给对应的模型族。 */
public final class GatewayLlmClient extends AbstractLlmClient {
    private final GatewaySettings settings;
    private volatile List<String> models;
    private volatile String cacheKey = UUID.randomUUID().toString();

    GatewayLlmClient(GatewaySettings settings, String model, boolean thinking) {
        super(settings.baseURL() + "/chat/completions", settings.apiKey(),
                model == null || model.isBlank() ? settings.model() : model, thinking);
        this.settings = settings;
        models = settings.availableModels();
        setThinkingDepth(thinking ? ThinkingDepth.fromEffort(settings.reasoningEffort()) : ThinkingDepth.OFF);
    }

    @Override public String providerId() { return Config.PROVIDER_GATEWAY; }
    @Override public List<String> getAvailableModels() { return models; }
    @Override public void resetConversation() { cacheKey = UUID.randomUUID().toString(); }
    public String name() { return settings.name(); }

    private String family() {
        String id = model.substring(model.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
        return id.startsWith("model-") ? id.substring(6) : id;
    }

    @Override public boolean supportsThinkingDepth() {
        return family().startsWith("deepseek-") || family().startsWith("qwen");
    }

    @Override public ThinkingDepth getThinkingDepth() {
        return supportsThinkingDepth() ? super.getThinkingDepth() : ThinkingDepth.OFF;
    }

    @Override protected boolean replayReasoningContent() { return family().startsWith("deepseek-"); }
    @Override protected String buildChatRequestBody(List<Message> messages) { return body(messages, true); }
    @Override protected String buildSimpleRequestBody(List<Message> messages) { return body(messages, false); }

    private String body(List<Message> messages, boolean stream) {
        JSONObject request = new JSONObject(true);
        request.put("model", model);
        request.put("messages", messages);
        request.put("stream", stream);
        if (stream) {
            request.put("stream_options", Map.of("include_usage", true));
            request.put("tools", functionManager.getTools());
            if (settings.setCacheKey()) request.put("prompt_cache_key", cacheKey);
        }
        ThinkingDepth depth = stream ? getThinkingDepth() : ThinkingDepth.OFF;
        if (replayReasoningContent()) {
            request.put("thinking", Map.of("type", depth.enabled() ? "enabled" : "disabled"));
            if (depth.enabled()) request.put("reasoning_effort", depth.effort());
        } else if (family().startsWith("qwen")) {
            request.put("enable_thinking", depth.enabled());
            if (depth.enabled()) request.put("thinking_budget", depth.budget());
        }
        return JSON.toJSONString(request);
    }

    public List<String> refreshModels() throws IOException {
        models = discover(settings.baseURL(), apiKey);
        return models;
    }

    private static final OkHttpClient DISCOVERY = new OkHttpClient.Builder()
            .followRedirects(false).retryOnConnectionFailure(false).callTimeout(15, TimeUnit.SECONDS).build();

    public static List<String> discover(String baseURL, String key) throws IOException {
        if (key.isBlank()) throw new IllegalArgumentException("请填写网关 API Key。");
        String url = GatewaySettings.normalizeBase(baseURL) + "/models";
        try {
            var request = new Request.Builder().url(url).header("Authorization", "Bearer " + key).build();
            try (var response = DISCOVERY.newCall(request).execute()) {
                if (!response.isSuccessful()) throw new IOException("获取模型失败，HTTP " + response.code());
                var data = JSON.parseObject(response.peekBody(2_000_000).string()).getJSONArray("data");
                var ids = new LinkedHashSet<String>();
                if (data != null) for (Object item : data) {
                    if (item instanceof JSONObject row && row.get("id") instanceof String id
                            && !id.isBlank() && id.length() <= 256 && !id.contains(",")
                            && id.chars().noneMatch(Character::isISOControl)) ids.add(id.strip());
                }
                if (ids.isEmpty()) throw new IOException("网关未返回可用的模型 ID。");
                return List.copyOf(ids);
            }
        } catch (RuntimeException error) {
            throw new IOException("获取模型失败，请检查网关地址、密钥格式及响应格式。");
        }
    }
}
