package com.jiyingda.codly.desktop;

import com.jiyingda.codly.core.ChangeJournal;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.util.concurrent.ExecutionException;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JList;
import javax.swing.JLabel;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultHighlighter;
import java.awt.Color;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTextArea;
import javax.swing.ListSelectionModel;
import javax.swing.SwingWorker;

/** 差异计算放在后台。切换轮次或会话后丢弃迟到的结果。 */
final class ChangesView extends JPanel {
    private final JComboBox<String> scope = new JComboBox<>();
    private final JList<String> files = new JList<>();
    private final JTextArea body = new JTextArea();
    private final JButton undoFile = DesktopTheme.button("撤销此文件", false);
    private final JButton undoTurn = DesktopTheme.button("撤销本轮", false);
    private java.util.function.BiConsumer<Integer, java.util.List<String>> undo;
    private final JButton rerun = DesktopTheme.button("重新验证", false);
    private java.util.function.Consumer<ChangeJournal.CheckResult> runCheck;
    private GitWorkspace workspace;
    private java.util.List<GitWorkspace.Entry> gitFiles;
    private boolean busy;
    private ChangeJournal journal;
    private ChangeJournal.Report report;
    private int lastTurn;
    private long generation;
    private long selection;
    private final JLabel summary = DesktopTheme.label("", 13, DesktopTheme.TEXT, true);

