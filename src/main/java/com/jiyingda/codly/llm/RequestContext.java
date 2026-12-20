package com.jiyingda.codly.llm;

import com.jiyingda.codly.context.ContextBudget;
import com.jiyingda.codly.core.ContextLimitException;
import com.jiyingda.codly.core.ConversationContext;
import com.jiyingda.codly.core.TraceEvent;
import com.jiyingda.codly.data.Message;
import java.util.HashMap;
import java.util.List;

/** 历史由 ChatSession 增量压缩。这里只处理本轮工具输出，不重复请求摘要。 */
final class RequestContext {
    static String fit(AbstractLlmClient client, List<Message> messages, ConversationContext context) {
        var budget = context.budget();
        String model = client.getModel();
        // 只替换完全相同且仍在本次请求中的正文，原始结果保留在轨迹。
        var seen = new HashMap<String, String>();
        for (int i = 1; i < messages.size(); i++) {
            Message message = messages.get(i);
            String text = message.getContent();
            if (!"tool".equals(message.getRole()) || text == null || text.length() < 1024) continue;
            String id = seen.putIfAbsent(text, message.getTool_call_id());
            if (id != null) messages.set(i, Message.fromTool(message.getTool_call_id(), "结果与工具调用 " + id + " 完全相同。"));
        }

        String body = client.buildChatRequestBody(messages);
        int used = ContextBudget.estimate(body);
        if (used >= budget.threshold(model) && budget.autoCompact()) {
            boolean shortened = false;
            for (int i = 1; i < messages.size(); i++) {
                Message message = messages.get(i);
                String text = message.getContent();
                if (!"tool".equals(message.getRole()) || text == null || text.length() <= 4096) continue;
                String brief = text.substring(0, 512) + "\n[中间内容已省略，完整结果见轨迹]\n" + text.substring(text.length() - 2048);
                messages.set(i, Message.fromTool(message.getTool_call_id(), brief));
                shortened = true;
            }
            if (shortened) {
                body = client.buildChatRequestBody(messages);
                used = ContextBudget.estimate(body);
                context.emitTrace(TraceEvent.of(TraceEvent.newId(), TraceEvent.Kind.LIFECYCLE, TraceEvent.Phase.COMPLETE,
                        "自动压缩请求上下文", "保留目标、工具调用配对及结果摘要，完整内容见轨迹。"));
            }
        }
        budget.used(used);
        if (used > budget.limit(model)) throw new ContextLimitException(budget.describe(model) + "，请缩小文件或工具输出范围");
        return body;
    }
}
