package com.jiyingda.codly.desktop;

import com.alibaba.fastjson.JSON;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;

public class ModelProbeTest {
    private HttpServer server;
    private String url;
    private final AtomicReference<String> payload = new AtomicReference<>();
    private final AtomicReference<String> auth = new AtomicReference<>();

    @Before public void setup() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1",0), 0);
        url = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/", exchange -> {
            payload.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            String route = exchange.getRequestURI().getPath();
            int code = route.equals("/bad") ? 401 : route.equals("/redirect") ? 302 : 200;
            String response = (route.equals("/ok") || route.equals("/v1/chat/completions")) ? "{\"choices\":[{\"message\":{\"content\":\"OK\"}}]}" : "private-token";
            if (code == 302) exchange.getResponseHeaders().set("Location",url+"/ok");
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(code, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    @After public void teardown() { if (server != null) server.stop(0); }

    @Test public void sendsOnlyDraftModelAndOneFixedMessage() {
        var result = new ModelProbe("qwen","private-token",url+"/ok","draft").run();
        assertNull(result.field());
        assertTrue(result.message().contains("成功"));
        assertEquals("Bearer private-token",auth.get());
        var body = JSON.parseObject(payload.get());
        assertEquals("draft",body.getString("model"));
        assertEquals(1,body.getJSONArray("messages").size());
        assertEquals("Reply OK",body.getJSONArray("messages").getJSONObject(0).getString("content"));
        assertFalse(body.containsKey("tools"));
    }

    @Test public void rejectsErrorsRedirectsAndInvalidResponsesWithoutEchoingSecrets() {
        for (String route : new String[]{"/bad","/redirect","/invalid"}) {
            var result = new ModelProbe("deepseek","private-token",url+route,"").run();
            assertEquals(route.equals("/bad") ? "key" : "url", result.field());
            assertFalse(result.message().contains("private-token"));
            assertEquals("deepseek-flash",JSON.parseObject(payload.get()).getString("model"));
        }
        assertThrows(IllegalArgumentException.class, () -> new ModelProbe("qwen","token","https://a:b@host","model"));
    }

    @Test public void compatibleGatewayUsesFullChatEndpointAndNeverFallsBackToQwen() {
        var result = new ModelProbe("openai-compatible", "fake", url + "/v1/", "gateway-model").run();
        assertNull(result.field());
        assertEquals("Bearer fake", auth.get());
        assertEquals("gateway-model", JSON.parseObject(payload.get()).getString("model"));
        assertThrows(IllegalArgumentException.class, () -> new ModelProbe("openai-compatible", "fake", "", "m"));
    }
}
