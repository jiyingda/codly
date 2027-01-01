package com.jiyingda.codly.cli;

import com.jiyingda.codly.core.ApprovalPolicy;
import com.jiyingda.codly.core.ChatSession;
import com.jiyingda.codly.core.ConversationRecord;
import com.jiyingda.codly.core.TaskProgress;
import com.jiyingda.codly.core.ToolEvent;
import com.jiyingda.codly.core.TraceEvent;
import com.jiyingda.codly.llm.AbstractLlmClient;
import com.jiyingda.codly.util.MarkdownRenderer;
import com.jiyingda.codly.util.TokenStats;
import org.jline.terminal.Terminal;
import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStringBuilder;
import org.jline.utils.AttributedStyle;
import org.jline.utils.Status;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.StringJoiner;

/** 单行状态栏展示当前操作。常规工具按轮汇总，审批与异常直接显示。 */
public final class CliDisplay implements AutoCloseable {
    private static final AttributedStyle ACCENT = AttributedStyle.DEFAULT.foreground(AttributedStyle.CYAN).bold();
    private static final AttributedStyle MUTED = AttributedStyle.DEFAULT.faint();
    private static final AttributedStyle WARNING = AttributedStyle.DEFAULT.foreground(AttributedStyle.YELLOW).bold();
    private final Terminal terminal;
    private final Status footer;
    private final boolean plain;
    private final StringBuilder answer = new StringBuilder();
    private final Map<String, Integer> completed = new LinkedHashMap<>();
    private final TokenStats stats = new TokenStats();
    private String workspace = "", model = "", policy = "", phase = "", steps = "";
    private boolean reasoning;

    public CliDisplay(Terminal terminal) {
        this.terminal = terminal;
        plain = terminal.getType().startsWith("dumb");
        footer = plain ? null : Status.getStatus(terminal);
    }

    public void welcome() {
        var title = new AttributedStringBuilder().style(ACCENT).append("Codly")
                .style(MUTED).append("  v" + CliOptions.VERSION);
        if (width() >= 30) title.append("    /help 帮助");
        if (width() >= 46) title.append("    /resume 历史");
        print(title.toAttributedString());
    }

    public void approvalHeading() {
        print(new AttributedString("\n【等待批准】", WARNING));
    }

    private int width() {
        int columns = terminal.getWidth();
        return columns > 0 ? Math.max(1, columns - 1) : 79;
    }

    private static String oneLine(String text) {
        return safe(text).replaceAll("\\s+", " ").strip();
    }

    private static String fit(String text, int columns) {
        var value = new AttributedString(text);
        if (value.columnLength() <= columns) return text;
        return value.columnSubSequence(0, Math.max(0, columns - 1)) + "…";
    }

    public synchronized void context(ChatSession session, ApprovalPolicy approval) {
        var root = session.getWorkspace();
        String folder = oneLine(Objects.toString(root.getFileName(), root.toString()));
        String name = oneLine(session.getModel());
        if (folder.equals(workspace) && name.equals(model) && approval.toString().equals(policy)) return;
        workspace = folder;
        model = name;
        policy = approval.toString();
        if (footer == null) line(idleStatus(width()));
        else update();
    }

    // 窄窗口优先保留批准策略，超长目录和模型名按实际显示列宽缩略。
    String idleStatus(int width) {
        int space = width - new AttributedString(policy).columnLength() - 3;
        if (space < 4) return policy;
        if (space < 14) return fit(workspace, space) + " · " + policy;
        String folder = fit(workspace, Math.min(32, space / 2));
        return folder + " · " + fit(model, space - new AttributedString(folder).columnLength() - 3) + " · " + policy;
    }

