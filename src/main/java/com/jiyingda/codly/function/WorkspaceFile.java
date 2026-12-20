package com.jiyingda.codly.function;

import com.jiyingda.codly.core.ConversationContext;
import com.jiyingda.codly.core.ToolEvent;
import com.jiyingda.codly.core.ToolResult;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** 所有文件工具共用路径校验和实际写入入口。 */
final class WorkspaceFile {
    private static final int READ_LIMIT = 64 * 1024;
    private static final int WRITE_LIMIT = 256 * 1024;
    private final ConversationContext context;
    private final Path target;
    private final String relative;
    private Pending pending;
    private boolean preparing;

    private record Pending(String before, String content, boolean append, boolean existing, String action) {
        String preview(String path) {
            if (existing && before == null) return "原文件过大或非 UTF-8，无法预览差异或撤销。待写入内容：\n" + content;
            return com.jiyingda.codly.core.ChangeJournal.preview(path, before,
                    append && before != null ? before + content : content);
        }
    }

    static ToolResult approveAndExecute(ConversationContext ctx, FunctionCallApi tool, String json) {
        try {
            var args = com.alibaba.fastjson.JSON.parseObject(json);
            String path = args.getString("filePath");
            for (int attempt = 0; attempt < 3; attempt++) {
                WorkspaceFile file = new WorkspaceFile(ctx, path);
                file.preparing = true;
                ToolResult preparation = tool instanceof EditFileFunctionCall
                        ? file.edit(args.getString("oldText"), args.getString("newText"))
                        : file.write(args.getString("content"), args.getBooleanValue("append"));
                Pending plan = file.pending;
                if (plan == null) return preparation;
                var attributes = plan.existing() && plan.before() == null
                        ? Files.readAttributes(file.target, java.nio.file.attribute.BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)
                        : null;
                if (!ctx.confirm(tool.getName(), json, tool.confirmationSummary(json),
                        () -> plan.preview(file.relative), attempt > 0)) {
                    return new ToolResult(ToolEvent.State.DENIED, "用户拒绝执行此操作");
                }
                WorkspaceFile current = new WorkspaceFile(ctx, path);
                if (plan.existing() != current.exists()) continue;
                if (attributes != null) {
                    var now = Files.readAttributes(current.target, java.nio.file.attribute.BasicFileAttributes.class,
                            LinkOption.NOFOLLOW_LINKS);
                    if (now.size() != attributes.size() || !now.lastModifiedTime().equals(attributes.lastModifiedTime())
                            || !java.util.Objects.equals(now.fileKey(), attributes.fileKey())) continue;
                }
                if (plan.before() != null && (Files.size(current.target) > WRITE_LIMIT
                        || !plan.before().equals(Files.readString(current.target)))) continue;
                if (!ctx.canStartTool()) return new ToolResult(ToolEvent.State.CANCELLED, "有新的用户要求，取消原写入");
                return current.commit(plan.before(), plan.content(), plan.append(), plan.existing(), plan.action());
            }
            return ToolResult.failure("文件反复变化，已停止写入，请重新读取");
        } catch (IOException | RuntimeException error) {
            return ToolResult.failure("执行 " + tool.getName() + " 失败：" + error.getMessage());
        }
    }

    WorkspaceFile(ConversationContext context, String path) throws IOException {
        if (path == null || path.isBlank()) throw new IOException("未提供 filePath 参数");
        this.context = context;
        Path root = context.getStartupPath();
        target = root.resolve(path.trim()).normalize();
        if (!target.startsWith(root) || target.equals(root)) throw new IOException("不允许访问此路径：" + target);
        relative = root.relativize(target).toString();
        Path part = root;
        for (Path element : root.relativize(target)) {
            part = part.resolve(element);
            if (Files.isSymbolicLink(part)) throw new IOException("不允许访问符号链接：" + part);
        }
        if (exists() && !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("只能访问普通文件：" + target);
        }
    }

    private boolean exists() {
        return Files.exists(target, LinkOption.NOFOLLOW_LINKS);
    }

    ToolResult read() throws IOException {
        if (!exists()) return ToolResult.failure("文件不存在：" + target);
        if (Files.size(target) > READ_LIMIT) return ToolResult.failure("文件超过 64KB，请指定 startLine 和 endLine 分段读取：" + target);
        String text = Files.readString(target);
        if (text.indexOf(0) >= 0) return ToolResult.failure("疑似二进制文件，拒绝读取：" + target);
        return ToolResult.success(text);
    }

