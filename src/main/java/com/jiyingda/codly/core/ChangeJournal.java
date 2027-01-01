package com.jiyingda.codly.core;

import com.github.difflib.DiffUtils;
import com.github.difflib.UnifiedDiffUtils;
import com.jiyingda.codly.task.TaskManager;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 当前活动会话的文件工具记录。撤销前核对记录和磁盘内容。 */
public final class ChangeJournal {
    public record Edit(int turn, String toolId, String path, String before, String after, long createdAt) {
        public Edit(int turn, String toolId, String path, String before, String after) {
            this(turn, toolId, path, before, after, System.currentTimeMillis());
        }

        Edit withoutContent() { return new Edit(turn, toolId, path, null, null, createdAt); }
    }
    public record SavedCheck(int turn, int revision, String id, String command, String state,
                             Integer exitCode, Long durationMillis) {}

    private record Check(int turn, int revision, String id, TaskManager tasks, SavedCheck saved) {
        CheckResult snapshot(int currentRevision) {
            if (saved != null) {
                String log = "历史日志不可用";
                String state = "RUNNING".equals(saved.state()) ? "INTERRUPTED" : saved.state();
                if (tasks != null) {
                    var job = tasks.status(id);
                    log = (String) job.get("logFile");
                    if ("RUNNING".equals(saved.state())) state = (String) job.get("state");
                }
                return new CheckResult(turn, revision, saved.command(), state, true, saved.exitCode(), log,
                        id, tasks, saved.durationMillis());
            }
            var status = tasks.status(id);
            return new CheckResult(turn, revision, (String) status.get("command"), (String) status.get("state"),
                    revision != currentRevision, (Integer) status.get("exitCode"), (String) status.get("logFile"),
                    id, tasks, tasks.durationMillis(id));
        }
    }

    public record CheckResult(int turn, int revision, String command, String state, boolean stale,
                              Integer exitCode, String logFile, String id, TaskManager tasks, Long durationMillis) {
        public String label() {
            String result = switch (state) {
                case "COMPLETED" -> "通过";
                case "RUNNING" -> "运行中";
                case "TIMED_OUT" -> "超时";
                case "CANCELLED", "STOPPED", "INTERRUPTED" -> "已停止";
                default -> "失败";
            };
            return stale ? "已过期（" + result + "）" : result;
        }

        public String details() {
            return "第 " + turn + " 轮 · " + label() + (exitCode == null ? "" : " · 退出码 " + exitCode)
                    + (durationMillis == null ? "" : " · " + durationMillis + " ms")
                    + " · 文件版本 " + revision
                    + "\n" + command + "\n日志：" + logFile
                    + (stale ? "\n代码已更新，需重新验证。" : "");
        }

        public String logTail() throws java.io.IOException {
            if (tasks == null) return "历史任务日志不可用";
            return tasks.tail(id, 16000);
        }
    }

    public record FileDiff(String path, Integer added, Integer removed, String patch) {
        public String stats() { return added == null ? "行数未统计" : "+" + added + " -" + removed; }
    }
    public record Report(List<FileDiff> files, List<CheckResult> checks) {
        public String summary() {
            int added = files.stream().filter(f -> f.added() != null).mapToInt(FileDiff::added).sum();
            int removed = files.stream().filter(f -> f.added() != null).mapToInt(FileDiff::removed).sum();
            Map<String, CheckResult> latest = new LinkedHashMap<>();
            for (var check : checks) latest.put(check.command(), check);
            long passed = latest.values().stream().filter(c -> !c.stale() && "COMPLETED".equals(c.state())).count();
            String status = checks.isEmpty() ? "无验证记录" : "最近验证通过 " + passed + "/" + latest.size();
            return "文件工具变更 " + files.stream().map(FileDiff::path).distinct().count()
                    + " 个文件  +" + added + " -" + removed
                    + (files.stream().anyMatch(f -> f.added() == null) ? "（部分未统计）" : "") + "  ·  " + status;
        }

