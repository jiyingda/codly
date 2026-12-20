package com.jiyingda.codly.core;

import com.alibaba.fastjson.JSON;
import com.jiyingda.codly.function.FunctionManager;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ChangeJournalTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private final FunctionManager tools = new FunctionManager(null);
    private ConversationContext context;
    private Path root;
    private ChangeJournal journal;

    @Before public void start() throws Exception {
        root = folder.getRoot().toPath().toRealPath();
        context = new ConversationContext(new ArrayList<>(), null, root);
        context.setApprovalPolicy(ApprovalPolicy.FULL);
        journal = context.changes();
        journal.enable();
        journal.begin();
    }

    private ToolResult call(String tool, Map<String, Object> args) {
        return tools.executeResult(tool, JSON.toJSONString(args), context);
    }

    private ToolResult edit(String from, String to) {
        return call("edit_file", Map.of("filePath", "a", "oldText", from, "newText", to));
    }

    @Test public void editingReportsFailuresAndTreatsErrorLikeContentAsData() throws Exception {
        Path file = root.resolve("a");
        String original = "文件不存在：示例\na b b\n";
        Files.writeString(file, original);
        for (String from : List.of("x", "b")) {
            ToolResult result = edit(from, "z");
            assertEquals(ToolEvent.State.FAILED, result.state());
            var event = new ToolEvent("id", "edit_file", "{}", result.text(), result.state());
            List<TraceEvent> trace = new ArrayList<>();
            context.setTraceEvents(trace::add);
            context.emitTool(event);
            assertTrue(event.failed());
            assertEquals(TraceEvent.Phase.FAILED, trace.get(0).phase());
        }
        assertEquals(ToolEvent.State.UNCHANGED, edit("a", "a").state());
        assertEquals(original, Files.readString(file));
        assertTrue(journal.report(1, null).files().isEmpty());
        assertEquals(ToolEvent.State.RETURNED, edit("a", "z").state());
        assertEquals(original.replace("a", "z"), Files.readString(file));
    }

    @Test public void mergesOnlyContinuousChangesAndKeepsOriginalUserContent() throws Exception {
        Path file = root.resolve("a");
        Files.writeString(file, "user\nold\n");
        edit("old", "middle");
        edit("middle", "new");
        var diff = journal.report(1, null).files().get(0);
        assertEquals("+1 -1", diff.stats());
        assertTrue(diff.patch(), diff.patch().contains("-old\n+new\n"));
        assertFalse(diff.patch().contains("+user"));
        assertFalse(diff.patch().contains("middle"));
        journal.begin();
        Files.writeString(file, "external\n");
        edit("external", "next");
        assertEquals(2, journal.report(0, null).files().size());
        assertEquals(1, journal.report(2, "a").files().size());
        assertTrue(journal.report(1, "other").files().isEmpty());
        journal.reset(2);
        assertTrue(journal.report(0, null).files().isEmpty());
    }

    @Test public void creationAppendNoFinalNewlineAndReversion() throws Exception {
        assertEquals(ToolEvent.State.RETURNED, call("write_file", Map.of("filePath","a","content","one")).state());
        call("write_file", Map.of("filePath","a","content","\ntwo","append",true));
        var created = journal.report(1, null).files().get(0);
        assertEquals("+2 -0", created.stats());
        assertTrue(created.patch(), created.patch().contains("+one\n+two"));
        assertTrue(created.patch().contains("No newline"));
        journal.begin();
        edit("two", "X");
        edit("X", "two");
        assertTrue(journal.report(2, null).files().isEmpty());
        assertEquals("one\ntwo", Files.readString(root.resolve("a")));
        assertTrue(JSON.toJSONString(created).contains("patch"));
    }

    @Test public void denialAndSymlinkParentsDoNotCreateFiles() throws Exception {
        Files.writeString(root.resolve("a"), "a");
        context.setConfirmation(summary -> false);
        context.setApprovalPolicy(ApprovalPolicy.ASK);
        assertEquals(ToolEvent.State.DENIED, edit("a","b").state());
        context.setApprovalPolicy(ApprovalPolicy.FULL);
        Files.createSymbolicLink(root.resolve("link"), root);
        assertEquals(ToolEvent.State.FAILED, call("write_file", Map.of("filePath","link/sub/a","content","x")).state());
        assertFalse(Files.exists(root.resolve("sub")));
        assertFalse(journal.hasCurrent());
    }

    @Test public void largeOriginalAllowsAppendWithoutInventingAnEmptyBaseline() throws Exception {
        String large = "x".repeat(256 * 1024 + 1);
        Files.writeString(root.resolve("a"), large);
        assertEquals(ToolEvent.State.RETURNED, call("write_file", Map.of(
                "filePath","a","content","tail","append",true)).state());
        assertEquals(large + "tail", Files.readString(root.resolve("a")));
        assertEquals("行数未统计", journal.report(1, null).files().get(0).stats());
    }

    @Test public void recordingIsOptInAndReadContentCannotImpersonateAnError() throws Exception {
        ConversationContext plain = new ConversationContext(new ArrayList<>(), null, root);
        plain.setApprovalPolicy(ApprovalPolicy.FULL);
        plain.changes().begin();
        tools.executeResult("write_file", JSON.toJSONString(Map.of("filePath","a","content","执行失败")), plain);
        assertFalse(plain.changes().hasCurrent());
        ToolResult result = call("read_file", Map.of("filePath","a"));
        assertEquals("执行失败", result.text());
        assertFalse(new ToolEvent("read", "read_file", "{}", result.text(), result.state()).failed());
    }

    @Test public void readsLargeUtf8FileByLineWithoutChangingWholeFileEditLimit() throws Exception {
        Files.writeString(root.resolve("large"), "一行\n".repeat(15000));
        assertEquals(ToolEvent.State.FAILED, call("read_file", Map.of("filePath","large")).state());
        assertEquals("一行\n一行\n\n[下一页 startLine=5]",
                call("read_file", Map.of("filePath","large","startLine",3,"endLine",4)).text());
        assertEquals(ToolEvent.State.FAILED, call("read_file", Map.of("filePath","large","startLine",0)).state());
    }

    @Test public void archivedCheckNeverCountsAsFresh() throws Exception {
        var restored = new ChangeJournal();
        restored.restore(2, List.of());
        var saved = new ChangeJournal.SavedCheck(1, 4, "unknown-id", "true", "COMPLETED", 0, 50L);
        try {
            restored.restoreChecks(List.of(saved), context.tasks(), root);
            var check = restored.report(1, null).checks().get(0);
            assertTrue(check.stale());
            assertTrue(check.logTail().contains("不可用"));
            assertEquals(List.of(saved), restored.savedChecks());
        } finally { context.closeTasks(); }
    }

    @Test public void checksRequireExactConfigurationAndBecomeStaleAfterEdits() {
        context.configureRuntime(root, JSON.parseObject("{}"), JSON.parseObject("{\"checkCommands\":[\"true\",\"false\"]}"));
        try {
            call("Bash", Map.of("command", "echo true"));
            assertTrue(journal.report(1, null).checks().isEmpty());
            assertEquals(ToolEvent.State.RETURNED, call("Bash", Map.of("command","true")).state());
            assertEquals(ToolEvent.State.FAILED, call("Bash", Map.of("command","false")).state());
            var checks = journal.report(1, null).checks();
            assertEquals("COMPLETED", checks.get(0).state());
            assertEquals(1, checks.get(1).exitCode().intValue());
            call("write_file", Map.of("filePath","a","content","changed"));
            assertTrue(journal.report(1, null).checks().get(0).stale());
        } finally { context.closeTasks(); }
    }

    @Test public void approvalRebuildsPreviewAfterExternalEdit() throws Exception {
        Path file = root.resolve("a");
        Files.writeString(file, "initial\nmatch\n");
        List<ApprovalRequest> requests = new ArrayList<>();
        context.setApprovalPolicy(ApprovalPolicy.ASK);
        context.setApprovalHandler(request -> {
            requests.add(request);
            if (requests.size() == 1) {
                try { Files.writeString(file, "user\nmatch\n"); }
                catch (java.io.IOException e) { throw new AssertionError(e); }
                return ApprovalDecision.ALLOW_SESSION;
            }
            return ApprovalDecision.DENY;
        });
        assertEquals(ToolEvent.State.DENIED, edit("match","new").state());
        assertEquals(2, requests.size());
        assertTrue(requests.get(0).preview().contains("-match\n+new"));
        assertTrue(requests.get(1).preview().contains("user"));
        assertEquals("user\nmatch\n", Files.readString(file));
        assertFalse(journal.hasCurrent());
    }

    @Test public void undoRestoresOriginalAndSkipsExternalEdits() throws Exception {
        Path a = root.resolve("a");
        Files.writeString(a, "before\r\nuser");
        edit("before", "middle");
        edit("middle", "after");
        call("write_file", Map.of("filePath","b","content","created"));
        call("write_file", Map.of("filePath","c","content","created"));
        Files.writeString(root.resolve("c"), "external");
        var result = journal.undo(root, 1, List.of("a", "b", "c"));
        assertEquals(List.of("a","b"), result.restored());
        assertEquals(1, result.conflicts().size());
        assertEquals("before\r\nuser", Files.readString(a));
        assertFalse(Files.exists(root.resolve("b")));
        assertEquals("external", Files.readString(root.resolve("c")));
        assertEquals(1, journal.report(1,null).files().size());
    }

    @Test public void laterTurnAndInterleavedWritesBlockUndo() throws Exception {
        Files.writeString(root.resolve("a"), "1");
        edit("1","2");
        Files.writeString(root.resolve("a"), "user");
        edit("user","3");
        assertTrue(journal.undo(root, 1, List.of("a")).restored().isEmpty());
        journal.begin();
        edit("3","4");
        assertTrue(journal.undo(root, 1, List.of("a")).restored().isEmpty());
        assertEquals(List.of("a"), journal.undo(root, 2, List.of("a")).restored());
        assertEquals("3", Files.readString(root.resolve("a")));
    }

    @Test public void persistedJournalRestoresAfterReopeningAndRejectsSymlinks() throws Exception {
        Files.writeString(root.resolve("a"), "before");
        edit("before","after");
        call("write_file", Map.of("filePath","b","content","new"));
        var store = new com.jiyingda.codly.memory.ConversationStore(root.resolve("history"),root.resolve("legacy"));
        var now = java.time.Instant.now();
        store.save(new ConversationRecord("test","test",root.toString(),"test","test",
                com.jiyingda.codly.llm.ThinkingDepth.OFF, now, now, List.of(),
                List.of(new ConversationRecord.Turn("task","answer","done")),List.of(),null,journal.snapshot()));
        var reloaded = new ChangeJournal();
        reloaded.restore(1, store.load("test").checkpoints());
        assertEquals(journal.snapshot(), reloaded.snapshot());
        Files.move(root.resolve("a"), root.resolve("other"));
        Files.createSymbolicLink(root.resolve("a"), root.resolve("other"));
        assertEquals(List.of("b"),reloaded.undo(root,1,List.of("a","b")).restored());
        assertEquals("after", Files.readString(root.resolve("other")));
    }

    @Test public void rewindRetainsSelectedAnswerAndSkipsFilesChangedByUser() throws Exception {
        Path a = root.resolve("a");
        Files.writeString(a, "first");
        edit("first", "kept");
        journal.begin();
        edit("kept", "second");
        call("write_file", Map.of("filePath","b","content","new"));
        Files.writeString(root.resolve("b"), "user");
        journal.begin();
        edit("second","third");
        call("write_file", Map.of("filePath","c","content","new"));
        call("write_file", Map.of("filePath","b","content","final"));
        assertEquals(List.of("a","b","c"), journal.pathsAfter(1));
        var result = journal.rewindFiles(root, 1, journal.pathsAfter(1));
        assertEquals(List.of("a","c"), result.restored());
        assertEquals(1, result.conflicts().size());
        assertEquals("kept", Files.readString(a));
        assertEquals("final", Files.readString(root.resolve("b")));
        assertFalse(Files.exists(root.resolve("c")));
        assertEquals(3, journal.turn());
        assertEquals(List.of("b"), journal.pathsAfter(1));
        assertEquals(1, journal.report(1,null).files().size());
    }

    @Test public void expiredSnapshotBlocksEntireChainWithoutDeletingFile() throws Exception {
        long old = System.currentTimeMillis() - java.time.Duration.ofDays(10).toMillis();
        journal.restore(3, List.of(new ChangeJournal.Edit(2,"a","a","before","middle",old),
                new ChangeJournal.Edit(3,"b","a","middle","after")));
        assertEquals("before",journal.snapshot().get(0).before());
        Files.writeString(root.resolve("a"),"after");
        journal.setRetentionDays(7);
        assertEquals(null,journal.snapshot().get(0).after());
        assertEquals("after",journal.snapshot().get(1).after());
        assertTrue(journal.rewindFiles(root, 1, journal.pathsAfter(1)).conflicts().get(0).contains("过期"));
        assertEquals("after",Files.readString(root.resolve("a")));
        journal.setRetentionDays(0);
        assertEquals(null,journal.snapshot().get(0).after());
    }
}
