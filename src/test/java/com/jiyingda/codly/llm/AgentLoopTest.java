package com.jiyingda.codly.llm;

import com.alibaba.fastjson.JSON;
import com.jiyingda.codly.core.ApprovalPolicy;
import com.jiyingda.codly.core.ConversationContext;
import com.jiyingda.codly.core.ToolEvent;
import com.jiyingda.codly.core.TurnLimitException;
import com.jiyingda.codly.data.Message;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class AgentLoopTest {
    @Rule public TemporaryFolder root = new TemporaryFolder();
    private HttpServer server;
    private AbstractLlmClient client;
    private ConversationContext ctx;
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final ConcurrentLinkedQueue<String> replies = new ConcurrentLinkedQueue<>();
    private final List<ToolEvent> events = new ArrayList<>();
    private static final String END = "data: [DONE]\n\n";
    private static final String ANSWER = frame(Map.of("content", "finished")) + END;

    private static String frame(Map<String, ?> delta) {
        return "data:" + JSON.toJSONString(Map.of("choices", List.of(Map.of("delta", delta)))) + "\n\n";
    }
    private static Object call(int index, String name, String args) {
        return Map.of("id", "t" + index, "index", index, "type", "function", "function", Map.of("name", name, "arguments", args));
    }
    private static String tools(Object... calls) {
        return frame(Map.of("tool_calls", List.of(calls), "content", "starting"));
    }
    private static Object write() {
        return call(0, "write_file", "{\"filePath\":\"sample\",\"content\":\"changed\"}");
    }

    @Before public void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String reply = replies.poll();
            byte[] bytes = (reply == null ? ANSWER : reply).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        client = new AbstractLlmClient("http://127.0.0.1:" + server.getAddress().getPort(), "fake", "test", false) {
            protected String buildChatRequestBody(List<Message> messages) { return JSON.toJSONString(messages); }
            protected String buildSimpleRequestBody(List<Message> messages) { return buildChatRequestBody(messages); }
            public List<String> getAvailableModels() { return List.of("test"); }
        };
        ctx = new ConversationContext(new ArrayList<>(List.of(Message.fromUser("test"))), client, root.getRoot().toPath().toRealPath());
        ctx.setSystemPrompt(Message.fromSystem("system"));
        ctx.setToolEvents(events::add);
        ctx.setApprovalPolicy(ApprovalPolicy.FULL);
        ctx.changes().enable();
        ctx.changes().begin();
    }
    @After public void finish() { server.stop(0); ctx.closeTasks(); client.close(); }

    @Test public void rejectsIncompleteResponsesBeforeAnySideEffect() {
        for (String reply : List.of(tools(write()), frame(Map.of("content", "partial")),
                "data: {\"error\":{\"message\":\"error\"}}\n\n" + END, END,
                tools(write()) + "data: {\"choices\":[{\"finish_reason\":\"length\"}]}\n\n" + END,
                tools(write(), call(1, "edit_file", "{")) + END,
                tools(write(), call(1, "Bash", "{}")) + END)) {
            replies.add(reply);
            assertThrows(IllegalStateException.class, () -> client.chat(ctx, ignored -> {}));
            assertTrue(events.isEmpty());
            assertTrue(Files.notExists(ctx.getStartupPath().resolve("sample")));
        }
    }

    @Test public void repliesToEveryToolIncludingUnknownAndInvalidCalls() {
        replies.add(tools(call(0,"task_status","{}"), call(1,"missing","{}"), call(2,"grep","{}")) + END);
        assertEquals("finished", client.chat(ctx, ignored -> {}));
        var request = JSON.parseArray(requests.get(1));
        for (int i = 0; i < 3; i++) assertEquals("t" + i, request.getJSONObject(3 + i).getString("tool_call_id"));
        assertEquals(ToolEvent.State.FAILED, events.get(3).state());
        assertEquals(ToolEvent.State.FAILED, events.get(5).state());
    }

    @Test public void planCannotWriteEvenWithFullPermission() {
        ctx.progress().begin("/plan 修改文件");
        replies.add(tools(write(), call(1,"update_plan","{\"steps\":\"read\\nwrite\",\"completed\":0}")) + END);
        client.chat(ctx, ignored -> {});
        assertEquals(ToolEvent.State.DENIED, events.get(1).state());
        assertEquals(2, ctx.progress().snapshot().steps().size());
        assertTrue(Files.notExists(ctx.getStartupPath().resolve("sample")));
        ctx.progress().begin("/continue");
        replies.add(tools(write()) + END);
        client.chat(ctx, ignored -> {});
        assertTrue(Files.exists(ctx.getStartupPath().resolve("sample")));
    }

    @Test public void rejectsOverBudgetBatchBeforeFirstWrite() {
        ctx.executionOptions().put("maxToolCalls", 1);
        replies.add(tools(write(), call(1,"task_status","{}")) + END);
        assertThrows(TurnLimitException.class, () -> client.chat(ctx, ignored -> {}));
        assertTrue(events.isEmpty());
    }

    @Test public void parallelReadsRemainOrderedAndNeverReuseContentAcrossWrite() throws Exception {
        Files.writeString(ctx.getStartupPath().resolve("sample"), "initial");
        String path = "{\"filePath\":\"sample\"}";
        replies.add(tools(call(0, "read_file", path), call(1, "read_file", path),
                call(2, "edit_file", "{\"filePath\":\"sample\",\"oldText\":\"initial\",\"newText\":\"after\"}"),
                call(3, "read_file", path)) + END);
        client.chat(ctx, ignored -> {});
        var messages = JSON.parseArray(requests.get(1));
        assertEquals("initial", messages.getJSONObject(3).getString("content"));
        assertEquals("initial", messages.getJSONObject(4).getString("content"));
        assertEquals("after", messages.getJSONObject(6).getString("content"));
    }

    @Test public void missingUsageDoesNotSilentlyBypassConfiguredBudget() {
        ctx.executionOptions().put("maxTokens", 1000);
        replies.add(tools(write()) + END);
        assertThrows(TurnLimitException.class, () -> client.chat(ctx, ignored -> {}));
        assertTrue(events.isEmpty());
    }

    @Test public void newInstructionDuringApprovalStopsOriginalWrite() {
        ctx.progress().begin("edit");
        ctx.setApprovalPolicy(ApprovalPolicy.ASK);
        ctx.setApprovalHandler(request -> {
            ctx.progress().queue("不要改文件");
            return com.jiyingda.codly.core.ApprovalDecision.ALLOW_ONCE;
        });
        replies.add(tools(write()) + END);
        client.chat(ctx, ignored -> {});
        assertTrue(Files.notExists(ctx.getStartupPath().resolve("sample")));
        assertTrue(requests.get(1).contains("不要改文件"));
    }
}