        public String details() {
            StringBuilder text = new StringBuilder(summary());
            for (var check : checks) text.append("\n\n").append(check.details());
            return text.toString();
        }
    }

    private final List<Edit> edits = new ArrayList<>();
    private final List<Check> checks = new ArrayList<>();
    private boolean enabled;
    private int turn;
    private int revision;
    private int characters;
    private int previousTurns;
    private int oldestSnapshot;
    private int retentionDays;

    public synchronized void setRetentionDays(int days) {
        if (days < 0 || days > 3650) throw new IllegalArgumentException("检查点保留天数应为 0–3650");
        retentionDays = days;
        expire();
    }

    private void expire() {
        if (retentionDays == 0) return;
        long cutoff = System.currentTimeMillis() - java.time.Duration.ofDays(retentionDays).toMillis();
        for (int i = oldestSnapshot; i < edits.size(); i++) {
            Edit edit = edits.get(i);
            if (edit.after() != null && edit.createdAt() > 0 && edit.createdAt() <= cutoff) {
                characters -= size(edit);
                edits.set(i, edit.withoutContent());
            }
        }
    }

    public synchronized void enable() { enabled = true; }
    public synchronized boolean enabled() { return enabled; }

    public synchronized void reset(int previousTurns) {
        edits.clear();
        checks.clear();
        turn = this.previousTurns = previousTurns;
        oldestSnapshot = 0;
        characters = revision = 0;
    }

    public synchronized void begin() { turn++; }
    public synchronized String currentSummary() {
        long count = edits.stream().filter(edit -> edit.turn() == turn).map(Edit::path).distinct().count();
        List<String> states = checks.stream().filter(check -> check.turn() == turn)
                .map(check -> check.snapshot(revision).label()).distinct().toList();
        return "第 " + turn + " 轮 · 写入 " + count + " 个文件 · "
                + (states.isEmpty() ? "无验证记录" : "验证 " + String.join("、", states));
    }

    public synchronized boolean hasCurrent() {
        return !edits.isEmpty() && edits.get(edits.size() - 1).turn() == turn
                || !checks.isEmpty() && checks.get(checks.size() - 1).turn() == turn;
    }
    public synchronized int turn() { return turn; }
    public synchronized int firstTurn() { return previousTurns + 1; }

    public synchronized void record(String toolId, String path, String before, String after) {
        revision++;
        Edit edit = new Edit(turn, toolId, path, before, after);
        edits.add(edit);
        characters += size(edit);
        trim();
    }

    private void trim() {
        expire();
        while (characters > 4 * 1024 * 1024) {
            Edit oldest = edits.get(oldestSnapshot);
            edits.set(oldestSnapshot++, oldest.withoutContent());
            characters -= size(oldest);
        }
    }

    public synchronized List<Edit> snapshot() {
        expire();
        return List.copyOf(edits);
    }

    public synchronized void restore(int turns, List<Edit> history) {
        reset(turns);
        for (Edit edit : history) {
            if (edit.turn() < 1 || edit.turn() > turns) continue;
            previousTurns = Math.min(previousTurns, edit.turn() - 1);
            edits.add(edit);
            characters += size(edit);
        }
        trim();
    }

    public record UndoResult(List<String> restored, List<String> conflicts) {
        public String message() {
            String result = restored.isEmpty() ? "未恢复任何文件" : "已恢复：" + String.join("、", restored);
            return conflicts.isEmpty() ? result : result + "\n已保留以下文件：\n" + String.join("\n", conflicts);
        }
    }

    /** 仅恢复所选轮次的连续写入。存在中间编辑时整文件跳过。 */
    public synchronized UndoResult undo(Path root, int selected, List<String> paths) {
        if (selected <= previousTurns || selected > turn) throw new IllegalArgumentException("此轮无可用检查点");
        return restorePaths(root, selected, paths, false);
    }

    public synchronized List<String> pathsAfter(int completedTurn) {
        if (completedTurn < 1 || completedTurn >= turn) return List.of();
        return edits.stream().filter(e -> e.turn() > completedTurn).map(Edit::path).distinct().toList();
    }

