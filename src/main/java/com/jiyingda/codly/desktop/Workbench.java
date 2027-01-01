/**
 * @(#)Workbench.java, Jan 01, 2027.
 *
 * Copyright 2027 yuanfudao.com. All rights reserved.
 * FENBI.COM PROPRIETARY/CONFIDENTIAL. Use is subject to license terms.
 */
package com.jiyingda.codly.desktop;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JLayeredPane;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.util.EnumMap;

/**
 * 对话与审查共用输入区。窄窗口将任务或轨迹覆盖在消息上，始终露出输入和停止操作。
 * @author jiyingda
 */
final class Workbench extends JPanel {
    private static final int DOCK_WIDTH = 952;

    enum View {
        CHAT("对话"), TASK("任务"), CHANGES("变更"), TRACE("轨迹");
        final String title;
        View(String title) { this.title = title; }
    }

    private final EnumMap<View, JButton> navigation = new EnumMap<>(View.class);
    private final CardLayout pages = new CardLayout();
    private final JPanel page = new JPanel(pages);
    private final CardLayout panels = new CardLayout();
    private final JPanel detail = new JPanel(panels);
    private final JPanel center = new JPanel(new BorderLayout());
    private final JLabel heading = DesktopTheme.label("", 15, DesktopTheme.TEXT, true);
    private final JPanel inspector = new JPanel(new BorderLayout());
    private View selected = View.CHAT;

    Workbench(JButton toggle, JLabel title, JComponent chat, JComponent composer,
              JComponent changes, JComponent task, JComponent trace) {
        super(new BorderLayout());
        JPanel header = new JPanel(new BorderLayout(10, 0));
        header.setBackground(DesktopTheme.SURFACE);
        header.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, DesktopTheme.LINE), DesktopTheme.padding(10, 16)));
        header.add(toggle, BorderLayout.WEST);
        header.add(title, BorderLayout.CENTER);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        actions.setOpaque(false);
        for (View view : View.values()) {
            JButton button = DesktopTheme.toolbarButton(view.title);
            button.setName("view." + view.name().toLowerCase(java.util.Locale.ROOT));
            button.setPreferredSize(new Dimension(66, 34));
            button.addActionListener(e -> select(selected == view ? View.CHAT : view));
            actions.add(button);
            navigation.put(view, button);
        }
        header.add(actions, BorderLayout.EAST);
        add(header, BorderLayout.NORTH);

        page.add(chat, View.CHAT.name());
        page.add(changes, View.CHANGES.name());
        center.add(page, BorderLayout.CENTER);
        center.add(composer, BorderLayout.SOUTH);
        detail.add(task, View.TASK.name());
        detail.add(trace, View.TRACE.name());
        inspector.setName("conversation.inspector");
        inspector.setBackground(new Color(0xFCFCFE));
        inspector.setBorder(BorderFactory.createMatteBorder(0, 1, 0, 0, DesktopTheme.LINE));
        JPanel top = new JPanel(new BorderLayout());
        top.setOpaque(false);
        top.setBorder(BorderFactory.createEmptyBorder(10, 16, 6, 10));
        top.add(heading, BorderLayout.CENTER);
        JButton close = DesktopTheme.toolbarButton("×");
        close.setToolTipText("收起面板");
        close.addActionListener(e -> select(View.CHAT));
        top.add(close, BorderLayout.EAST);
        inspector.add(top, BorderLayout.NORTH);
        detail.setOpaque(false);
        inspector.add(detail, BorderLayout.CENTER);

        JLayeredPane stage = new JLayeredPane() {
            @Override public void doLayout() {
                int width = getWidth();
                boolean dock = width >= DOCK_WIDTH && inspector.isVisible();
                int side = dock ? Math.min(350, Math.max(292, width / 4)) : 360;
                center.setBounds(0, 0, dock ? width - side : width, getHeight());
                int height = dock ? getHeight() : Math.max(0, getHeight() - composer.getPreferredSize().height);
                inspector.setBounds(width - side, 0, side, height);
            }
        };
        stage.add(center, JLayeredPane.DEFAULT_LAYER);
        stage.add(inspector, JLayeredPane.PALETTE_LAYER);
        add(stage, BorderLayout.CENTER);
        select(View.CHAT);
    }

    void select(View view) {
        selected = view;
        boolean showPanel = view == View.TASK || view == View.TRACE;
        pages.show(page, view == View.CHANGES ? View.CHANGES.name() : View.CHAT.name());
        inspector.setVisible(showPanel);
        if (showPanel) {
            heading.setText(view == View.TASK ? "本轮任务" : "执行轨迹");
            panels.show(detail, view.name());
        }
        navigation.forEach((key, button) -> {
            button.setSelected(key == view);
            button.setForeground(key == view ? DesktopTheme.ACCENT : DesktopTheme.MUTED);
            button.setFont(DesktopTheme.font(13, key == view));
        });
        revalidate();
        repaint();
    }

    void startTurn(boolean planning) {
        if (planning || (selected == View.CHAT && getWidth() >= DOCK_WIDTH)) select(View.TASK);
        else if (selected == View.CHANGES) select(View.CHAT);
    }
}
