package com.jiyingda.codly.desktop;

import com.jiyingda.codly.core.ChangeJournal;
import com.jiyingda.codly.core.TaskProgress;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.Scrollable;
import javax.swing.text.DefaultCaret;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Rectangle;
import java.util.function.Consumer;

/** 计划进度由模型维护，验证结果独立读取实际命令记录。 */
final class ProgressView extends JPanel {
    private final JLabel phase = DesktopTheme.label("", 13, DesktopTheme.ACCENT, true);
    private final JLabel count = DesktopTheme.label("", 12, DesktopTheme.MUTED, false);
    private final JLabel budget = DesktopTheme.label("", 11, DesktopTheme.MUTED, false);
    private final JProgressBar bar = new JProgressBar();
    private final JTextArea steps = area(14, DesktopTheme.TEXT);
    private final JTextArea records = area(13, DesktopTheme.MUTED);
    private final JLabel result = DesktopTheme.label("", 12, DesktopTheme.MUTED, true);
    private final JTextArea command = area(13, DesktopTheme.TEXT);
    private final JButton log = DesktopTheme.toolbarButton("查看日志");
    private final JButton rerun = DesktopTheme.toolbarButton("重新验证");
    private ChangeJournal.CheckResult check;
    private final JScrollPane scroll;

    ProgressView(JPanel actions, Consumer<ChangeJournal.CheckResult> review,
                 Consumer<ChangeJournal.CheckResult> verify, Runnable showTrace) {
        super(new BorderLayout());
        setOpaque(false);
        Column column = new Column();
        column.setLayout(new BoxLayout(column, BoxLayout.Y_AXIS));
        column.setBackground(new Color(0xFCFCFE));
        column.setBorder(DesktopTheme.padding(0, 16));
        bar.setPreferredSize(new Dimension(0, 4));
        bar.setForeground(DesktopTheme.ACCENT);
        JPanel plan = section(phase, count, steps);
        plan.add(bar, BorderLayout.SOUTH);
        column.add(plan);
        actions.setAlignmentX(LEFT_ALIGNMENT);
        column.add(actions);
        JPanel verification = section(DesktopTheme.label("最近验证", 14, DesktopTheme.TEXT, true), result, command);
        JPanel buttons = new JPanel(new BorderLayout());
        buttons.setOpaque(false);
        log.addActionListener(e -> review.accept(check));
        rerun.addActionListener(e -> verify.accept(check));
        buttons.add(log, BorderLayout.WEST);
        buttons.add(rerun, BorderLayout.EAST);
        verification.add(buttons, BorderLayout.SOUTH);
        column.add(verification);
        JButton trace = DesktopTheme.toolbarButton("轨迹 →");
        trace.addActionListener(e -> showTrace.run());
        JPanel recent = section(DesktopTheme.label("最近执行记录", 14, DesktopTheme.TEXT, true), trace, records);
        recent.add(budget, BorderLayout.SOUTH);
        column.add(recent);
        scroll = DesktopTheme.scroll(column, column.getBackground());
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        add(scroll);
    }

    private static JTextArea area(int size, Color color) {
        JTextArea area = new JTextArea();
        area.setEditable(false);
        ((DefaultCaret) area.getCaret()).setUpdatePolicy(DefaultCaret.NEVER_UPDATE);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setFont(DesktopTheme.font(size, false));
        area.setBorder(null);
        area.setMargin(new java.awt.Insets(0, 0, 0, 0));
        area.setOpaque(false);
        area.setForeground(color);
        return area;
    }

    private static JPanel section(JLabel title, JComponent right, JTextArea body) {
        JPanel section = new JPanel(new BorderLayout(0, 10)) {
            @Override public Dimension getMaximumSize() {
                return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
            }
        };
        section.setOpaque(false);
        section.setAlignmentX(LEFT_ALIGNMENT);
        section.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, DesktopTheme.LINE), DesktopTheme.padding(15, 0)));
        JPanel header = new JPanel(new BorderLayout(4, 0));
        header.setOpaque(false);
        header.add(title, BorderLayout.CENTER);
        header.add(right, BorderLayout.EAST);
        section.add(header, BorderLayout.NORTH);
        section.add(body, BorderLayout.CENTER);
        return section;
    }

    void showProgress(TaskProgress progress, ChangeJournal.CheckResult latest, boolean busy) {
        var state = progress == null ? new TaskProgress().snapshot() : progress.snapshot();
        phase.setText(state.phase());
        phase.setToolTipText(state.phase());
        count.setText(state.steps().isEmpty() ? "" : state.completed() + " / " + state.steps().size());
        budget.setText(progress == null ? "" : progress.budget());
        budget.setToolTipText(budget.getText());
        bar.setVisible(!state.steps().isEmpty());
        bar.setMaximum(Math.max(1, state.steps().size()));
        bar.setValue(state.completed());
        var text = new StringBuilder(state.goal().isBlank() ? "在输入框填写目标，点击「生成计划」开始只读规划。" : state.goal());
        if (!state.pending().isBlank()) text.append("\n\n待处理要求  ").append(state.pending());
        for (int i = 0; i < state.steps().size(); i++) {
            text.append("\n\n").append(i < state.completed() ? "✓   " : i == state.completed() ? "→   " : "○   ")
                    .append(i + 1).append(".  ").append(state.steps().get(i));
        }
        if (!steps.getText().contentEquals(text)) steps.setText(text.toString());
        check = latest;
        result.setText(check == null ? "未运行" : check.label());
        result.setForeground(check == null ? DesktopTheme.MUTED : !check.stale() && "COMPLETED".equals(check.state())
                ? DesktopTheme.GREEN : DesktopTheme.AMBER);
        String details = check == null ? "尚无验证记录" : check.command() + "\n第 " + check.turn() + " 轮"
                + (check.exitCode() == null ? "" : " · 退出码 " + check.exitCode())
                + (check.durationMillis() == null ? "" : " · " + check.durationMillis() + " ms");
        if (!command.getText().equals(details)) command.setText(details);
        log.setEnabled(!busy);
        log.setVisible(check != null);
        rerun.setVisible(check != null);
        rerun.setEnabled(!busy && check != null && !"RUNNING".equals(check.state()));
        var entries = state.evidence();
        var lines = new StringBuilder();
        for (int i = entries.size() - 1; i >= 0; i--) {
            if (!lines.isEmpty()) lines.append("\n\n");
            String entry = entries.get(i);
            int newline = entry.indexOf('\n');
            int end = Math.min(80, newline < 0 ? entry.length() : newline);
            lines.append(entry, 0, end);
            if (end < entry.length()) lines.append("…");
        }
        if (lines.isEmpty()) lines.append("工具执行后将在这里显示结果。");
        if (!records.getText().contentEquals(lines)) records.setText(lines.toString());
    }

    void scrollToTop() { scroll.getVerticalScrollBar().setValue(0); }

    private static final class Column extends JPanel implements Scrollable {
        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle r, int orientation, int direction) { return 18; }
        @Override public int getScrollableBlockIncrement(Rectangle r, int orientation, int direction) { return Math.max(18, r.height - 18); }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }
}
