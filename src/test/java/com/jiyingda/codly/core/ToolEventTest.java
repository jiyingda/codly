package com.jiyingda.codly.core;

import org.junit.Test;
import java.util.ArrayList;
import static org.junit.Assert.*;

public class ToolEventTest {
    @Test public void timeoutDenialAndRemoteErrorsAreFailuresInTheTrace() {
        ConversationContext context=new ConversationContext(new ArrayList<>(),null,java.nio.file.Path.of("."));
        var trace=new ArrayList<TraceEvent>();context.setTraceEvents(trace::add);
        for (var state : java.util.List.of(ToolEvent.State.DENIED, ToolEvent.State.FAILED)) {
            ToolEvent event = new ToolEvent("test", "Bash", "{}", "工具结果", state);
            assertTrue(event.failed());
            context.emitTool(event);
            assertEquals(TraceEvent.Phase.FAILED, trace.get(trace.size()-1).phase());
        }
        assertFalse(new ToolEvent("test", "read_file", "{}", "执行失败，退出码 1", ToolEvent.State.RETURNED).failed());
        assertFalse(new ToolEvent("test","Bash","{}","执行成功：result",ToolEvent.State.RETURNED).failed());
        assertFalse(new ToolEvent("test","mcp","{}","{\"isError\":false}",ToolEvent.State.RETURNED).failed());
        assertFalse(new ToolEvent("test","mcp","{}","{incomplete",ToolEvent.State.RETURNED).failed());
    }
}