    /** 恢复到选中答复完成时。先核对每个文件在所有后续轮次的完整写入链，再一次性恢复该文件。 */
    public synchronized UndoResult rewindFiles(Path root, int completedTurn, List<String> approvedPaths) {
        if (completedTurn < 1 || completedTurn >= turn) throw new IllegalArgumentException("请选择之前的答复");
        return restorePaths(root, completedTurn + 1, approvedPaths, true);
    }

    private UndoResult restorePaths(Path root, int selected, List<String> paths, boolean acrossTurns) {
        expire();
        List<String> restored = new ArrayList<>();
        List<String> conflicts = new ArrayList<>();
        for (String path : paths.stream().distinct().toList()) {
            try {
                List<Edit> chain = edits.stream().filter(e -> e.path().equals(path) && e.turn() >= selected).toList();
                if (chain.isEmpty() || (!acrossTurns && chain.get(0).turn() != selected)) throw new IOException("检查点不存在");
                String expected = chain.get(0).before();
                for (Edit edit : chain) {
                    if (!acrossTurns && edit.turn() != selected) throw new IOException("后续轮次已修改，请先撤销后续变更");
                    if (edit.after() == null) throw new IOException("快照已过期、已释放或未记录");
                    if (!Objects.equals(expected, edit.before())) throw new IOException("写入之间有其他编辑");
                    expected = edit.after();
                }
                restoreFile(root, path, expected, chain.get(0).before());
                characters -= chain.stream().mapToInt(ChangeJournal::size).sum();
                edits.removeAll(chain);
                oldestSnapshot = 0;
                revision++;
                restored.add(path);
            } catch (IOException | RuntimeException error) {
                conflicts.add(path + " · " + error.getMessage());
            }
        }
        return new UndoResult(List.copyOf(restored), List.copyOf(conflicts));
    }

