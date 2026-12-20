package com.jiyingda.codly.desktop;

import com.jiyingda.codly.core.TaskProgress;

import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.GridLayout;

/** 任务区分开呈现模型维护的计划、工具实际结果和当前预算。 */
final class ProgressView extends JPanel {
    private final JLabel phase = DesktopTheme.label("待开始", 16, DesktopTheme.TEXT, true);
    private final JLabel budget = DesktopTheme.label("", 12, DesktopTheme.MUTED, false);
    private final JProgressBar bar = new JProgressBar();
    private final JTextArea steps = area(14, DesktopTheme.TEXT);
    private final JTextArea records = area(13, DesktopTheme.MUTED);

    ProgressView() {
        super(new GridLayout(2, 1, 0, 12));
        setOpaque(false);
        JPanel title = new JPanel(new BorderLayout());
        title.setOpaque(false);
        title.add(phase, BorderLayout.CENTER);
        title.add(budget, BorderLayout.EAST);
        bar.setPreferredSize(new Dimension(0, 5));
        bar.setForeground(DesktopTheme.ACCENT);
        JPanel plan = card(title, steps);
        plan.add(bar, BorderLayout.SOUTH);
        add(plan);
        add(card(DesktopTheme.label("最近执行记录", 14, DesktopTheme.TEXT, true), records));
        showProgress(null);
    }

    private static JTextArea area(int size, Color color) {
        var area = new JTextArea();
        area.setEditable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setFont(DesktopTheme.font(size, false));
        area.setBackground(DesktopTheme.SURFACE);
        area.setForeground(color);
        return area;
    }

    private static JPanel card(javax.swing.JComponent header, JTextArea area) {
        JPanel card = DesktopTheme.rounded(DesktopTheme.SURFACE, DesktopTheme.LINE, 18);
        card.setLayout(new BorderLayout(0, 10));
        card.setBorder(DesktopTheme.padding(16, 18));
        card.add(header, BorderLayout.NORTH);
        var scroll = new JScrollPane(area);
        scroll.setBorder(null);
        card.add(scroll, BorderLayout.CENTER);
        return card;
    }

    void showProgress(TaskProgress progress) {
        var state = progress == null ? new TaskProgress().snapshot() : progress.snapshot();
        phase.setText(state.phase() + (state.steps().isEmpty() ? "" : "    " + state.completed() + " / " + state.steps().size()));
        budget.setText(progress == null ? "" : progress.budget());
        bar.setMaximum(Math.max(1, state.steps().size()));
        bar.setValue(state.completed());
        var text = new StringBuilder(state.goal().isBlank() ? "在输入框填写目标，点击「生成计划」开始只读规划。" : state.goal());
        if (!state.pending().isBlank()) text.append("\n\n待处理要求  ").append(state.pending());
        for (int i = 0; i < state.steps().size(); i++) {
            text.append(i == 0 ? "\n\n" : "\n").append(i < state.completed() ? "✓   " : i == state.completed() ? "→   " : "○   ")
                    .append(i + 1).append(".  ").append(state.steps().get(i));
        }
        if (!steps.getText().contentEquals(text)) {
            steps.setText(text.toString());
            steps.setCaretPosition(0);
        }
        String log = state.evidence().isEmpty() ? "工具执行后将在这里显示结果。" : String.join("\n\n", state.evidence());
        if (!records.getText().equals(log)) {
            records.setText(log);
            records.setCaretPosition(log.length());
        }
    }
}