    ToolResult readLines(int start, int end) throws IOException {
        if (start < 1 || end < start || end - start >= 1000) return ToolResult.failure("行范围无效，每次最多读取 1000 行");
        if (!exists()) return ToolResult.failure("文件不存在：" + target);
        if (Files.size(target) > 16L * 1024 * 1024) return ToolResult.failure("分段读取仅支持 16MB 以内的文件");
        StringBuilder body = new StringBuilder();
        int line = 1;
        try (var reader = Files.newBufferedReader(target)) {
            for (int ch; line <= end && (ch = reader.read()) != -1;) {
                if (ch == 0) return ToolResult.failure("疑似二进制文件，拒绝读取：" + target);
                if (line >= start) body.append((char) ch);
                if (body.length() > READ_LIMIT) return ToolResult.failure("所选内容过大，请缩小行范围");
                if (ch == '\n') line++;
                if (context.cancellation().isCancelled()) return new ToolResult(ToolEvent.State.CANCELLED, "已取消读取");
            }
            if (body.isEmpty()) return ToolResult.failure("起始行超出文件范围");
            if (body.toString().getBytes(StandardCharsets.UTF_8).length > READ_LIMIT)
                return ToolResult.failure("所选内容超过 64KB，请缩小行范围");
            return ToolResult.success(body + (reader.read() == -1 ? "" : "\n[下一页 startLine=" + line + "]"));
        }
    }

    ToolResult edit(String oldText, String newText) throws IOException {
        if (oldText == null || oldText.isEmpty()) return ToolResult.failure("未提供 oldText 参数");
        if (newText == null) return ToolResult.failure("未提供 newText 参数");
        ToolResult input = read();
        if (input.state() != ToolEvent.State.RETURNED) return input;
        String before = input.text();
        int index = before.indexOf(oldText);
        if (index < 0) return ToolResult.failure("未找到要替换的文本，请检查 oldText 是否正确");
        if (before.indexOf(oldText, index + 1) >= 0) {
            return ToolResult.failure("oldText 在文件中出现了多次，请提供更多上下文以确保唯一匹配");
        }
        String after = before.substring(0, index) + newText + before.substring(index + oldText.length());
        return commit(before, after, false, true, "编辑");
    }

    ToolResult write(String content, boolean append) throws IOException {
        if (content == null) return ToolResult.failure("未提供 content 参数");
        boolean existing = exists();
        String before = null;
        if (existing && context.changes().enabled() && Files.size(target) <= WRITE_LIMIT) {
            try {
                before = Files.readString(target);
            } catch (java.nio.charset.CharacterCodingException ignored) {
                // 非 UTF-8 原文件仅记录写入操作，不生成错误的差异。
            }
        }
        return commit(before, content, append, existing, append ? "追加写入" : "写入");
    }

    private ToolResult commit(String before, String content, boolean append, boolean existing, String action)
            throws IOException {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > WRITE_LIMIT) return ToolResult.failure("写入内容过大，限制 256 KiB");
        String after = append && before != null ? before + content : content;
        if (after.equals(before) || existing && append && content.isEmpty()) {
            return new ToolResult(ToolEvent.State.UNCHANGED, "内容未变化：" + target);
        }
        if (context.cancellation().isCancelled()) return new ToolResult(ToolEvent.State.CANCELLED, "写入已取消");
        if (preparing) {
            pending = new Pending(before, content, append, existing, action);
            return ToolResult.success("待确认");
        }
        if (!existing) {
            Files.createDirectories(target.getParent());
            Files.write(target, bytes, StandardOpenOption.CREATE_NEW);
        } else {
            if (before != null && (Files.isSymbolicLink(target) || Files.size(target) > WRITE_LIMIT
                    || !before.equals(Files.readString(target)))) {
                return ToolResult.failure("文件已变化，请重新读取：" + target);
            }
            Files.write(target, bytes, LinkOption.NOFOLLOW_LINKS, StandardOpenOption.WRITE,
                    append ? StandardOpenOption.APPEND : StandardOpenOption.TRUNCATE_EXISTING);
        }
        if (context.changes().enabled()) {
            context.changes().record(context.toolId(), relative, before, existing && before == null ? null : after);
        }
        return ToolResult.success(action + "成功：" + target);
    }
}