    private static void restoreFile(Path root, String path, String expected, String before) throws IOException {
        Path relative = Path.of(path);
        if (relative.isAbsolute() || !relative.equals(relative.normalize()) || relative.startsWith("..")
                || path.isBlank() || Files.isSymbolicLink(root)) throw new IOException("检查点路径无效");
        Path target = root;
        for (Path name : relative) {
            target = target.resolve(name);
            if (Files.isSymbolicLink(target)) throw new IOException("路径含符号链接");
        }
        verify(target, expected);
        if (before == null) {
            Files.delete(target);
            return;
        }
        Path temporary = Files.createTempFile(target.getParent(), ".codly-restore-", ".tmp");
        try {
            Files.writeString(temporary, before);
            if (Files.getFileAttributeView(target, java.nio.file.attribute.PosixFileAttributeView.class) != null) {
                Files.setPosixFilePermissions(temporary, Files.getPosixFilePermissions(target));
            }
            verify(target, expected);
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void verify(Path target, String expected) throws IOException {
        if (!Files.isRegularFile(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                || Files.size(target) != expected.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                || !Files.readString(target).equals(expected)) throw new IOException("文件已被修改或移除");
    }

    private static int size(Edit edit) {
        return Objects.toString(edit.before(), "").length() + Objects.toString(edit.after(), "").length();
    }

    synchronized boolean canRerun(CheckResult selected) {
        boolean found = false;
        for (Check check : checks) {
            var current = check.snapshot(revision);
            if (!current.command().equals(selected.command())) continue;
            if ("RUNNING".equals(current.state())) return false;
            if (current.id().equals(selected.id())) found = true;
        }
        return found;
    }

    public synchronized void check(String id, TaskManager tasks) {
        checks.add(new Check(turn, revision, id, tasks, null));
    }

    public synchronized CheckResult latestCheck() {
        return checks.isEmpty() ? null : checks.get(checks.size() - 1).snapshot(revision);
    }

    public synchronized List<SavedCheck> savedChecks() {
        return checks.stream().map(check -> check.snapshot(revision))
                .map(c -> new SavedCheck(c.turn(), c.revision(), c.id(), c.command(), c.state(), c.exitCode(), c.durationMillis()))
                .toList();
    }

    /** 恢复时只信任本地任务目录中的匹配记录。旧报告不能证明当前工作区仍通过。 */
    synchronized void restoreChecks(List<SavedCheck> history, TaskManager tasks, Path workspace) {
        for (var c : history) {
            if (c.turn() < 1 || c.turn() > turn || c.id() == null || c.command() == null || c.state() == null) continue;
            TaskManager source = null;
            try {
                var job = tasks.status(c.id());
                if (workspace.toString().equals(job.get("workspace")) && c.command().equals(job.get("command"))) source = tasks;
            } catch (IllegalArgumentException ignored) { }
            checks.add(new Check(c.turn(), c.revision(), c.id(), source, c));
            previousTurns = Math.min(previousTurns, c.turn() - 1);
            revision = Math.max(revision, c.revision());
        }
    }

    /** 0 表示当前活动会话，正数表示指定轮次。遇到外部编辑时分段展示。 */
    public Report report(int selected, String path) {
        List<Edit> snapshot;
        List<CheckResult> results = new ArrayList<>();
        synchronized (this) {
            if (selected < 0 || selected > turn || (selected > 0 && selected <= previousTurns)) {
                throw new IllegalArgumentException("此轮变更记录不可用");
            }
            snapshot = snapshot();
            for (Check check : checks) {
                if (selected != 0 && check.turn() != selected) continue;
                results.add(check.snapshot(revision));
            }
        }
        List<Edit> segments = new ArrayList<>();
        Map<String, Integer> last = new LinkedHashMap<>();
        for (Edit edit : snapshot) {
            if (selected != 0 && edit.turn() != selected || path != null && !edit.path().equals(path)) continue;
            Integer index = last.get(edit.path());
            if (index != null && edit.before() != null && edit.after() != null
                    && edit.before().equals(segments.get(index).after())) {
                Edit first = segments.get(index);
                segments.set(index, new Edit(edit.turn(), edit.toolId(), edit.path(), first.before(), edit.after()));
            } else {
                last.put(edit.path(), segments.size());
                segments.add(edit);
            }
        }
        var files = segments.stream().filter(edit -> edit.after() == null || !edit.after().equals(edit.before()))
                .map(ChangeJournal::diff).toList();
        return new Report(files, List.copyOf(results));
    }

    private static List<String> lines(String text) {
        if (text == null || text.isEmpty()) return List.of();
        return List.of(text.split("(?<=\\n)"));
    }

    public static String preview(String path, String before, String after) {
        return diff(new Edit(0, null, path, before, after)).patch();
    }

    private static FileDiff diff(Edit edit) {
        if (edit.after() == null) return new FileDiff(edit.path(), null, null,
                "文件较大、非 UTF-8 或快照已过期、已释放，仅保留写入记录。");
        List<String> before = lines(edit.before());
        List<String> after = lines(edit.after());
        String from = edit.before() == null ? "/dev/null" : "a/" + edit.path();
        String to = "b/" + edit.path();
        // 大规模完全替换时避免 Myers 在高编辑距离下消耗过多内存。
        if ((long) before.size() * after.size() > 4_000_000 || before.size() + after.size() > 6000) {
            return new FileDiff(edit.path(), null, null, "文件过大，省略逐行差异和未计算的行数");
        }
        var patch = DiffUtils.diff(before, after);
        int added = 0, removed = 0;
        for (var delta : patch.getDeltas()) {
            added += delta.getTarget().size();
            removed += delta.getSource().size();
        }
        StringBuilder body = new StringBuilder();
        for (String line : UnifiedDiffUtils.generateUnifiedDiff(from, to, before, patch, 3)) {
            body.append(line);
            if (!line.endsWith("\n")) {
                body.append('\n');
                if (!(line.startsWith("--- ") || line.startsWith("+++ ") || line.startsWith("@@"))) {
                    body.append("\\ No newline at end of file\n");
                }
            }
        }
        if (body.isEmpty()) body.append("新增空文件：").append(edit.path());
        return new FileDiff(edit.path(), added, removed, body.toString());
    }
}
