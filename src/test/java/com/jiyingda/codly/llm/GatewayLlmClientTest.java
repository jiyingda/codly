package com.jiyingda.codly.llm;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.jiyingda.codly.config.Config;
import com.jiyingda.codly.config.GatewaySettings;
import com.jiyingda.codly.config.SettingsStore;
import com.jiyingda.codly.data.Message;
import com.jiyingda.codly.data.StreamResponse;
import com.jiyingda.codly.util.TokenStats;
import com.sun.net.httpserver.HttpServer;
import org.junit.Test;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class GatewayLlmClientTest {
    private final List<Message> messages = List.of(Message.fromUser("hello"));

    private JSONObject settings() {
        return JSON.parseObject("""
                {"provider":"openai-compatible","openai-compatible":{
                    "name":"Model 助手","model":"deepseek-v4-flash","apiKey":"local-test-secret",
                    "baseURL":"http://localhost/v1/","setCacheKey":true,
                    "availableModels":["deepseek-v4-pro","deepseek-v4-flash"]}}
                """);
    }

    @Test public void validatesIndependentCredentialsAndKeepsDefaultSelectable() {
        JSONObject values = settings();
        SettingsStore.validate(values);
        var gateway = values.getJSONObject(Config.PROVIDER_GATEWAY);
        var parsed = GatewaySettings.parse(gateway);
        assertEquals(List.of("deepseek-v4-flash", "deepseek-v4-pro"), parsed.availableModels());
        assertFalse(parsed.toString().contains("local-test-secret"));
        assertEquals(parsed.baseURL(), GatewaySettings.normalizeBase("http://localhost/v1/chat/completions/"));
        for (String invalid : List.of("", "file:///tmp", "https://key@host/v1", "https://host/v1?key=abc")) {
            gateway.put("baseURL", invalid);
            assertThrows(IllegalArgumentException.class, () -> SettingsStore.validate(values));
        }
        gateway.put("baseURL", "https://example.org/v1");
        gateway.remove("apiKey");
        values.put("apiKey", "qwen-only");
        assertThrows(IllegalArgumentException.class, () -> SettingsStore.validate(values));
    }

    @Test public void usesPerConversationCacheKeyAndModelSpecificOptions() {
        var gateway = settings().getJSONObject(Config.PROVIDER_GATEWAY);
        var client = new GatewayLlmClient(GatewaySettings.parse(gateway), null, true);
        var deep = JSON.parseObject(client.buildChatRequestBody(messages));
        assertEquals("http://localhost/v1/chat/completions", client.apiUrl);
        assertEquals("enabled", deep.getJSONObject("thinking").getString("type"));
        assertEquals("high", deep.getString("reasoning_effort"));
        assertTrue(client.replayReasoningContent());
        assertTrue(deep.getJSONArray("tools").size() > 0);
        assertTrue(deep.getJSONObject("stream_options").getBooleanValue("include_usage"));
        String key = deep.getString("prompt_cache_key");
        assertFalse(key.isBlank());
        assertEquals(key, JSON.parseObject(client.buildChatRequestBody(messages)).getString("prompt_cache_key"));
        client.resetConversation();
        assertNotEquals(key, JSON.parseObject(client.buildChatRequestBody(messages)).getString("prompt_cache_key"));
        var simple = JSON.parseObject(client.buildSimpleRequestBody(messages));
        assertEquals("disabled", simple.getJSONObject("thinking").getString("type"));
        assertNull(simple.get("tools"));
        assertNull(simple.get("prompt_cache_key"));
        client.setModel("qwen3.7-plus");
        var qwen = JSON.parseObject(client.buildChatRequestBody(messages));
        assertTrue(qwen.getBooleanValue("enable_thinking"));
        assertNull(qwen.get("thinking"));
        assertFalse(client.replayReasoningContent());
        client.setModel("model-glm-5.4");
        assertFalse(client.supportsThinkingDepth());
        var other = JSON.parseObject(client.buildChatRequestBody(messages));
        assertNull(other.get("thinking"));
        assertNull(other.get("enable_thinking"));
        assertNull(other.get("reasoning_effort"));
        client.close();
        gateway.remove("setCacheKey");
        var plain = new GatewayLlmClient(GatewaySettings.parse(gateway), null, false);
        assertFalse(plain.buildChatRequestBody(messages).contains("prompt_cache_key"));
        plain.close();
    }

    @Test public void fetchesAuthenticatedModelsAndPreservesListAfterError() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var auth = new AtomicReference<String>();
        server.createContext("/v1/models", exchange -> {
            auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] data = "{\"data\":[{\"id\":\"a\"},{\"id\":\"b\"},{\"id\":\"a\"}]}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, data.length);
            exchange.getResponseBody().write(data);
            exchange.close();
        });
        server.start();
        var gateway = settings().getJSONObject(Config.PROVIDER_GATEWAY);
        gateway.put("baseURL", "http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
        var client = new GatewayLlmClient(GatewaySettings.parse(gateway), null, false);
        try {
            assertEquals(List.of("a", "b"), client.refreshModels());
            assertEquals("Bearer local-test-secret", auth.get());
            server.removeContext("/v1/models");
            assertThrows(IOException.class, client::refreshModels);
            assertEquals(List.of("a", "b"), client.getAvailableModels());
        } finally { client.close(); server.stop(0); }
    }

    @Test public void distinguishesUnknownCacheUsageFromZero() {
        var parser = new StreamParser();
        StreamResponse frame = parser.accept("""
                {"usage":{"prompt_tokens":20,"prompt_tokens_details":{"cached_tokens":12}}}
                """);
        assertEquals(Integer.valueOf(12), frame.getUsage().cachedTokens());
        assertEquals(Integer.valueOf(0), parser.accept("{\"usage\":{\"prompt_cache_hit_tokens\":0}}").getUsage().cachedTokens());
        assertNull(parser.accept("{\"usage\":{\"prompt_tokens\":20}}").getUsage().cachedTokens());
        var stats = new TokenStats();
        stats.readUsage("20:8:28:12");
        assertEquals(Integer.valueOf(12), stats.getCachedTokens());
        stats.readUsage("25:10:35");
        assertNull(stats.getCachedTokens());
        assertEquals(35, stats.getTotalTokens());
    }
}
