package com.jiyingda.codly.desktop;

import javax.swing.ImageIcon;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import java.awt.GraphicsEnvironment;
import java.awt.Taskbar;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** 可独立启动，也可通过 java -jar codly.jar --desktop [项目目录] 启动。 */
public final class DesktopMain {
    private DesktopMain() {}

    public static void main(String[] args) {
        if (GraphicsEnvironment.isHeadless()) {
            System.err.println("Swing 桌面入口需要图形显示环境。");
            return;
        }
        System.setProperty("apple.laf.useScreenMenuBar", "true");
        System.setProperty("apple.awt.application.name", "Codly");
        SwingUtilities.invokeLater(() -> {
            try {
                DesktopTheme.install();
                var icon = new ImageIcon(DesktopMain.class.getResource("Codly.png")).getImage();
                if (!Boolean.getBoolean("codly.desktop.bundle") && Taskbar.isTaskbarSupported()
                        && Taskbar.getTaskbar().isSupported(Taskbar.Feature.ICON_IMAGE)) {
                    Taskbar.getTaskbar().setIconImage(icon);
                }
                Path workspace = resolveWorkspace(args, Path.of(System.getProperty("user.home")));
                var window = new DesktopWindow(workspace);
                window.setIconImage(icon);
                window.setVisible(true);
            } catch (Exception e) {
                JOptionPane.showMessageDialog(null, e.getMessage(), "Codly 启动失败", JOptionPane.ERROR_MESSAGE);
            }
        });
    }

    static Path resolveWorkspace(String[] args, Path home) throws IOException {
        Path workspace = args.length == 0
                ? Files.createDirectories(home.resolve(".codly/workspace"))
                : Path.of(args[0]);
        if (!Files.isDirectory(workspace)) throw new IOException("工作目录不存在或不是目录：" + workspace);
        return workspace.toRealPath();
    }
}