    public void historyRow(int index, ConversationRecord.Summary record) {
        int width = width();
        String date = DateTimeFormatter.ofPattern(width >= 52 ? "MM-dd HH:mm" : "MM-dd")
                .format(record.updatedAt().atZone(ZoneId.systemDefault()));
        String path = Objects.toString(record.workspace(), "");
        String folder = path.isBlank() ? "待绑定" : oneLine(path.substring(path.lastIndexOf('/') + 1));
        String id = width >= 62 ? "  " + oneLine(record.id().substring(0, Math.min(8, record.id().length()))) : "";
        String meta = date + "  " + fit(folder, Math.min(18, width / 4)) + id;
        String prefix = index + ". ";
        int metaWidth = new AttributedString(meta).columnLength();
        int space = width - prefix.length() - metaWidth - 2;
        if (space < 8) {
            line(fit(prefix + oneLine(record.title()), width));
            return;
        }
        String title = fit(oneLine(record.title()), space);
        var row = new AttributedStringBuilder().append(prefix).append(title);
        row.append(" ".repeat(width - row.columnLength() - metaWidth));
        print(row.style(MUTED).append(meta).toAttributedString());
    }

    public synchronized void phase(String text) {
        if (phase.equals(text)) return;
        phase = text;
        update();
    }

    private void update() {
        if (footer == null) return;
        int width = width();
        var row = new AttributedStringBuilder();
        if (phase.isEmpty()) {
            row.style(MUTED).append(idleStatus(width));
        } else {
            row.style(ACCENT).append(fit(oneLine(phase), width));
            if (!steps.isEmpty() && row.columnLength() + new AttributedString(steps).columnLength() + 3 <= width)
                row.style(MUTED).append(" · " + steps);
            if (row.columnLength() + 16 <= width && !phase.equals("等待批准") && !phase.equals("正在保存会话…"))
                row.style(MUTED).append("    Ctrl+C 停止");
        }
        footer.update(List.of(row.toAttributedString().columnSubSequence(0, width)));
    }

    public synchronized void begin() {
        answer.setLength(0);
        completed.clear();
        steps = "";
        reasoning = false;
        stats.reset();
        stats.markStart();
        phase("正在思考");
    }

    public synchronized void token(String token) {
        if (token.startsWith(AbstractLlmClient.USAGE_PREFIX)) {
            stats.readUsage(token.substring(AbstractLlmClient.USAGE_PREFIX.length()));
            return;
        }
        if (token.equals(AbstractLlmClient.REASONING_START)) { reasoning = true; phase("正在思考"); return; }
        if (token.equals(AbstractLlmClient.REASONING_END)) { reasoning = false; return; }
        stats.markFirstToken();
        stats.recordChunk();
        if (!reasoning) { answer.append(token); phase("正在生成回答"); }
    }

    private static String toolName(String name) {
        return switch (name) {
            case "read_file" -> "读取文件";
            case "list_directory" -> "浏览目录";
            case "search_file" -> "查找文件";
            case "grep" -> "搜索内容";
            case "edit_file" -> "编辑文件";
            case "write_file" -> "写入文件";
            case "update_plan" -> "更新计划";
            case "web_search" -> "联网搜索";
            default -> oneLine(name);
        };
    }

    public synchronized void tool(ToolEvent event, TaskProgress progress) {
        if (event.state() == ToolEvent.State.OUTPUT) return;
        String name = toolName(event.name());
        switch (event.state()) {
            case REQUESTED -> {
                answer.setLength(0);
                var plan = progress.snapshot();
                steps = plan.steps().isEmpty() ? "" : "步骤 " + plan.completed() + "/" + plan.steps().size();
                phase("执行中 · " + name);
                return;
            }
            case RETURNED -> completed.merge(name, 1, Integer::sum);
            case FAILED -> {
                String detail = oneLine(Objects.toString(event.result(), ""));
                line(fit("! " + name + " 失败  " + detail, Math.max(10, width() - 9)) + " · /trace");
            }
            case DENIED -> line(name + " · " + Objects.toString(event.result(), "已拒绝"));
            case CANCELLED -> line("已取消  " + name);
            case UNCHANGED -> line(name + " · 无变化");
            case RUNNING -> {
                String id = Objects.toString(event.result(), "").lines()
                        .filter(line -> line.startsWith("任务 ID：")).findFirst().orElse(name);
                line("后台运行  " + id + " · /tasks");
            }
        }
        phase("正在思考");
    }

