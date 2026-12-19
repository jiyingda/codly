package com.jiyingda.codly.desktop;

import com.jiyingda.codly.core.ChangeJournal;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/** 只读 Git 视图。归属标记只表示路径有交集，不推断每一行的作者。 */
final class GitWorkspace {
    enum Area {
        STAGED("已暂存"), LOCAL("未暂存"), NEW("未跟踪");
        final String label;
        Area(String label) { this.label = label; }
    }
    record Entry(Area area, String path, String source) {
        String title() { return area.label + "  " + path + "  ·  " + source; }
    }

    private final Path root;
    private volatile Set<String> initial;

    GitWorkspace(Path root) { this.root = root; }

    void capture() {
        try {
            initial = list(List.of()).stream().map(Entry::path).collect(Collectors.toUnmodifiableSet());
        } catch (IOException ignored) {
            initial = null; // 非 Git 项目也能继续正常对话。
        }
    }

    List<Entry> list(List<ChangeJournal.Edit> edits) throws IOException {
        Set<String> touched = new HashSet<>();
        for (var edit : edits) touched.add(edit.path());
        List<Entry> entries = new ArrayList<>();
        for (Area area : Area.values()) {
            String output = switch (area) {
                case STAGED -> git("diff", "--cached", "--relative", "--name-only", "--no-renames", "-z", "--", ".");
                case LOCAL -> git("diff", "--relative", "--name-only", "--no-renames", "-z", "--", ".");
                case NEW -> git("ls-files", "--others", "--exclude-standard", "-z", "--", ".");
            };
            for (String path : output.split("\0")) {
                if (path.isEmpty()) continue;
                boolean existed = initial != null && initial.contains(path);
                String source = touched.contains(path) ? (existed ? "已有改动 + 工具写入" : "有工具写入")
                        : existed ? "已有改动" : "来源待确认";
                entries.add(new Entry(area, path, source));
            }
        }
        return List.copyOf(entries);
    }

    String patch(Entry entry) throws IOException {
        String path = entry.path();
        return switch (entry.area()) {
            case STAGED -> git("diff", "--cached", "--relative", "--no-renames", "--no-color", "--", path);
            case LOCAL -> git("diff", "--relative", "--no-renames", "--no-color", "--", path);
            case NEW -> {
                Path target = root.resolve(path).normalize();
                if (!target.startsWith(root) || !target.toRealPath().equals(root.toRealPath().resolve(path))
                        || !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("不预览符号链接或工作区外文件");
                }
                try (var input = Files.newInputStream(target, LinkOption.NOFOLLOW_LINKS)) {
                    byte[] bytes = input.readNBytes(262145);
                    if (bytes.length > 262144) yield "文件超过 256 KiB，未加载内容";
                    String text = new String(bytes, StandardCharsets.UTF_8);
                    if (text.indexOf(0) >= 0 || !Arrays.equals(bytes, text.getBytes(StandardCharsets.UTF_8))) {
                        yield "二进制或非 UTF-8 文件";
                    }
                    yield ChangeJournal.preview(path, null, text);
                }
            }
        };
    }

    private String git(String... args) throws IOException {
        List<String> command = new ArrayList<>(List.of("git", "--no-optional-locks", "--literal-pathspecs",
                "-c", "core.fsmonitor=false", "-c", "core.quotePath=false"));
        command.add(args[0]);
        if ("diff".equals(args[0])) command.addAll(List.of("--no-ext-diff", "--no-textconv"));
        command.addAll(Arrays.asList(args).subList(1, args.length));
        ProcessBuilder builder = new ProcessBuilder(command).directory(root.toFile());
        builder.redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().keySet().removeAll(List.of("GIT_DIR", "GIT_WORK_TREE", "GIT_INDEX_FILE",
                "GIT_COMMON_DIR", "GIT_PREFIX", "GIT_OBJECT_DIRECTORY", "GIT_ALTERNATE_OBJECT_DIRECTORIES"));
        builder.environment().put("GIT_TERMINAL_PROMPT", "0");
        Process process = builder.start();
        try (var input = process.getInputStream()) {
            var timeout = java.util.concurrent.CompletableFuture.delayedExecutor(8, TimeUnit.SECONDS);
            timeout.execute(() -> { if (process.isAlive()) process.destroyForcibly(); });
            byte[] bytes = input.readNBytes(1048577);
            if (bytes.length > 1048576) throw new IOException("Git 输出超过 1 MiB，请缩小工作区范围");
            if (!process.waitFor(8, TimeUnit.SECONDS) || process.exitValue() != 0) {
                throw new IOException("无法查询 Git，请检查仓库和工作区权限");
            }
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Git 查询已取消", e);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}
