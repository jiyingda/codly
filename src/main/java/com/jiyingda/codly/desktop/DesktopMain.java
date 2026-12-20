package com.jiyingda.codly.desktop;

import javax.swing.ImageIcon;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import java.awt.GraphicsEnvironment;
import java.awt.Taskbar;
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
                Path workspace = resolveWorkspace(args);
                if (args.length == 0 && (Boolean.getBoolean("codly.desktop.bundle")
                        || java.nio.file.Files.notExists(Path.of(System.getProperty("user.home"), ".codly", "settings.json")))) {
                    var chooser = new javax.swing.JFileChooser(Boolean.getBoolean("codly.desktop.bundle")
                            ? System.getProperty("user.home") : workspace.toString());
                    chooser.setDialogTitle("选择 Codly 项目目录");
                    chooser.setFileSelectionMode(javax.swing.JFileChooser.DIRECTORIES_ONLY);
                    chooser.setAcceptAllFileFilterUsed(false);
                    if (chooser.showDialog(null, "打开项目") != javax.swing.JFileChooser.APPROVE_OPTION) return;
                    workspace = chooser.getSelectedFile().toPath().toRealPath();
                }
                var window = new DesktopWindow(workspace);
                window.setIconImage(icon);
                window.setVisible(true);
            } catch (Exception e) {
                JOptionPane.showMessageDialog(null, e.getMessage(), "Codly 启动失败", JOptionPane.ERROR_MESSAGE);
            }
        });
    }

    static Path resolveWorkspace(String[] args) throws java.io.IOException {
        Path workspace = Path.of(args.length > 0 ? args[0] : "").toRealPath();
        if (!java.nio.file.Files.isDirectory(workspace)) throw new java.io.IOException("工作目录不存在或不是目录：" + workspace);
        return workspace;
    }
}