    private void toolSummary() {
        if (completed.isEmpty()) return;
        var summary = new StringJoiner(" · ");
        completed.forEach((name, count) -> summary.add(count > 1 ? name + " ×" + count : name));
        String text = "✓ " + summary;
        if (new AttributedString(text).columnLength() + 9 > width()) {
            text = "✓ 完成 " + completed.values().stream().mapToInt(Integer::intValue).sum() + " 次调用";
        }
        print(new AttributedString(text + " · /trace", MUTED));
    }

    public synchronized String finish(boolean cancelled, Throwable error) {
        stats.markEnd();
        steps = "";
        toolSummary();
        String body = answer.toString();
        if (!body.isBlank()) {
            MarkdownRenderer markdown = new MarkdownRenderer();
            String text = markdown.process(safe(body)) + markdown.flush();
            terminal.writer().println(plain ? AttributedString.fromAnsi(text) : text);
            terminal.flush();
        }
        if (cancelled) line("已停止，可继续输入。");
        else if (error != null) line("请求失败：" + Objects.toString(error.getMessage(), "未知错误"));
        phase("");
        return body;
    }

    public synchronized void resetStats() { stats.reset(); }

    public synchronized void showStats() {
        if (stats.hasUsage() || stats.getChunkCount() > 0)
            line("上一轮  " + AttributedString.fromAnsi(stats.formatSummary()));
    }

    private void print(AttributedString text) {
        terminal.writer().println(plain ? text.toString() : text.toAnsi(terminal));
        terminal.flush();
    }

    public synchronized void line(String text) { terminal.writer().println(safe(text)); terminal.flush(); }

    public synchronized void trace(List<TraceEvent> events, String selection) {
        record Node(TraceEvent event, StringBuilder detail) { }
        Map<String, Node> nodes = new LinkedHashMap<>();
        for (TraceEvent event : events) {
            Node previous = nodes.get(event.id());
            StringBuilder detail = previous == null ? new StringBuilder() : previous.detail();
            detail.append(event.detail()); nodes.put(event.id(), new Node(event, detail));
        }
        if (nodes.isEmpty()) { line("当前对话暂无轨迹。"); return; }
        List<Node> list = new ArrayList<>(nodes.values());
        boolean all = "all".equalsIgnoreCase(selection);
        int selected = 0;
        if (selection != null && !selection.isBlank() && !all) {
            try { selected = Integer.parseInt(selection); }
            catch (NumberFormatException error) { line("用法：/trace [序号|all]"); return; }
            if (selected < 1 || selected > list.size()) { line("轨迹序号无效。"); return; }
        }
        for (int i = 0; i < list.size(); i++) {
            Node node = list.get(i); TraceEvent event = node.event();
            if (selected != 0 && selected != i + 1) continue;
            String time = DateTimeFormatter.ofPattern("HH:mm:ss").format(event.at().atZone(ZoneId.systemDefault()));
            int color = event.phase() == TraceEvent.Phase.FAILED ? AttributedStyle.RED : switch (event.kind()) {
                case MODEL_REQUEST -> AttributedStyle.BLUE;
                case THINKING -> AttributedStyle.MAGENTA;
                case TOOL, APPROVAL -> AttributedStyle.YELLOW;
                case MODEL_RESPONSE -> AttributedStyle.GREEN;
                default -> AttributedStyle.CYAN;
            };
            String title = (i + 1) + ". " + time + " [" + event.phase() + "] " + safe(event.title());
            print(new AttributedString(title, AttributedStyle.DEFAULT.foreground(color)));
            if (all || selected > 0) line(node.detail().toString());
        }
        if (!all && selected == 0) line("/trace <序号> 查看完整提示词、命令和结果；/trace all 查看全部。");
        terminal.flush();
    }
    public static String safe(String text) { return text.replace("\r", "").replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", ""); }
    @Override public synchronized void close() { if (footer != null) { footer.hide(); footer.close(); } }
}
