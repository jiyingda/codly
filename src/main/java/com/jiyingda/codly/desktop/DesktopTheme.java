package com.jiyingda.codly.desktop;

import javax.swing.BorderFactory;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.UIManager;
import javax.swing.border.Border;
import com.formdev.flatlaf.FlatClientProperties;
import com.formdev.flatlaf.FlatLaf;
import com.formdev.flatlaf.FlatLightLaf;
import com.formdev.flatlaf.themes.FlatMacLightLaf;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.Insets;
import java.awt.RenderingHints;

/** 共享配色与布局辅助；交互控件由 FlatLaf 渲染。 */
final class DesktopTheme {
    static final Color BACKGROUND = new Color(0xFFFFFF);
    static final Color SIDEBAR = new Color(0xF6F6FA);
    static final Color SURFACE = Color.WHITE;
    static final Color TEXT = new Color(0x242633);
    static final Color MUTED = new Color(0x667085);
    static final Color LINE = new Color(0xE8E8EF);
    static final Color ACCENT = new Color(0x6458E8);
    static final Color TINT = new Color(0xEFEDFF);
    static final Color CODE = new Color(0xF1F3F7);
    static final Color GREEN = new Color(0x2A856A);
    static final Color AMBER = new Color(0x9A6B25);
    static final int BODY_SIZE = 16;
    static final int CODE_SIZE = 14;
    static final int CONTROL_SIZE = 13;
    static final int CONTENT_WIDTH = 860;
    static final int CONTENT_GUTTER = 20;

    private static final Image LOGO = new ImageIcon(DesktopTheme.class.getResource("Codly.png")).getImage();

    static ImageIcon logo(int size) {
        return new ImageIcon(LOGO.getScaledInstance(size, size, Image.SCALE_SMOOTH));
    }

    static JButton toolbarButton(String text) {
        JButton button = button(text, false);
        button.putClientProperty(FlatClientProperties.BUTTON_TYPE, FlatClientProperties.BUTTON_TYPE_TOOLBAR_BUTTON);
        button.setMargin(new Insets(6, 10, 6, 10));
        return button;
    }

    private DesktopTheme() {}

    static int contentInset(int width) { return Math.max(CONTENT_GUTTER, (width - CONTENT_WIDTH) / 2); }

    /** 必须在创建文件选择器或任何桌面窗口之前调用。 */
    static void install() {
        FlatLaf.registerCustomDefaultsSource("com.jiyingda.codly.desktop", DesktopTheme.class.getClassLoader());
        boolean installed = System.getProperty("os.name", "").startsWith("Mac")
                ? FlatMacLightLaf.setup() : FlatLightLaf.setup();
        if (!installed) throw new IllegalStateException("无法初始化 FlatLaf 桌面主题。");
    }

    static Font font(float size, boolean bold) {
        Font base = UIManager.getFont("Label.font");
        return base.deriveFont(bold ? Font.BOLD : Font.PLAIN, size);
    }

    static JLabel label(String text, float size, Color color, boolean bold) {
        JLabel label = new JLabel(text);
        label.setFont(font(size, bold));
        label.setForeground(color);
        return label;
    }

    static JPanel rounded(Color color, Color border, int radius) {
        JPanel panel = new JPanel() {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(color);
                g.fillRoundRect(0, 0, getWidth(), getHeight(), radius, radius);
                if (border != null) {
                    g.setColor(border);
                    g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, radius, radius);
                }
                g.dispose();
            }
        };
        panel.setOpaque(false);
        return panel;
    }

    static Border padding(int vertical, int horizontal) {
        return BorderFactory.createEmptyBorder(vertical, horizontal, vertical, horizontal);
    }

    static void button(JButton button, boolean primary) {
        button.putClientProperty(FlatClientProperties.STYLE_CLASS, primary ? "primary" : "secondary");
        button.setFont(font(CONTROL_SIZE, primary));
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    }

    static JButton button(String text, boolean primary) {
        JButton button = new JButton(text);
        button(button, primary);
        return button;
    }

    static void field(javax.swing.text.JTextComponent field) {
        field.setFont(font(14, false));
        field.setForeground(TEXT);
        field.setBackground(SURFACE);
        field.setCaretColor(ACCENT);
        field.setSelectionColor(TINT);
        field.setMargin(new Insets(8, 10, 8, 10));
    }

    static JScrollPane scroll(Component view, Color background) {
        JScrollPane scroll = new JScrollPane(view);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getViewport().setBackground(background);
        scroll.setBackground(background);
        scroll.getVerticalScrollBar().setUnitIncrement(18);
        return scroll;
    }

    static void tabs(JTabbedPane tabs) {
        tabs.setTabPlacement(JTabbedPane.LEFT);
        tabs.setFont(font(13, false));
        tabs.setForeground(TEXT);
        tabs.setBackground(BACKGROUND);
        tabs.putClientProperty(FlatClientProperties.TABBED_PANE_TAB_TYPE,
                FlatClientProperties.TABBED_PANE_TAB_TYPE_CARD);
        tabs.putClientProperty(FlatClientProperties.TABBED_PANE_SHOW_CONTENT_SEPARATOR, false);
    }
}
