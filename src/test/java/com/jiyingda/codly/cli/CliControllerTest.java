package com.jiyingda.codly.cli;

import com.jiyingda.codly.command.*;
import com.jiyingda.codly.core.*;
import com.jiyingda.codly.data.Message;
import com.jiyingda.codly.llm.*;
import com.jiyingda.codly.memory.ConversationStore;
import org.jline.reader.*;
import org.jline.terminal.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import static org.junit.Assert.*;

public class CliControllerTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    ConversationStore store() { return new ConversationStore(temp.getRoot().toPath().resolve("conversations"),temp.getRoot().toPath().resolve("legacy")); }
    ConversationRecord record(String id,Path workspace,Instant date) {
        return new ConversationRecord(id,"历史任务"+id,workspace==null?"":workspace.toString(),"fake","saved",ThinkingDepth.MAX,date,date,
                List.of(Message.fromUser("旧问题"),Message.formAssistant("旧回答")),List.of(new ConversationRecord.Turn("旧问题","旧回答","已完成")),List.of(),null);
    }
    class Fixture implements AutoCloseable {
        final ByteArrayOutputStream output=new ByteArrayOutputStream();
        final Terminal terminal;
        final Provider provider;
        final CommandContext context;
        final ChatSession session;
        final CliHistory history;
        final CliDisplay display;
        final CliController controller;
        final LineReader reader;
        Fixture(String input,Provider provider)throws Exception {
            this.provider=provider;
            terminal=TerminalBuilder.builder().system(false).dumb(false).type("xterm").encoding(StandardCharsets.UTF_8).size(new Size(100,30))
                    .streams(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)),output).build();
            context=new CommandContext(new ArrayList<>(),provider,temp.getRoot().toPath().toRealPath());
            session=new ChatSession(context,new Memory(),()->"test prompt",title->{});
            history=new CliHistory(store(),session);display=new CliDisplay(terminal);
            reader=LineReaderBuilder.builder().terminal(terminal).build();
            controller=new CliController(context,session,history,terminal,reader,display);
        }
        String text(){return output.toString(StandardCharsets.UTF_8);}
        public void close()throws Exception {session.close();display.close();terminal.close();}
    }

    @Test public void retryAndEndPlanKeepExistingHistory() throws Exception {
        try (var f = new Fixture("", new Provider())) {
            var dispatcher = new CommandDispatcher();
            dispatcher.dispatch("/plan test", f.context);
            var progress = f.session.progress();
            assertTrue(progress.planning());
            progress.update("one\ntwo", 0);
            dispatcher.dispatch("/continue 2", f.context);
            assertFalse(progress.planning());
            assertEquals(1, progress.snapshot().completed());
            dispatcher.dispatch("/plan --end", f.context);
            assertTrue(progress.snapshot().steps().isEmpty());
            assertEquals(2, f.session.changes().turn());
        }
    }

    @Test public void diffAndUndoSurviveResumeAndRequireConfirmationEvenWithFullAccess() throws Exception {
        var commands = new CommandDispatcher();
        Path file = temp.getRoot().toPath().resolve("a b.txt");
        Files.writeString(file, "old");
        String id;
        try (var f = new Fixture("y\r", new Provider())) {
            f.controller.turn("修改文件");
            new com.jiyingda.codly.function.FunctionManager(null).executeResult("edit_file",
                    com.alibaba.fastjson.JSON.toJSONString(Map.of("filePath", "a b.txt", "oldText", "old", "newText", "new")), f.context);
            assertTrue(f.text(), f.text().contains("-old") && f.text().contains("+new"));
            assertEquals("new", Files.readString(file));
            f.history.save();
            id = f.history.id();
            assertEquals(1, store().load(id).checkpoints().size());
        }
        try (var f = new Fixture("\ry\r", new Provider())) {
            f.controller.resume(id);
            assertEquals(f.text(), id, f.history.id());
            f.context.setApprovalPolicy(ApprovalPolicy.FULL);
            commands.dispatch("/diff --turn 1 \"./a b.txt\"", f.context);
            assertTrue(f.text(), f.text().contains("+new"));
            assertTrue(f.text().contains("+1 -1"));
            commands.dispatch("/undo", f.context);
            assertEquals("new", Files.readString(file));
            commands.dispatch("/undo --turn 1 \"a b.txt\"", f.context);
            assertEquals("old", Files.readString(file));
            f.history.save();
            assertTrue(store().load(id).checkpoints().isEmpty());
        }
    }

    @Test public void rewindPreservesExternalEditsAndAllMessages() throws Exception {
        try (var f = new Fixture("y\r", new Provider())) {
            var changes = f.session.changes();
            var root = f.session.getWorkspace();
            f.controller.turn("第一轮");
            f.controller.turn("第二轮");
            changes.record("1", "a", "old", "middle");
            changes.record("2", "b", null, "created");
            f.controller.turn("第三轮");
            changes.record("3", "a", "middle", "new");
            Files.writeString(root.resolve("a"), "new");
            Files.writeString(root.resolve("b"), "external");
            new CommandDispatcher().dispatch("/rewind 1", f.context);
            assertEquals("old", Files.readString(root.resolve("a")));
            assertEquals("external", Files.readString(root.resolve("b")));
            assertTrue(f.text(), f.text().contains("已保留"));
            f.history.save();
            assertEquals(3, store().load(f.history.id()).turns().size());
        }
    }

    @Test public void batchDetailsExcludeSnapshotsAndKeepFailureSeparateFromOk() throws Exception {
        var journal = new ChangeJournal();
        journal.enable();
        journal.begin();
        journal.record("1", "file", null, "private contents");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", true);
        BatchRunner.writeDetails(result, journal.report(1, null));
        assertEquals(List.of(), result.get("checks"));
        var root = temp.getRoot().toPath();
        try (var tasks = new com.jiyingda.codly.task.TaskManager(root.resolve("tasks"), false)) {
            String id = tasks.start("exit 7", root, 10);
            tasks.await(id, 5, new CancellationToken(), ignored -> {});
            journal.check(id, tasks);
            journal.record("2", "other", null, "more");
            BatchRunner.writeDetails(result, journal.report(1, null));
            String json = com.alibaba.fastjson.JSON.toJSONString(result);
            assertFalse(json.contains("private contents"));
            var data = com.alibaba.fastjson.JSON.parseObject(json);
            assertTrue(data.getBooleanValue("ok"));
            assertEquals(2, data.getJSONArray("changes").size());
            var check = data.getJSONArray("checks").getJSONObject(0);
            assertEquals("FAILED", check.getString("state"));
            assertEquals(7, check.getIntValue("exitCode"));
            assertTrue(check.getBooleanValue("stale"));
        }
    }

    @Test public void resumeRestoresWorkspaceModelDepthAndContinuesTheSameArchive()throws Exception {
        Path workspace=temp.newFolder("saved project").toPath().toRealPath();store().save(record("saved-id",workspace,Instant.now()));
        try(var f=new Fixture("",new Provider())) {
            f.controller.resume("saved-id");assertEquals(workspace,f.session.getWorkspace());
            assertEquals("saved",f.session.getModel());assertEquals(ThinkingDepth.MAX,f.session.getThinkingDepth());
            f.controller.turn("继续");
            var saved=store().load("saved-id");assertEquals(2,saved.turns().size());
            assertEquals("旧问题",saved.messages().get(0).getContent());assertEquals(workspace.toString(),saved.workspace());
            assertEquals("最终回答",saved.turns().get(1).assistant());
        }
    }
    @Test public void unknownWorkspaceRequiresAnExplicitBindingAndCancellationKeepsCurrentChat()throws Exception {
        Path bound=temp.newFolder("bound project").toPath().toRealPath();store().save(record("unknown",null,Instant.now()));
        try(var f=new Fixture("\r"+bound+"\r",new Provider())) {
            f.controller.turn("当前任务");String current=f.history.id();String messages=com.alibaba.fastjson.JSON.toJSONString(f.context.getMemory());
            f.controller.resume("unknown");assertEquals(current,f.history.id());assertEquals(messages,com.alibaba.fastjson.JSON.toJSONString(f.context.getMemory()));
            assertEquals("",store().load("unknown").workspace());
            f.controller.resume("unknown");assertEquals(bound,f.session.getWorkspace());assertEquals(bound.toString(),store().load("unknown").workspace());
        }
    }
    @Test public void continueSelectsTheLatestHistoryInCurrentWorkspace()throws Exception {
        Path here=temp.getRoot().toPath().toRealPath(),other=temp.newFolder("other").toPath().toRealPath();
        store().save(record("here-old",here,Instant.now().minusSeconds(20)));store().save(record("here-new",here,Instant.now().minusSeconds(10)));store().save(record("other-newest",other,Instant.now()));
        try(var f=new Fixture("/quit\r",new Provider())) {
            CliOptions options=new CliOptions();options.continueLast=true;f.controller.run(options);
            assertEquals("here-new",f.history.id());assertEquals(here,f.session.getWorkspace());
        }
    }
    @Test public void terminalApprovalsCanRememberAndNewConversationClearsThem()throws Exception {
        try(var f=new Fixture("a\rn\r",new Provider())) {
            String args="{\"command\":\"unknown\"}";
            assertTrue(f.context.confirm("Bash",args,"unknown"));
            assertTrue(f.context.confirm("Bash",args,"unknown"));
            f.session.newConversation();assertFalse(f.context.confirm("Bash",args,"unknown"));
            assertTrue(f.text().contains("可记忆范围"));
            new CommandDispatcher().dispatch("/permissions full",f.context);
            assertEquals(ApprovalPolicy.FULL,f.context.getApprovalPolicy());assertTrue(f.context.confirm("Bash",args,"unknown"));
            new CommandDispatcher().dispatch("/permissions assisted",f.context);assertEquals(ApprovalPolicy.ASSISTED,f.context.getApprovalPolicy());
        }
    }
    @Test public void conciseOutputHidesThinkingAndFullToolDetailsButTraceRetainsThem()throws Exception {
        try(var f=new Fixture("",new Provider())) {
            f.controller.turn("任务");assertFalse(f.text().contains("完整隐藏思考"));assertFalse(f.text().contains("中间说明"));
            assertTrue(f.text().contains("最终回答"));assertTrue(f.text().contains("Bash"));
            assertFalse(f.text().contains("工具尾部详情"));
            var saved=store().load(f.history.id());assertEquals("最终回答",saved.turns().get(0).assistant());
            assertTrue(saved.trace().stream().anyMatch(e->e.detail().contains("完整隐藏思考")));
            new CommandDispatcher().dispatch("/trace all",f.context);
            assertTrue(f.text().contains("完整隐藏思考"));assertTrue(f.text().contains("工具尾部详情"));
        }
    }
    @Test public void compactViewGroupsToolsAndMovesUsageToContext() throws Exception {
        try (var f = new Fixture("", new Provider())) {
            f.display.welcome();
            assertEquals(1, f.text().lines().count());
            assertTrue(f.text().contains("/help"));
            f.display.begin();
            for (int i = 0; i < 12; i++) {
                f.display.tool(new ToolEvent("read" + i, "read_file", "{}", "文件原文", ToolEvent.State.RETURNED),
                        f.session.progress());
            }
            f.display.tool(new ToolEvent("cmd", "Bash", "{}", "命令输出", ToolEvent.State.OUTPUT), f.session.progress());
            f.display.tool(new ToolEvent("cmd", "Bash", "{}", "退出码 1", ToolEvent.State.FAILED), f.session.progress());
            f.display.token("回答");
            f.display.token(AbstractLlmClient.USAGE_PREFIX + "10:4:14");
            assertEquals("回答", f.display.finish(false, null));
            assertTrue(f.text(), f.text().contains("读取文件 ×12 · /trace"));
            assertTrue(f.text().contains("退出码 1"));
            assertFalse(f.text().contains("命令输出"));
            assertFalse(f.text().contains("文件原文"));
            assertFalse(f.text().contains("14 tokens"));
            f.controller.context();
            assertTrue(f.text().contains("14 tokens"));
            int before = f.text().length();
            f.display.begin();
            f.display.token("新回答");
            f.display.finish(false, null);
            f.controller.context();
            String next = f.text().substring(before);
            assertFalse(next.contains("读取文件"));
            assertFalse(next.contains("14 tokens"));
        }
    }

    @Test public void narrowStatusKeepsApprovalAndClipsByColumns() throws Exception {
        try (var f = new Fixture("", new Provider())) {
            f.session.newConversation(temp.newFolder("很长的中文项目名称不能挤掉权限").toPath());
            f.provider.model = "long-model-".repeat(8);
            f.display.context(f.session, ApprovalPolicy.FULL);
            for (int width : List.of(18, 32, 44, 80, 120)) {
                String row = f.display.idleStatus(width);
                assertTrue(row, row.endsWith("完全授权"));
                assertTrue(row, new org.jline.utils.AttributedString(row).columnLength() <= width);
            }
        }
    }

    @Test public void historyPagesKeepGlobalIndicesAndSearchAllRecords() throws Exception {
        Path root = temp.getRoot().toPath().toRealPath();
        Instant now = Instant.now();
        for (int i = 1; i <= 10; i++) store().save(record("saved-" + i, root, now.minusSeconds(i)));
        try (var f = new Fixture("]\r9\r", new Provider())) {
            f.controller.resume(null);
            assertEquals(f.text(), "saved-9", f.history.id());
            assertTrue(f.text().contains("1–8 / 10"));
            assertTrue(f.text().contains("9–10 / 10"));
        }
        try (var f = new Fixture("任务saved-10\r1\r", new Provider())) {
            f.controller.resume(null);
            assertEquals(f.text(), "saved-10", f.history.id());
            assertTrue(f.text().contains("1–1 / 1"));
        }
    }

    @Test public void signalCancelsActiveTurnAndAllowsAnotherTurn()throws Exception {
        CountDownLatch started=new CountDownLatch(1),released=new CountDownLatch(1);
        Provider provider=new Provider(){int requests;
            @Override public String chat(ConversationContext context,Consumer<String> stream) {
                if(requests++>0)return super.chat(context,stream);
                Runnable cancel=released::countDown;context.cancellation().register(cancel);started.countDown();
                try{if(!released.await(3,TimeUnit.SECONDS))throw new IllegalStateException("cancel not delivered");}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
                finally{context.cancellation().unregister(cancel);}return "";
            }
        };
        try(var f=new Fixture("",provider)) {
            ExecutorService pool=Executors.newSingleThreadExecutor();
            try {
                Future<?> turn=pool.submit(()->{try{f.controller.turn("slow");}catch(IOException e){throw new RuntimeException(e);}});
                assertTrue(started.await(2,TimeUnit.SECONDS));f.terminal.raise(Terminal.Signal.INT);turn.get(3,TimeUnit.SECONDS);
                assertEquals("已停止",store().load(f.history.id()).turns().get(0).state());
                assertFalse(f.context.cancellation().isCancelled());
                f.context.setApprovalHandler(request->ApprovalDecision.ALLOW_ONCE);
                assertTrue(f.context.confirm("Bash","{\"command\":\"unknown\"}","取消后的独立操作"));
                f.controller.turn("next");assertEquals(2,store().load(f.history.id()).turns().size());assertTrue(f.text().contains("最终回答"));
            } finally {released.countDown();pool.shutdownNow();}
        }
    }
    @Test public void approvalInterruptCancelsTurnAndIdleInterruptClearsDraftInsteadOfExiting()throws Exception {
        Provider provider=new Provider(){@Override public String chat(ConversationContext context,Consumer<String> stream){context.confirm("Bash","{\"command\":\"unknown\"}","approval");return "";}};
        try(var f=new Fixture("\003",provider)) {f.controller.turn("approve");assertEquals("已停止",store().load(f.history.id()).turns().get(0).state());}
        // ExternalTerminal 会在预加载字节上提前处理 Ctrl+C；用等价 widget 精确验证部分草稿异常。
        // 真实 Ctrl+C 按键另由进程级 PTY 回归覆盖。
        try(var f=new Fixture("draft~after\r/quit\r",new Provider())) {
            f.reader.getWidgets().put("test-interrupt",()->{throw new UserInterruptException(f.reader.getBuffer().toString());});
            f.reader.getKeyMaps().get(LineReader.MAIN).bind(new Reference("test-interrupt"),"~");
            f.controller.run(new CliOptions());assertTrue(f.text().contains("草稿已清空"));
            assertEquals("after",store().load(f.history.id()).turns().get(0).user());
        }
    }
    @Test public void startupArgumentsAndSlashCommandsExposeP0Actions() {
        CliOptions options=new CliOptions();new picocli.CommandLine(options).parseArgs("resume","chat-1");options.validate();assertEquals("chat-1",options.conversation);
        options=new CliOptions();new picocli.CommandLine(options).parseArgs("--continue");options.validate();assertTrue(options.continueLast);
        options.command="resume";CliOptions invalid=options;assertThrows(IllegalArgumentException.class,invalid::validate);
        assertTrue(CommandDispatcher.helpText().contains("/resume"));assertTrue(CommandDispatcher.helpText().contains("/permissions"));assertTrue(CommandDispatcher.helpText().contains("/trace"));
    }
    static class Provider implements LlmProvider {
        String model="fake";ThinkingDepth depth=ThinkingDepth.LOW;
        public String getModel(){return model;}public void setModel(String value){model=value;}public String providerId(){return "fake";}
        public List<String> getAvailableModels(){return List.of("fake","saved");}public boolean supportsThinkingDepth(){return true;}
        public ThinkingDepth getThinkingDepth(){return depth;}public void setThinkingDepth(ThinkingDepth value){depth=value;}
        public String complete(List<Message> messages){return "summary";}public void generateTitleAsync(String text,Consumer<String> callback){}
        public String chat(ConversationContext context,List<Message> messages,Consumer<String> stream){return chat(context,stream);}
        public String chat(ConversationContext context,Consumer<String> stream){
            context.emitTrace(TraceEvent.of("think",TraceEvent.Kind.THINKING,TraceEvent.Phase.START,"思考","完整隐藏思考"));
            if(stream!=null){stream.accept(AbstractLlmClient.REASONING_START);stream.accept("完整隐藏思考");stream.accept(AbstractLlmClient.REASONING_END);stream.accept("中间说明");}
            context.emitTool(new ToolEvent("tool","Bash","{\"command\":\"pwd\"}",null,ToolEvent.State.REQUESTED));
            context.emitTool(new ToolEvent("tool","Bash","{}","result "+"x".repeat(150)+"工具尾部详情",ToolEvent.State.RETURNED));
            if(stream!=null){stream.accept("最终回答");stream.accept(AbstractLlmClient.USAGE_PREFIX+"10:4:14");}return "中间说明最终回答";
        }
    }
    static class Memory implements SessionMemory {
        public void initializeWithSession(String text){}public boolean appendMessage(Message message){return false;}
        public void appendLtmRound(String user,String assistant){}public String toLongTermPromptSection(){return "";}
        public void flushAndExtractLtmAsync(ConversationContext context){}public void flushAndExtractLtmSync(ConversationContext context){}
        public void flushNow(){}public void clearSession(){}public void shutdown(){}
    }
}
