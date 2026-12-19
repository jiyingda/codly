package com.jiyingda.codly.desktop;

import com.jiyingda.codly.context.ProjectContext;
import com.jiyingda.codly.core.ChatSession;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Window;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/** 仅在草稿中插入可编辑的 @ 引用，发送时由会话重新校验并读取。 */
final class FilePicker extends JDialog {
    private final ProjectContext project;
    private final JTextField search = new JTextField();
    private final JTextField range = new JTextField(10);
    private final JList<String> paths = new JList<>();
    private final JTextArea preview = textArea();
    private final JLabel status = DesktopTheme.label("正在读取项目文件…", 12, DesktopTheme.MUTED, false);
    private final JButton add = DesktopTheme.button("添加到输入框", true);
    private final Timer debounce = new Timer(200, event -> preview());
    private List<String> index = List.of();
    private int generation;
    private String token;
    private boolean loadingContext;

    FilePicker(Window owner, Path workspace, ChatSession session, List<Path> dropped, Consumer<String> insert) {
        super(owner, "添加文件与查看上下文", ModalityType.DOCUMENT_MODAL);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        project = new ProjectContext(workspace, Path.of(System.getProperty("user.home"), ".codly"));
        JPanel panel = new JPanel(new BorderLayout(8, 10));
        panel.setBorder(DesktopTheme.padding(14, 16));
        JPanel filters = new JPanel(new BorderLayout(8, 0));
        search.setName("files.search");
        range.setName("files.range");
        search.putClientProperty("JTextField.placeholderText", "按文件名或路径搜索");
        range.putClientProperty("JTextField.placeholderText", "如 10-30");
        filters.add(search, BorderLayout.CENTER);
        JPanel options = new JPanel(new FlowLayout(FlowLayout.TRAILING, 6, 0));
        options.add(new JLabel("行范围（留空全文）"));
        options.add(range);
        filters.add(options, BorderLayout.EAST);
        panel.add(filters, BorderLayout.NORTH);
        paths.setName("files.paths");
        paths.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        paths.setFixedCellHeight(28);
        preview.setName("files.preview");
        var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, new JScrollPane(paths), new JScrollPane(preview));
        split.setDividerLocation(265);
        panel.add(split, BorderLayout.CENTER);
        JPanel footer = new JPanel(new BorderLayout(6, 0));
        status.setPreferredSize(new Dimension(100, 24));
        footer.add(status, BorderLayout.CENTER);
        add.setEnabled(false);
        add.addActionListener(e -> {
            if (token != null) {
                insert.accept(token);
                if (!dropped.isEmpty() && index.size() > 1) {
                    String selected = paths.getSelectedValue();
                    index = index.stream().filter(path -> !path.equals(selected)).toList();
                    search.setText("");
                    filter();
                } else dispose();
            }
        });
        footer.add(add, BorderLayout.EAST);
        panel.add(footer, BorderLayout.SOUTH);
        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab(dropped.isEmpty() ? "项目文件" : "拖入的文件", panel);
        JTextArea info = textArea();
        info.setLineWrap(true);
        info.setText("正在读取上下文…");
        tabs.addTab("上下文与规则", new JScrollPane(info));
        tabs.addChangeListener(e -> {
            if (tabs.getSelectedIndex() == 1 && !loadingContext) {
                loadingContext = true;
                load(session::desktopContext, value -> showText(info, value), error -> showText(info, error));
            }
        });
        setContentPane(tabs);
        setSize(820, 550);
        setMinimumSize(new Dimension(580, 370));
        setLocationRelativeTo(owner);
        debounce.setRepeats(false);
        paths.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                range.setText("");
                invalidatePreview();
            }
        });
        watch(search, this::filter);
        watch(range, this::invalidatePreview);
        load(() -> {
            if (dropped.isEmpty()) return project.files().list(true);
            return dropped.stream().map(path -> workspace.relativize(path.toAbsolutePath().normalize()).toString())
                    .distinct().toList();
        }, values -> { index = values; filter(); }, this::message);
    }

    private static JTextArea textArea() {
        JTextArea text = new JTextArea();
        text.setEditable(false);
        text.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
        text.setBorder(DesktopTheme.padding(10, 10));
        return text;
    }

    private static void watch(JTextField field, Runnable changed) {
        field.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { changed.run(); }
            public void removeUpdate(DocumentEvent e) { changed.run(); }
            public void changedUpdate(DocumentEvent e) { changed.run(); }
        });
    }

    private void filter() {
        String query = search.getText().strip().toLowerCase(Locale.ROOT);
        String[] matches = index.stream().filter(p -> p.toLowerCase(Locale.ROOT).contains(query))
                .limit(500).toArray(String[]::new);
        paths.setListData(matches);
        if (matches.length > 0) paths.setSelectedIndex(0);
        else { invalidatePreview(); message("没有匹配的文件"); }
    }

    private void invalidatePreview() {
        generation++;
        token = null;
        add.setEnabled(false);
        preview.setText("");
        debounce.stop();
        if (paths.getSelectedValue() != null) {
            message("正在读取预览…");
            debounce.restart();
        }
    }

    static ProjectContext.Reference reference(ProjectContext project, String path, String range) {
        if (!range.isBlank() && !range.matches("[0-9]+(-[0-9]+)?")) {
            throw new IllegalArgumentException("请输入行号或范围，例如 10-30");
        }
        String token = "@\"" + path + "\"" + (range.isBlank() ? "" : "#" + range);
        var refs = project.references(token);
        if (refs.size() != 1 || !refs.get(0).path().equals(path) || !refs.get(0).token().equals(token)
                || path.contains("\n") || path.contains("\r")) {
            throw new IllegalArgumentException("文件名无法准确转换为引用");
        }
        return refs.get(0);
    }

    private void preview() {
        int revision = generation;
        String path = paths.getSelectedValue();
        String lines = range.getText().strip();
        if (path == null) return;
        load(() -> {
            var ref = reference(project, path, lines);
            return new Preview(ref.token(), project.attachmentText(ref));
        }, value -> {
            if (revision != generation) return;
            token = value.token();
            showText(preview, value.text());
            message(token + "  ·  " + value.text().length() + " 字符");
            add.setEnabled(true);
        }, error -> { if (revision == generation) message(error); });
    }

    private record Preview(String token, String text) {}

    private static void showText(JTextArea area, String text) {
        area.setText(text);
        area.setCaretPosition(0);
    }

    private void message(String text) {
        status.setText(text);
        status.setToolTipText(text);
    }

    private <T> void load(Callable<T> task, Consumer<T> success, Consumer<String> failure) {
        new SwingWorker<T, Void>() {
            @Override protected T doInBackground() throws Exception { return task.call(); }
            @Override protected void done() {
                if (!isDisplayable()) return;
                try { success.accept(get()); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                catch (ExecutionException e) { failure.accept(e.getCause().getMessage()); }
            }
        }.execute();
    }

    @Override public void dispose() {
        debounce.stop();
        super.dispose();
    }
}