    ChangesView() {
        super(new BorderLayout(0, 8));
        setBorder(BorderFactory.createEmptyBorder(8, 12, 12, 12));
        JPanel header = new JPanel(new FlowLayout(FlowLayout.LEADING, 8, 0));
        setBackground(DesktopTheme.SURFACE);
        header.setOpaque(false);
        header.add(scope);
        JButton refresh = DesktopTheme.button("刷新", false);
        header.add(refresh);
        header.add(undoFile);
        header.add(undoTurn);
        header.add(rerun);
        scope.setName("changes.scope");
        rerun.addActionListener(e -> runCheck.accept(selectedCheck()));
        undoFile.addActionListener(e -> requestUndo(true));
        undoTurn.addActionListener(e -> requestUndo(false));
        JPanel top = new JPanel(new BorderLayout(0, 10));
        top.setOpaque(false);
        top.add(header, BorderLayout.NORTH);
        top.add(summary, BorderLayout.SOUTH);
        add(DesktopTheme.label("选择具体轮次可撤销文件工具的写入。验证命令可在「设置 → 验证」配置。", 12, DesktopTheme.MUTED, false),
                BorderLayout.SOUTH);
        add(top, BorderLayout.NORTH);
        files.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        files.setFixedCellHeight(36);
        files.setCellRenderer(new javax.swing.DefaultListCellRenderer() {
            @Override public java.awt.Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                                            boolean selected, boolean focused) {
                putClientProperty("html.disable", true);
                super.getListCellRendererComponent(list, value, index, selected, focused);
                setToolTipText(value.toString());
                setBorder(DesktopTheme.padding(6, 8));
                if (report != null && index > 0 && index <= report.files().size()) {
                    var file = report.files().get(index - 1);
                    String path = file.path();
                    setText(file.stats() + "   " + path.substring(path.lastIndexOf('/') + 1));
                }
                if (selected) {
                    setForeground(DesktopTheme.ACCENT);
                    setBackground(DesktopTheme.TINT);
                }
                return this;
            }
        });
        files.setName("changes.files");
        body.setName("changes.detail");
        body.setEditable(false);
        body.setBackground(DesktopTheme.SURFACE);
        body.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
        body.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));
        var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, new JScrollPane(files), new JScrollPane(body));
        split.getLeftComponent().setMinimumSize(new Dimension(80, 0));
        split.setDividerLocation(222);
        add(split, BorderLayout.CENTER);
        files.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting() && gitFiles != null && files.getSelectedIndex() >= 0) {
                showGitFile(gitFiles.get(files.getSelectedIndex()));
            } else if (!e.getValueIsAdjusting() && report != null) {
                updateButtons();
                int row = files.getSelectedIndex();
                selection++;
                if (row == 0) showText(report.details());
                else if (row > 0 && row <= report.files().size()) showDiff(report.files().get(row - 1));
                else if (row > 0) showCheck(report.checks().get(row - 1 - report.files().size()));
            }
        });
        refresh.addActionListener(e -> refresh());
        scope.addActionListener(e -> refresh());
        clear();
    }

    void configure(GitWorkspace git, java.util.function.Consumer<ChangeJournal.CheckResult> handler) {
        workspace = git;
        runCheck = handler;
    }

    private ChangeJournal.CheckResult selectedCheck() {
        if (report == null) return null;
        int i = files.getSelectedIndex() - report.files().size() - 1;
        return i < 0 || i >= report.checks().size() ? null : report.checks().get(i);
    }

    void onUndo(java.util.function.BiConsumer<Integer, java.util.List<String>> handler) {
        undo = handler;
        updateButtons();
    }

    void setBusy(boolean value) {
        busy = value;
        updateButtons();
    }

    private void updateButtons() {
        boolean ready = undo != null && !busy && report != null && !report.files().isEmpty()
                && scope.getSelectedIndex() > 0;
        var check = selectedCheck();
        rerun.setEnabled(!busy && runCheck != null && check != null && !"RUNNING".equals(check.state()));
        undoTurn.setEnabled(ready);
        int row = files.getSelectedIndex();
        undoFile.setEnabled(ready && row > 0 && row <= report.files().size());
    }

    private void requestUndo(boolean single) {
        int turn = lastTurn - scope.getSelectedIndex() + 1;
        var paths = single ? java.util.List.of(report.files().get(files.getSelectedIndex() - 1).path())
                : report.files().stream().map(ChangeJournal.FileDiff::path).distinct().toList();
        undo.accept(turn, paths);
    }

    void clear() {
        generation++;
        journal = null;
        selection++;
        summary.setText("");
        gitFiles = null;
        report = null;
        updateButtons();
        scope.removeAllItems();
        files.setListData(new String[0]);
        showText("暂无变更记录。文件工具执行后可在这里查看差异。");
    }

    void open(ChangeJournal changes, int selected) {
        open(changes, selected, null, null);
    }

    void openFile(ChangeJournal changes, int turn, String path) {
        open(changes, turn, path, null);
    }

    void openCheck(ChangeJournal changes, ChangeJournal.CheckResult check) {
        open(changes, check.turn(), null, check.id());
    }

    private void open(ChangeJournal changes, int selected, String path, String checkId) {
        clear();
        lastTurn = changes.turn();
        scope.addItem("当前会话");
        for (int i = lastTurn; i >= changes.firstTurn(); i--) scope.addItem("第 " + i + " 轮");
        int index = lastTurn - selected + 1;
        scope.setSelectedIndex(index > 0 && index < scope.getItemCount() ? index : 0);
        if (workspace != null) scope.addItem("Git 工作区");
        journal = changes;
        refresh(path, checkId);
    }

    private void refresh() { refresh(null, null); }

    private void refresh(String path, String checkId) {
        if (journal == null) return;
        int index = scope.getSelectedIndex();
        int turn = index == 0 ? 0 : lastTurn - index + 1;
        long ticket = ++generation;
        ChangeJournal source = journal;
        selection++;
        summary.setText("");
        gitFiles = null;
        report = null;
        updateButtons();
        files.setListData(new String[0]);
        showText("正在加载差异…");
        if (workspace != null && index == scope.getItemCount() - 1) {
            loadGit(ticket, workspace, source);
            return;
        }
        new SwingWorker<ChangeJournal.Report, Void>() {
            @Override protected ChangeJournal.Report doInBackground() { return source.report(turn, null); }
            @Override protected void done() {
                if (ticket != generation) return;
                try {
                    display(get());
                    if (path != null) {
                        for (int i = 0; i < report.files().size(); i++) {
                            if (path.equals(report.files().get(i).path())) {
                                files.setSelectedIndex(i + 1);
                                break;
                            }
                        }
                    } else if (checkId != null) {
                        for (int i = 0; i < report.checks().size(); i++) {
                            if (checkId.equals(report.checks().get(i).id())) {
                                files.setSelectedIndex(report.files().size() + 1 + i);
                                break;
                            }
                        }
                    }
                    files.ensureIndexIsVisible(files.getSelectedIndex());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    showText("无法读取变更：" + e.getCause().getMessage());
                }
            }
        }.execute();
    }

    private void loadGit(long ticket, GitWorkspace git, ChangeJournal source) {
        new SwingWorker<java.util.List<GitWorkspace.Entry>, Void>() {
            @Override protected java.util.List<GitWorkspace.Entry> doInBackground() throws Exception {
                return git.list(source.snapshot());
            }
            @Override protected void done() {
                if (ticket != generation) return;
                try {
                    gitFiles = get();
                    summary.setText("Git 工作区 · " + gitFiles.size() + " 项 · 只读");
                    files.setListData(gitFiles.stream().map(entry -> entry.area().label + "  " + entry.path()).toArray(String[]::new));
                    showText(gitFiles.isEmpty() ? "工作区干净" : "选择文件查看差异。已有改动指首次发送前该路径有变更。");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    showText("无法读取 Git 工作区：" + e.getCause().getMessage());
                }
            }
        }.execute();
    }

    private void showGitFile(GitWorkspace.Entry entry) {
        long ticket = ++selection;
        GitWorkspace git = workspace;
        showText("正在读取文件差异…");
        new SwingWorker<String, Void>() {
            @Override protected String doInBackground() throws Exception { return git.patch(entry); }
            @Override protected void done() {
                if (ticket != selection) return;
                try {
                    String patch = get();
                    summary.setText(entry.title());
                    showDiff(new ChangeJournal.FileDiff(entry.path(), null, null,
                            patch.isBlank() ? "差异已变化，请刷新" : patch));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    showText("无法读取差异：" + e.getCause().getMessage());
                }
            }
        }.execute();
    }

    void display(ChangeJournal.Report value) {
        report = value;
        summary.setText(report.summary());
        String[] names = new String[report.files().size() + report.checks().size() + 1];
        names[0] = "概览与验证";
        int row = 1;
        for (var file : report.files()) names[row++] = file.stats() + "  " + file.path();
        for (var check : report.checks()) names[row++] = "验证 · " + check.label() + "  " + check.command();
        files.setListData(names);
        files.setSelectedIndex(0);
    }

    private void showCheck(ChangeJournal.CheckResult check) {
        long ticket = selection;
        showText(check.details() + "\n\n正在读取日志…");
        new SwingWorker<String, Void>() {
            @Override protected String doInBackground() throws Exception { return check.logTail(); }
            @Override protected void done() {
                if (ticket != selection) return;
                try {
                    showText(check.details() + "\n\n" + get());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    showText(check.details() + "\n日志读取失败：" + e.getCause().getMessage());
                }
            }
        }.execute();
    }

    private void showDiff(ChangeJournal.FileDiff file) {
        showText(file.patch());
        var added = new DefaultHighlighter.DefaultHighlightPainter(new Color(0xD8F5E4));
        var removed = new DefaultHighlighter.DefaultHighlightPainter(new Color(0xFFE1E1));
        try {
            boolean hunk = false;
            for (int i = 2; i < body.getLineCount(); i++) {
                int start = body.getLineStartOffset(i);
                if (start >= file.patch().length()) break;
                if (file.patch().startsWith("@@", start)) hunk = true;
                if (!hunk) continue;
                char prefix = file.patch().charAt(start);
                if (prefix == '+' || prefix == '-') {
                    body.getHighlighter().addHighlight(start, body.getLineEndOffset(i), prefix == '+' ? added : removed);
                }
            }
        } catch (BadLocationException e) {
            body.getHighlighter().removeAllHighlights();
        }
    }

    private void showText(String text) {
        body.getHighlighter().removeAllHighlights();
        body.setText(text);
        body.setCaretPosition(0);
    }
}
