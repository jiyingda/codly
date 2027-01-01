package com.jiyingda.codly.desktop;

import com.jiyingda.codly.config.Config;
import com.jiyingda.codly.config.SettingsStore;
import com.jiyingda.codly.core.ChatSession;
import com.jiyingda.codly.core.ChangeJournal;
import com.jiyingda.codly.core.CancellationToken;
import com.jiyingda.codly.core.ToolEvent;
import com.jiyingda.codly.core.ToolResult;
import com.jiyingda.codly.core.ApprovalPolicy;
import com.jiyingda.codly.core.ConversationTitle;
import com.jiyingda.codly.core.TraceEvent;
import com.jiyingda.codly.core.ConversationRecord;
import com.jiyingda.codly.memory.ConversationStore;
import com.jiyingda.codly.llm.AbstractLlmClient;
import com.jiyingda.codly.llm.LlmClient;
import com.jiyingda.codly.llm.ThinkingDepth;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Insets;
import java.awt.Toolkit;
import java.awt.event.ActionEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ExecutionException;

/** 单窗口、单活动会话的桌面工作台。组件仅在 EDT 上访问。 */
final class DesktopWindow extends JFrame {
    private final Path home = Path.of(System.getProperty("user.home")).toRealPath();
    private Path workspace;
    private final ChatInput input = new ChatInput(this::sendMessage);
    private final ConversationView transcript = new ConversationView(text -> {
        input.setText(text);
        input.requestFocusInWindow();
    });
    private final TraceView trace = new TraceView();
    private GitWorkspace gitWorkspace;
    private final ChangesView changes = new ChangesView();
    private Workbench workbench;
    private long traceGeneration;
    private final JButton attach = DesktopTheme.toolbarButton("＋ 文件");
    private ProgressView progressView;
    private final JButton plan = DesktopTheme.toolbarButton("生成计划");
    private final JButton proceed = DesktopTheme.button("确认执行 / 继续", true);
    private final JButton retryStep = DesktopTheme.toolbarButton("重试步骤");
    private final JButton endPlan = DesktopTheme.toolbarButton("结束计划");
    private final JButton steer = DesktopTheme.button("追加要求", false);
    private final JButton send = new JButton("发送");
    private final JButton settings = DesktopTheme.toolbarButton("设置");
    private final JButton stop = new JButton("停止");
    private final JComboBox<String> models = new JComboBox<>();
    private final JComboBox<ThinkingDepth> thinkingDepth = new JComboBox<>(ThinkingDepth.values());
    private final JComboBox<ApprovalPolicy> approvalPolicies = new JComboBox<>(ApprovalPolicy.values());
    private final JLabel status = DesktopTheme.label("正在初始化…", 12, DesktopTheme.MUTED, false);
    private final JLabel stateDot = DesktopTheme.label("●", 10, DesktopTheme.ACCENT, false);
    private final JLabel usage = DesktopTheme.label("本地会话", 12, DesktopTheme.MUTED, false);
    private final JLabel chatTitle = DesktopTheme.label("新的对话", 16, DesktopTheme.TEXT, true);
    private final JLabel rounds = DesktopTheme.label("开始你的第一个任务", 12, DesktopTheme.MUTED, false);
    private final JButton currentChat = DesktopTheme.button("新的对话", false);
    private final JButton newChat = DesktopTheme.button("＋ 新对话", false);
    private final JButton newChatDirectory = DesktopTheme.toolbarButton("切换");
    private final JLabel projectName = DesktopTheme.label("", 14, DesktopTheme.TEXT, true);
    private final JLabel projectPath = DesktopTheme.label("", 11, DesktopTheme.MUTED, false);
    private final JPanel sidebar = new JPanel();
    private final CardLayout actionLayout = new CardLayout();
    private final JPanel actionHost = new JPanel(actionLayout);
    private int turnCount;
    private final SwingConfirmation confirmation = new SwingConfirmation(this);
    private final Timer streamTimer;
    private final StringBuilder pendingText = new StringBuilder();
    private ChatSession session;
    private CancellationToken currentTurn;
    private boolean busy = true;
    private boolean closing;
    private boolean firstSetup;
    private SwingWorker<ChatSession, Void> initialization;
    private final ConversationStore historyStore = new ConversationStore(
            Path.of(System.getProperty("user.home"), ".codly", "conversations"),
            Path.of(System.getProperty("user.home"), ".codly", "memory", "session"));
    private final java.util.concurrent.ExecutorService historyIo = java.util.concurrent.Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "Codly-Conversation-History"); thread.setDaemon(true); return thread;
    });
    private final DefaultListModel<ConversationRecord.Summary> historyModel = new DefaultListModel<>();
    private final JList<ConversationRecord.Summary> historyList = new JList<>(historyModel);
    private final JButton refreshHistory = DesktopTheme.toolbarButton("↻");
    private final Timer historySaveTimer = new Timer(500, event -> saveCurrentAsync());
    private String conversationId = java.util.UUID.randomUUID().toString();
    private java.time.Instant conversationCreated = java.time.Instant.now();
    private String conversationTitle = "新的对话";
    private ConversationRecord loadedRecord;
    private java.util.concurrent.Future<?> lastHistorySave = java.util.concurrent.CompletableFuture.completedFuture(null);

    DesktopWindow(Path workspace) throws java.io.IOException {
        super("Codly");
        this.workspace = workspace;
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        setMinimumSize(new Dimension(900, 660));
        setSize(1180, 840);
        setLocationRelativeTo(null);
        buildLayout();

        streamTimer = new Timer(50, event -> flushText());
        streamTimer.start();
        send.addActionListener(event -> sendMessage());
        settings.addActionListener(event -> openSettings());
        stop.addActionListener(event -> cancel());
        models.addActionListener(event -> {
            String model = (String) models.getSelectedItem();
            if (!busy && session != null && model != null) {
                session.setModel(model);
                thinkingDepth.setEnabled(session.supportsThinkingDepth() && !closing);
                thinkingDepth.setSelectedItem(session.getThinkingDepth());
                models.setToolTipText("模型：" + model);
            }
        });
        thinkingDepth.addActionListener(event -> {
            ThinkingDepth depth = (ThinkingDepth) thinkingDepth.getSelectedItem();
            if (depth != null) {
                thinkingDepth.setToolTipText(depthDescription(depth));
                if (!busy && session != null && session.supportsThinkingDepth()) session.setThinkingDepth(depth);
            }
        });
        newChat.addActionListener(event -> newConversation());
        historySaveTimer.setRepeats(false);
        historyList.addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting() && historyList.getSelectedValue() != null) openHistory(historyList.getSelectedValue());
        });
        refreshHistory.addActionListener(event -> refreshHistory());
        newChatDirectory.setName("chat.chooseWorkspace");
        newChatDirectory.setToolTipText("选择其他目录并开始新对话");
        newChatDirectory.addActionListener(event -> chooseWorkspace());
        currentChat.addActionListener(event -> { workbench.select(Workbench.View.CHAT); transcript.scrollToLatest(); input.requestFocusInWindow(); });
        int menu = Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();
        bindShortcut(java.awt.event.KeyEvent.VK_COMMA, menu, "settings", () -> openSettings());
        bindShortcut(java.awt.event.KeyEvent.VK_N, menu, "new-chat", this::newConversation);
        bindShortcut(java.awt.event.KeyEvent.VK_ESCAPE, 0, "stop", () -> { if (currentTurn != null) cancel(); else workbench.select(Workbench.View.CHAT); });
        addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) { closeWindow(); }
        });
        setBusy(true);
        refreshHistory();
        if (java.nio.file.Files.notExists(Path.of(Config.getConfigPath()))) {
            firstSetup = true;
            status.setText("首次使用，请先配置模型。");
            setBusy(false);
            SwingUtilities.invokeLater(this::openSettings);
        } else initialize();
    }

    private void buildLayout() {
        JPanel root = new JPanel(new BorderLayout());
        root.setBackground(DesktopTheme.BACKGROUND);
        buildSidebar();
        root.add(sidebar, BorderLayout.WEST);
        JButton toggle = DesktopTheme.toolbarButton("☰");
        toggle.setToolTipText("展开或收起侧栏");
        toggle.addActionListener(event -> { sidebar.setVisible(!sidebar.isVisible()); root.revalidate(); });
        transcript.onRewind(this::rewindFiles);
        changes.onUndo(this::undoChanges);
        workbench = new Workbench(toggle, chatTitle, transcript, buildComposer(), changes, buildTaskPanel(), trace);
        root.add(workbench, BorderLayout.CENTER);
        setContentPane(root);
    }

    private void buildSidebar() {
        sidebar.setLayout(new BoxLayout(sidebar, BoxLayout.Y_AXIS));
        sidebar.setBackground(DesktopTheme.SIDEBAR);
        sidebar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 0, 1, DesktopTheme.LINE), DesktopTheme.padding(14, 12)));
        sidebar.setPreferredSize(new Dimension(212, 600));
        JLabel brand = DesktopTheme.label("Codly", 19, DesktopTheme.TEXT, true);
        brand.setIcon(DesktopTheme.logo(30));
        brand.setIconTextGap(8);
        sidebar.add(brand);
        sidebar.add(Box.createVerticalStrut(16));
        newChat.setMaximumSize(new Dimension(Integer.MAX_VALUE, 38));
        newChat.setHorizontalAlignment(SwingConstants.LEFT);
        sidebar.add(newChat);
        sidebar.add(Box.createVerticalStrut(16));
        JPanel project = new JPanel(new BorderLayout());
        project.setOpaque(false);
        project.setAlignmentX(Component.LEFT_ALIGNMENT);
        project.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
        project.add(DesktopTheme.label("工作区", 12, DesktopTheme.MUTED, true), BorderLayout.WEST);
        project.add(newChatDirectory, BorderLayout.EAST);
        sidebar.add(project);
        updateWorkspaceLabels();
        sidebar.add(projectName);
        sidebar.add(Box.createVerticalStrut(4));
        sidebar.add(projectPath);
        sidebar.add(Box.createVerticalStrut(18));
        currentChat.setHorizontalAlignment(SwingConstants.LEFT);
        currentChat.putClientProperty(com.formdev.flatlaf.FlatClientProperties.STYLE_CLASS, "current");
        currentChat.setFont(DesktopTheme.font(13, true));
        currentChat.setMaximumSize(new Dimension(Integer.MAX_VALUE, 38));
        sidebar.add(currentChat);
        sidebar.add(Box.createVerticalStrut(8));
        sidebar.add(rounds);
        sidebar.add(Box.createVerticalStrut(12));
        JPanel historyHeading = new JPanel(new BorderLayout());
        historyHeading.setOpaque(false);
        historyHeading.setAlignmentX(Component.LEFT_ALIGNMENT);
        historyHeading.setMaximumSize(new Dimension(Integer.MAX_VALUE, 30));
        historyHeading.add(DesktopTheme.label("历史对话", 12, DesktopTheme.MUTED, true), BorderLayout.WEST);
        refreshHistory.setMargin(new Insets(1, 6, 1, 6));
        refreshHistory.setToolTipText("重新加载本地历史记录");
        historyHeading.add(refreshHistory, BorderLayout.EAST);
        sidebar.add(historyHeading);
        historyList.setName("conversation.history");
        historyList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        historyList.setBackground(DesktopTheme.SIDEBAR);
        historyList.setFixedCellWidth(164);
        historyList.setCellRenderer((list, value, index, selected, focus) -> {
            JPanel row = new JPanel(new BorderLayout(0, 4));
            row.setBackground(selected ? DesktopTheme.TINT : DesktopTheme.SIDEBAR);
            row.setBorder(DesktopTheme.padding(5, 7));
            JLabel name = DesktopTheme.label(value.title(), 13, DesktopTheme.TEXT, selected);
            name.putClientProperty("html.disable", true);
            row.add(name, BorderLayout.CENTER);
            String group = historyGroup(value.updatedAt());
            if (index == 0 || !group.equals(historyGroup(historyModel.get(index - 1).updatedAt()))) {
                JLabel heading = DesktopTheme.label(group, 11, DesktopTheme.MUTED, true);
                heading.setBorder(BorderFactory.createEmptyBorder(5, 0, 3, 0));
                row.add(heading, BorderLayout.NORTH);
            }
            String historyProject = value.workspace() == null || value.workspace().isBlank() ? "旧版记录" : Path.of(value.workspace()).getFileName() == null ? value.workspace() : Path.of(value.workspace()).getFileName().toString();
            row.add(DesktopTheme.label(java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(java.time.ZoneId.systemDefault()).format(value.updatedAt()) + " · " + shorten(historyProject, 9), 11, DesktopTheme.MUTED, false), BorderLayout.SOUTH);
            row.setToolTipText(value.title() + " · " + (value.workspace() == null ? "" : value.workspace()));
            return row;
        });
        JScrollPane historyScroll = DesktopTheme.scroll(historyList, DesktopTheme.SIDEBAR);
        historyScroll.setAlignmentX(Component.LEFT_ALIGNMENT);
        historyScroll.setPreferredSize(new Dimension(180, 220));
        historyScroll.setMinimumSize(new Dimension(0, 65));
        sidebar.add(historyScroll);
        sidebar.add(Box.createVerticalStrut(12));
        settings.setHorizontalAlignment(SwingConstants.LEFT);
        settings.setMaximumSize(new Dimension(Integer.MAX_VALUE, 38));
        sidebar.add(settings);
    }

    private static String historyGroup(java.time.Instant updated) {
        var date = updated.atZone(java.time.ZoneId.systemDefault()).toLocalDate();
        var today = java.time.LocalDate.now();
        if (date.equals(today)) return "今天";
        return date.isAfter(today.minusDays(7)) ? "近 7 天" : "更早";
    }

    private ProgressView buildTaskPanel() {
        JPanel actions = new JPanel(new BorderLayout(0, 4));
        actions.setOpaque(false);
        actions.setMaximumSize(new Dimension(Integer.MAX_VALUE, 78));
        actions.add(proceed, BorderLayout.NORTH);
        JPanel secondary = new JPanel(new FlowLayout(FlowLayout.CENTER, 4, 2));
        secondary.setOpaque(false);
        secondary.add(retryStep);
        secondary.add(endPlan);
        actions.add(secondary, BorderLayout.CENTER);
        retryStep.addActionListener(event -> {
            if (!input.getText().isBlank()) {
                status.setText("请先发送或清空输入框中的草稿");
                return;
            }
            var steps = session.progress().snapshot().steps();
            String[] choices = new String[steps.size()];
            for (int i = 0; i < steps.size(); i++) choices[i] = (i + 1) + ". " + shorten(steps.get(i), 34);
            Object selected = JOptionPane.showInputDialog(this, "从所选步骤继续执行，不回滚已有变更。",
                    "重试步骤", JOptionPane.QUESTION_MESSAGE, null, choices, choices[0]);
            if (selected == null) return;
            session.progress().retry(List.of(choices).indexOf(selected) + 1);
            proceed.doClick();
        });
        endPlan.addActionListener(event -> {
            if (JOptionPane.showConfirmDialog(this, "结束计划并清除排队要求？保留文件和对话，不停止后台任务。",
                    "结束计划", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
            session.progress().endPlan();
            setBusy(false);
            saveCurrentAsync();
        });
        progressView = new ProgressView(actions, check -> {
            changes.openCheck(session.changes(), check);
            workbench.select(Workbench.View.CHANGES);
        }, this::rerunCheck, () -> workbench.select(Workbench.View.TRACE));
        progressView.addHierarchyListener(event -> {
            if ((event.getChangeFlags() & java.awt.event.HierarchyEvent.SHOWING_CHANGED) != 0 && progressView.isShowing()) {
                refreshProgress();
            }
        });
        return progressView;
    }

    private JPanel buildComposer() {
        plan.setToolTipText("只读分析目标，确认计划后再执行");
        plan.addActionListener(event -> {
            if (input.getText().isBlank()) {
                status.setText("请先在输入框填写目标，再点击生成计划");
                input.requestFocusInWindow();
                return;
            }
            input.insert("/plan ", 0);
            sendMessage();
        });
        proceed.addActionListener(event -> {
            if (!input.getText().isBlank()) {
                status.setText("请先发送或清空输入框中的草稿");
                return;
            }
            input.setText("/continue");
            sendMessage();
        });
        steer.addActionListener(event -> {
            if (session != null && session.progress().queue(input.getText().strip())) {
                input.setText("");
                status.setText("要求已排队，下一次模型请求时生效");
                refreshProgress();
            } else status.setText("请填写要求，或等待本轮结束后发送");
        });

        JPanel bottom = new JPanel(new BorderLayout(0, 6)) {
            @Override public void doLayout() {
                int side = DesktopTheme.contentInset(getWidth());
                if (getInsets().left != side) setBorder(BorderFactory.createEmptyBorder(0, side, 12, side));
                super.doLayout();
            }
        };
        bottom.setBackground(DesktopTheme.BACKGROUND);
        bottom.setBorder(BorderFactory.createEmptyBorder(0, DesktopTheme.CONTENT_GUTTER, 12, DesktopTheme.CONTENT_GUTTER));
        JPanel composer = DesktopTheme.rounded(DesktopTheme.SURFACE, new Color(0xD8D9E4), 26);
        composer.setLayout(new BorderLayout(0, 6));
        composer.setBorder(DesktopTheme.padding(11, 12));
        composer.add(DesktopTheme.scroll(input, DesktopTheme.SURFACE), BorderLayout.CENTER);
        JPanel controls = new JPanel(new BorderLayout(4, 0));
        controls.setOpaque(false);
        JPanel policyControls = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        policyControls.setOpaque(false);
        approvalPolicies.setName("approval.policy");
        approvalPolicies.setFont(DesktopTheme.font(13, false));
        approvalPolicies.setSelectedItem(ApprovalPolicy.ASSISTED);
        approvalPolicies.setToolTipText(ApprovalPolicy.ASSISTED.description());
        approvalPolicies.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                                     boolean selected, boolean focused) {
                JLabel label = (JLabel) super.getListCellRendererComponent(list, value, index, selected, focused);
                if (value instanceof ApprovalPolicy policy) label.setToolTipText(policy.description());
                return label;
            }
        });
        approvalPolicies.addActionListener(event -> {
            ApprovalPolicy policy = (ApprovalPolicy) approvalPolicies.getSelectedItem();
            if (policy == null) return;
            approvalPolicies.setToolTipText(policy.description());
            approvalPolicies.setForeground(policy == ApprovalPolicy.FULL ? DesktopTheme.AMBER : DesktopTheme.TEXT);
            if (session != null && !busy && !closing) session.setApprovalPolicy(policy);
        });
        attach.setName("chat.attach");
        attach.setToolTipText("搜索项目文件、选择行范围或查看上下文与规则");
        attach.addActionListener(e -> chooseFiles(List.of()));
        policyControls.add(attach);
        policyControls.add(plan);
        policyControls.add(steer);
        policyControls.add(Box.createHorizontalStrut(4));
        policyControls.add(approvalPolicies);
        new java.awt.dnd.DropTarget(input, java.awt.dnd.DnDConstants.ACTION_COPY,
                new java.awt.dnd.DropTargetAdapter() {
                    @Override public void dragEnter(java.awt.dnd.DropTargetDragEvent event) {
                        if (attach.isEnabled() && event.isDataFlavorSupported(java.awt.datatransfer.DataFlavor.javaFileListFlavor)) {
                            event.acceptDrag(java.awt.dnd.DnDConstants.ACTION_COPY);
                        } else event.rejectDrag();
                    }

                    @Override public void drop(java.awt.dnd.DropTargetDropEvent event) {
                        var flavor = java.awt.datatransfer.DataFlavor.javaFileListFlavor;
                        if (!attach.isEnabled() || !event.isDataFlavorSupported(flavor)) {
                            event.rejectDrop();
                            return;
                        }
                        event.acceptDrop(java.awt.dnd.DnDConstants.ACTION_COPY);
                        try {
                            var items = (List<?>) event.getTransferable().getTransferData(flavor);
                            List<Path> paths = items.stream().map(java.io.File.class::cast)
                                    .map(java.io.File::toPath).toList();
                            event.dropComplete(true);
                            SwingUtilities.invokeLater(() -> chooseFiles(paths));
                        } catch (java.io.IOException | java.awt.datatransfer.UnsupportedFlavorException e) {
                            event.dropComplete(false);
                            status.setText("无法读取拖入的文件");
                        }
                    }
                });
        controls.add(policyControls, BorderLayout.WEST);
        input.setToolTipText("Enter 发送 · Shift+Enter 换行");
        models.setName("chat.model");
        models.getAccessibleContext().setAccessibleName("模型");
        models.setFont(DesktopTheme.font(13, false));
        models.setPreferredSize(new Dimension(136, 30));
        models.setMaximumRowCount(12);
        thinkingDepth.setName("chat.thinkingDepth");
        thinkingDepth.getAccessibleContext().setAccessibleName("思考深度");
        thinkingDepth.setFont(DesktopTheme.font(13, false));
        thinkingDepth.setPreferredSize(new Dimension(102, 30));
        thinkingDepth.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focused) {
                JLabel label = (JLabel) super.getListCellRendererComponent(list, value, index, selected, focused);
                if (value instanceof ThinkingDepth depth) label.setToolTipText(depthDescription(depth));
                return label;
            }
        });
        for (JComboBox<?> combo : List.of(approvalPolicies, models, thinkingDepth)) {
            combo.putClientProperty(com.formdev.flatlaf.FlatClientProperties.STYLE,
                    "border: 0,0,0,0; padding: 4,6,4,4; buttonStyle: none; buttonBackground: #ffffff; buttonFocusedBackground: #efedff; "
                            + "buttonArrowColor: #667085; buttonHoverArrowColor: #6458e8; buttonPressedArrowColor: #6458e8");
        }
        DesktopTheme.button(send, true);
        DesktopTheme.button(stop, false);
        actionHost.setOpaque(false);
        actionHost.add(send, "send");
        actionHost.add(stop, "stop");
        JPanel modelControls = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        modelControls.setOpaque(false);
        modelControls.add(models);
        modelControls.add(thinkingDepth);
        modelControls.add(actionHost);
        controls.add(modelControls, BorderLayout.EAST);
        composer.add(controls, BorderLayout.SOUTH);
        bottom.add(composer, BorderLayout.CENTER);
        JPanel footer = new JPanel(new BorderLayout(20, 0));
        footer.setOpaque(false);
        JPanel state = new JPanel(new BorderLayout(6, 0));
        state.setOpaque(false);
        status.addPropertyChangeListener("text", e -> status.setToolTipText(status.getText()));
        state.add(stateDot, BorderLayout.WEST);
        state.add(status, BorderLayout.CENTER);
        footer.add(state, BorderLayout.CENTER);
        footer.add(usage, BorderLayout.EAST);
        bottom.add(footer, BorderLayout.SOUTH);
        return bottom;
    }

    private void bindShortcut(int key, int modifiers, String name, Runnable action) {
        getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(key, modifiers), name);
        getRootPane().getActionMap().put(name, new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) { action.run(); }
        });
    }

    private ConversationRecord snapshotCurrent() {
        var turns = transcript.snapshotTurns();
        if (turns.isEmpty()) return null;
        return new ConversationRecord(conversationId, conversationTitle, workspace.toString(),
                session != null ? session.getProviderId() : loadedRecord.provider(),
                session != null ? session.getModel() : loadedRecord.model(),
                session != null ? session.getThinkingDepth() : loadedRecord.thinkingDepth(), conversationCreated, java.time.Instant.now(),
                session != null ? session.snapshotMessages() : loadedRecord.messages(), turns, trace.snapshot(),
                session != null ? session.getSessionReference() : loadedRecord.sessionFile(),
                session != null ? session.changes().snapshot() : loadedRecord.checkpoints(),
                session != null ? session.progress().snapshot() : loadedRecord.progress(),
                session != null ? session.changes().savedChecks() : loadedRecord.checks());
    }

    private java.util.concurrent.Future<?> queueHistorySave(ConversationRecord record) {
        if (record == null) return java.util.concurrent.CompletableFuture.completedFuture(null);
        lastHistorySave = historyIo.submit(() -> {
            try {
                historyStore.save(record);
                var records = historyStore.list();
                SwingUtilities.invokeLater(() -> { if (!closing) renderHistory(records); });
                return null;
            } catch (Exception error) {
                SwingUtilities.invokeLater(() -> { if (!closing) status.setText("历史保存失败：" + errorMessage(error)); });
                throw error;
            }
        });
        return lastHistorySave;
    }

    private void saveCurrentAsync() {
        if (busy || closing) return;
        queueHistorySave(snapshotCurrent());
    }

    private void refreshHistory() {
        if (closing) return;
        historyIo.submit(() -> {
            try {
                var records = historyStore.list();
                SwingUtilities.invokeLater(() -> { if (!closing) renderHistory(records); });
            } catch (Exception error) {
                SwingUtilities.invokeLater(() -> { if (!closing) status.setText("历史加载失败：" + errorMessage(error)); });
            }
        });
    }

    private void renderHistory(List<ConversationRecord.Summary> records) {
        historyModel.clear();
        for (var record : records) if (!record.id().equals(conversationId)) historyModel.addElement(record);
    }

    private void openHistory(ConversationRecord.Summary summary) {
        if (busy || closing || summary.id().equals(conversationId)) return;
        var saved = queueHistorySave(snapshotCurrent());
        var loaded = historyIo.submit(() -> historyStore.load(summary.id()));
        setBusy(true);
        new SwingWorker<ConversationRecord, Void>() {
            @Override protected ConversationRecord doInBackground() throws Exception {
                saved.get();
                return loaded.get();
            }
            @Override protected void done() {
                try {
                    ConversationRecord record = get();
                    if (closing) { shutdown(); return; }
                    Path target = historyWorkspace(record);
                    if (target == null) {
                        status.setText("未切换历史对话，请先选择该对话的工作区。");
                        historyList.clearSelection();
                        setBusy(false);
                        return;
                    }
                    restoreHistory(record, target);
                } catch (Exception error) {
                    status.setText("打开历史失败：" + errorMessage(error));
                    historyList.clearSelection();
                    setBusy(false);
                    if (closing) shutdown();
                }
            }
        }.execute();
    }

    private Path historyWorkspace(ConversationRecord record) throws java.io.IOException {
        String directory = record.workspace();
        if (directory != null && !directory.isBlank() && java.nio.file.Files.isDirectory(Path.of(directory))) {
            return Path.of(directory).toRealPath();
        }
        JFileChooser chooser = new JFileChooser(workspace.toFile());
        chooser.setName("history.chooseWorkspace");
        chooser.setDialogTitle(directory == null || directory.isBlank()
                ? "为历史对话选择工作区（仅首次需要）" : "原工作区不可访问，请重新选择");
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        chooser.setAcceptAllFileFilterUsed(false);
        if (directory != null && !directory.isBlank()) chooser.setToolTipText("原工作区：" + directory);
        if (chooser.showDialog(this, "使用此工作区") != JFileChooser.APPROVE_OPTION) return null;
        Path target = chooser.getSelectedFile().toPath().toRealPath();
        if (!java.nio.file.Files.isDirectory(target)) throw new java.io.IOException("工作区必须是目录");
        return target;
    }

    private void restoreHistory(ConversationRecord record, Path target) {
        new SwingWorker<Void, Void>() {
            @Override protected Void doInBackground() {
                if (session != null) session.restoreConversation(record, target);
                return null;
            }
            @Override protected void done() {
                try {
                    get();
                    loadedRecord = record;
                    conversationId = record.id();
                    conversationCreated = record.createdAt();
                    workspace = target;
                    updateWorkspaceLabels();
                    traceGeneration++;
                    trace.restore(record.trace());
                    transcript.restore(record.turns());
                    resetChanges();
                    workbench.select(Workbench.View.CHAT);
                    progressView.scrollToTop();
                    updateTitle(record.title());
                    input.setText("");
                    turnCount = record.turns().size();
                    rounds.setText("当前对话 · " + turnCount + " 轮");
                    usage.setText("本地会话");
                    if (session != null) updateModels();
                    else {
                        models.removeAllItems();
                        if (record.model() != null && !record.model().isBlank()) models.addItem(record.model());
                        thinkingDepth.setSelectedItem(record.thinkingDepth());
                    }
                    status.setText((session == null ? "已打开历史对话，配置模型后可继续。" : "已恢复对话，可继续交流。")
                            + (session != null && (!session.getProviderId().equals(record.provider()) || !session.getModel().equals(record.model())) ? " 模型沿用当前设置。" : ""));
                    refreshHistory();
                    if (session != null && record.checkpoints() != null && target.toString().equals(record.workspace())
                            && !record.checkpoints().equals(session.changes().snapshot())) {
                        queueHistorySave(snapshotCurrent());
                    }
                } catch (Exception error) {
                    status.setText("打开历史失败：" + errorMessage(error));
                    historyList.clearSelection();
                }
                setBusy(false);
                if (closing) { shutdown(); return; }
                input.requestFocusInWindow();
            }
        }.execute();
    }

    private void updateTitle(String title) {
        conversationTitle = title;
        setTitle("Codly — " + title);
        chatTitle.setText(shorten(title, 26));
        chatTitle.setToolTipText(title);
        currentChat.setText(shorten(title, 18));
        currentChat.setToolTipText(title);
        historySaveTimer.restart();
    }

    private void newConversation() {
        newConversation(workspace);
    }

    private void chooseWorkspace() {
        if (busy || closing) return;
        JFileChooser chooser = new JFileChooser((workspace.equals(home.resolve(".codly/workspace")) ? home : workspace).toFile());
        chooser.setDialogTitle("选择新对话的工作目录");
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        chooser.setAcceptAllFileFilterUsed(false);
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) newConversation(chooser.getSelectedFile().toPath());
    }

    private void updateWorkspaceLabels() {
        projectName.setName("workspace.name");
        projectPath.setName("workspace.path");
        String project = workspace.getFileName() == null ? workspace.toString() : workspace.getFileName().toString();
        boolean defaultWorkspace = workspace.equals(home.resolve(".codly/workspace"));
        projectName.setText(defaultWorkspace ? "默认工作区" : shorten(project, 22));
        projectName.setToolTipText(workspace.toString());
        String path = workspace.startsWith(home) ? "~/" + home.relativize(workspace) : workspace.toString();
        if (path.length() > 26) {
            String tail = workspace.getNameCount() > 1
                    ? workspace.subpath(workspace.getNameCount() - 2, workspace.getNameCount()).toString() : project;
            path = "…/" + (tail.length() <= 24 ? tail : project);
        }
        projectPath.setText(path);
        transcript.setProject(defaultWorkspace ? "默认工作区" : project);
        projectPath.setToolTipText(workspace.toString());
    }

    private void newConversation(Path target) {
        if (busy || closing || session == null) return;
        java.util.concurrent.Future<?> saved = queueHistorySave(snapshotCurrent());
        setBusy(true);
        new SwingWorker<Void, Void>() {
            @Override protected Void doInBackground() throws Exception { saved.get(); session.newConversation(target); return null; }
            @Override protected void done() {
                try {
                    get();
                    workspace = session.getWorkspace();
                    updateWorkspaceLabels();
                    traceGeneration++;
                    trace.clear();
                    resetChanges();
                    workbench.select(Workbench.View.CHAT);
                    progressView.scrollToTop();
                    transcript.welcome();
                    conversationId = java.util.UUID.randomUUID().toString();
                    conversationCreated = java.time.Instant.now();
                    loadedRecord = null;
                    updateTitle("新的对话");
                    input.setText("");
                    turnCount = 0;
                    rounds.setText("开始你的下一个任务");
                    usage.setText("本地会话");
                    status.setText("已保存上一段对话，可以开始新的任务。");
                    refreshHistory();
                } catch (Exception e) { status.setText("新建对话失败：" + errorMessage(e)); }
                setBusy(false);
                if (closing) { shutdown(); return; }
                input.requestFocusInWindow();
            }
        }.execute();
    }

    private static String shorten(String value, int limit) {
        return value.length() <= limit ? value : value.substring(0, limit - 1) + "…";
    }

    private void initialize() {
        ConversationRecord restore = loadedRecord;
        initialization = new SwingWorker<>() {
            @Override protected ChatSession doInBackground() {
                Config.getInstance().load();
                ChatSession result = ChatSession.openWithApprovals(workspace, confirmation, title -> SwingUtilities.invokeLater(() -> {
                    if (!closing) updateTitle(title);
                }));
                result.changes().enable();
                if (restore != null) result.restoreConversation(restore, workspace);
                return result;
            }

            @Override protected void done() {
                try {
                    session = get();
                    resetChanges();
                    if (turnCount == 0 && input.getText().isBlank() && firstSetup) {
                        input.setText(workspace.equals(home.resolve(".codly/workspace"))
                                ? "请介绍你能帮我完成哪些编程任务，以及如何开始一个新项目。"
                                : "请阅读当前项目，概述架构、入口和关键模块。");
                        firstSetup = false;
                    }
                    session.setApprovalPolicy((ApprovalPolicy) approvalPolicies.getSelectedItem());
                    if (closing) { shutdown(); return; }
                    updateModels();
                    status.setText("就绪");
                    setBusy(false);
                    input.requestFocusInWindow();
                } catch (Exception e) {
                    if (closing) { disposeWindow(); return; }
                    status.setText("初始化失败，请点击“设置”补齐模型配置。");
                    transcript.notice("点击侧栏底部的“设置”，填入 API Key 和默认模型后即可开始。\n" + errorMessage(e));
                    setBusy(false);
                }
            }
        };
        initialization.execute();
    }

    private void updateModels() {
        String selected = session.getModel();
        models.removeAllItems();
        var available = new java.util.LinkedHashSet<>(LlmClient.getAvailableModels());
        available.add(selected);
        for (String model : available) models.addItem(model);
        models.setSelectedItem(selected);
        models.setToolTipText("模型：" + session.getModel());
        thinkingDepth.setSelectedItem(session.getThinkingDepth());
        thinkingDepth.setToolTipText(depthDescription(session.getThinkingDepth()));
    }

    private static String depthDescription(ThinkingDepth depth) {
        return switch (depth) {
            case OFF -> "关闭思考，直接生成回复；仅对支持切换的模型生效";
            case LOW -> "浅度思考，优先响应速度；实际效果由所选模型决定";
            case HIGH -> "深度思考，适合需要分析的复杂任务";
            case MAX -> "极深思考，给复杂问题更多推理空间，响应可能更慢";
        };
    }

    private void openSettings() {
        if (busy || closing) return;
        setBusy(true);
        SettingsStore store = new SettingsStore(Path.of(Config.getConfigPath()));
        new SwingWorker<SettingsStore.Document, Void>() {
            @Override protected SettingsStore.Document doInBackground() throws Exception { return store.read(); }
            @Override protected void done() {
                if (closing) { if (session == null) disposeWindow(); else shutdown(); return; }
                setBusy(false);
                try {
                    SettingsDialog dialog = new SettingsDialog(DesktopWindow.this, store, get(), () -> applySettings());
                    dialog.setVisible(true);
                } catch (Exception e) {
                    JOptionPane.showMessageDialog(DesktopWindow.this, errorMessage(e),
                            "无法打开设置", JOptionPane.ERROR_MESSAGE);
                }
            }
        }.execute();
    }

    private void applySettings() {
        if (closing) return;
        setBusy(true);
        if (session == null) { initialize(); return; }
        status.setText("正在应用设置…");
        new SwingWorker<Void, Void>() {
            @Override protected Void doInBackground() {
                session.reloadConfiguration();
                return null;
            }
            @Override protected void done() {
                if (closing) { shutdown(); return; }
                try {
                    get();
                    updateModels();
                    changes.open(session.changes(), 0);
                    status.setText("设置已应用，MCP 将在下一次对话时连接并发现工具。");
                } catch (Exception e) {
                    status.setText("配置已保存，但应用失败：" + errorMessage(e));
                }
                setBusy(false);
                saveCurrentAsync();
            }
        }.execute();
    }

    private void chooseFiles(List<Path> dropped) {
        if (session == null || busy || closing) return;
        new FilePicker(this, workspace, session, dropped, token -> {
            if (!input.getText().isBlank() && !input.getText().endsWith("\n")) input.append("\n");
            input.append(token + " ");
            input.setCaretPosition(input.getDocument().getLength());
            status.setText("已添加文件，删除输入框中的 @ 引用即可移除");
        }).setVisible(true);
        input.requestFocusInWindow();
    }

    private void sendMessage() {
        String message = input.getText().trim();
        if (busy || closing || session == null || message.isBlank()) return;
        session.setApprovalPolicy((ApprovalPolicy) approvalPolicies.getSelectedItem());
        if (message.matches("^/(help|clear|compact|model|memory|skill|quit|exit|sysinfo|gen-skill)(?:\\s.*)?$")
                || message.startsWith("/skill-")) {
            status.setText("桌面版请使用界面控件；斜杠命令请在 CLI 中执行。");
            return;
        }
        boolean planning = message.startsWith("/plan ");
        workbench.startTurn(planning);
        progressView.scrollToTop();
        transcript.beginTurn(message);
        if (turnCount == 0) updateTitle(ConversationTitle.fallback(message));
        turnCount++;
        rounds.setText("当前对话 · " + turnCount + " 轮");
        usage.setText("正在生成…");
        input.setText("");
        confirmation.beginTurn();
        CancellationToken turn = new CancellationToken();
        currentTurn = turn;
        turn.register(() -> SwingUtilities.invokeLater(() -> {
            if (turn == currentTurn) confirmation.cancel();
        }));
        long generation = traceGeneration;
        boolean firstTurn = turnCount == 1;
        setBusy(true);
        status.setText("正在生成…");
        new SwingWorker<String, Update>() {
            @Override protected String doInBackground() {
                if (firstTurn) gitWorkspace.capture();
                return session.send(message, token -> publish(new Update(token, null)), turn,
                        event -> publish(new Update(null, event)), event -> publish(new Update(null, null, event)));
            }

            @Override protected void process(List<Update> chunks) {
                if (closing || generation != traceGeneration) return;
                for (Update update : chunks) {
                    if (update.trace() != null) {
                        TraceEvent event = update.trace();
                        trace.accept(event);
                        if (event.kind() == TraceEvent.Kind.TOOL || event.kind() == TraceEvent.Kind.MODEL_REQUEST
                                || event.kind() == TraceEvent.Kind.INPUT) refreshProgress();
                        if ("追加要求已生效".equals(event.title())) status.setText(event.title());
                        historySaveTimer.restart();
                        if (currentTurn == turn && event.kind() == TraceEvent.Kind.APPROVAL && event.phase() == TraceEvent.Phase.START) {
                            transcript.activity("正在等待操作批准…");
                        } else if (currentTurn == turn && event.kind() == TraceEvent.Kind.APPROVAL && event.phase() == TraceEvent.Phase.COMPLETE) {
                            transcript.resumeTool();
                        }
                        continue;
                    }
                    if (update.tool() != null) {
                        flushText();
                        transcript.tool(update.tool());
                        continue;
                    }
                    String token = update.text();
                    if (token.startsWith(AbstractLlmClient.USAGE_PREFIX)) {
                        String[] counts = token.substring(AbstractLlmClient.USAGE_PREFIX.length()).split(":");
                        if (counts.length == 3 || counts.length == 4) {
                            usage.setText("本轮 " + counts[2] + " tokens");
                            usage.setToolTipText("输入 " + counts[0] + " / 输出 " + counts[1]
                                    + (counts.length == 4 ? " / 缓存命中 " + counts[3] : ""));
                        }
                    } else if (AbstractLlmClient.REASONING_START.equals(token)) {
                        flushText();
                        transcript.beginReasoning();
                    } else if (AbstractLlmClient.REASONING_END.equals(token)) {
                        flushText();
                        transcript.endReasoning();
                    } else pendingText.append(token);
                }
            }

            @Override protected void done() {
                boolean failed = false;
                try {
                    get();
                    if (turn.isCancelled()) status.setText("已停止");
                    if ("正在生成…".equals(status.getText())) status.setText("就绪");
                } catch (Exception e) {
                    failed = true;
                    flushText();
                    transcript.endReasoning();
                    pendingText.append("\n请求失败：").append(errorMessage(e));
                    status.setText("请求失败，可重新发送");
                }
                flushText();
                if (session.progress().planning() && !failed && !turn.isCancelled())
                    status.setText("计划待确认，可在「任务」确认执行或发送调整要求");
                if (session.progress().pending()) status.setText("追加要求尚未执行，点击「任务 → 继续执行」处理");
                transcript.finish(failed ? "请求失败" : turn.isCancelled() ? "已停止" : "已完成");
                var journal = session.changes();
                int number = journal.turn();
                changes.open(journal, number);
                if (journal.hasCurrent()) {
                    var paths = journal.snapshot().stream().filter(edit -> edit.turn() == number)
                            .map(ChangeJournal.Edit::path).distinct().limit(3).toList();
                    transcript.changeLink(journal.currentSummary(), paths, path -> {
                        changes.openFile(journal, number, path);
                        workbench.select(Workbench.View.CHANGES);
                    });
                }
                if ("正在生成…".equals(usage.getText())) usage.setText("本地会话");
                currentTurn = null;
                setBusy(false);
                if (!closing) saveCurrentAsync();
                if (closing) shutdown();
            }
        }.execute();
    }

    private void resetChanges() {
        gitWorkspace = new GitWorkspace(workspace);
        changes.configure(gitWorkspace, this::rerunCheck);
        if (session == null) changes.clear();
        else changes.open(session.changes(), 0);
    }

    private void rerunCheck(ChangeJournal.CheckResult check) {
        if (busy || closing || session == null || check == null) return;
        confirmation.beginTurn();
        CancellationToken token = new CancellationToken();
        currentTurn = token;
        setBusy(true);
        status.setText("正在重新验证…");
        new SwingWorker<ToolResult, TraceEvent>() {
            @Override protected ToolResult doInBackground() {
                return session.rerunCheck(check, token, this::publish);
            }
            @Override protected void process(List<TraceEvent> events) { events.forEach(trace::accept); }
            @Override protected void done() {
                try {
                    var result = get();
                    status.setText(result.text().lines().findFirst().orElse("验证结束"));
                    changes.open(session.changes(), session.changes().turn());
                } catch (Exception error) {
                    status.setText("验证失败：" + errorMessage(error));
                } finally {
                    currentTurn = null;
                    setBusy(false);
                    if (closing) shutdown(); else saveCurrentAsync();
                }
            }
        }.execute();
    }

    private void rewindFiles(int completedTurn) {
        if (busy || closing || session == null) return;
        var paths = session.changes().pathsAfter(completedTurn);
        if (paths.isEmpty()) {
            status.setText("该答复后没有可恢复的文件工具写入记录。");
            return;
        }
        restoreChanges(completedTurn, paths, true);
    }

    private void undoChanges(int turn, List<String> paths) {
        restoreChanges(turn, paths, false);
    }

    private void restoreChanges(int turn, List<String> paths, boolean acrossTurns) {
        if (busy || closing || session == null || paths.isEmpty()) return;
        String action = acrossTurns ? "恢复到第 " + turn + " 轮结束时，撤销之后各轮的文件写入。"
                : "恢复到第 " + turn + " 轮写入前。";
        JTextArea details = new JTextArea(action + "\n撤销范围内新建且未再修改的文件将被删除。"
                + "\n保留对话和 Git 暂存区，跳过冲突文件。\n\n" + String.join("\n", paths), 9, 48);
        details.setEditable(false);
        details.setCaretPosition(0);
        if (JOptionPane.showConfirmDialog(this, new JScrollPane(details), "确认撤销文件修改",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.OK_OPTION) return;
        setBusy(true);
        var journal = session.changes();
        status.setText("正在核对文件并恢复…");
        new SwingWorker<ChangeJournal.UndoResult, Void>() {
            @Override protected ChangeJournal.UndoResult doInBackground() {
                return acrossTurns ? journal.rewindFiles(workspace, turn, paths) : journal.undo(workspace, turn, paths);
            }
            @Override protected void done() {
                try {
                    var result = get();
                    status.setText("已恢复 " + result.restored().size() + " 个文件，跳过 " + result.conflicts().size() + " 个");
                    changes.open(journal, acrossTurns ? 0 : turn);
                    if (!closing && !result.conflicts().isEmpty()) {
                        JTextArea explanation = new JTextArea(result.message(), 9, 48);
                        explanation.setEditable(false);
                        explanation.setCaretPosition(0);
                        JOptionPane.showMessageDialog(DesktopWindow.this, new JScrollPane(explanation),
                                "撤销结果", JOptionPane.WARNING_MESSAGE);
                    }
                } catch (Exception e) {
                    status.setText("撤销失败：" + errorMessage(e));
                } finally {
                    setBusy(false);
                    if (closing) shutdown(); else saveCurrentAsync();
                }
            }
        }.execute();
    }

    private void refreshProgress() {
        progressView.showProgress(session == null ? null : session.progress(),
                session == null ? null : session.changes().latestCheck(), busy || closing);
    }

    private void setBusy(boolean value) {
        changes.setBusy(value || closing);
        transcript.enableRewind(!value && !closing && session != null);
        busy = value;
        send.setEnabled(!value && session != null && !closing);
        attach.setEnabled(send.isEnabled());
        boolean executing = value && currentTurn != null;
        plan.setVisible(!executing && (session == null || !session.progress().planning()));
        steer.setVisible(executing);
        attach.setVisible(!executing);
        input.setRunning(executing);
        plan.setEnabled(send.isEnabled());
        proceed.setEnabled(send.isEnabled() && turnCount > 0);
        retryStep.setEnabled(send.isEnabled() && !session.progress().snapshot().steps().isEmpty());
        endPlan.setEnabled(send.isEnabled() && (session.progress().planning() || session.progress().pending() || retryStep.isEnabled()));
        proceed.setText(session != null && session.progress().planning() ? "确认执行" : "继续执行");
        proceed.setVisible(turnCount > 0 && !value);
        boolean needsConfirmation = session != null && (session.progress().planning() || session.progress().pending());
        DesktopTheme.button(proceed, needsConfirmation);
        retryStep.setVisible(retryStep.isEnabled());
        endPlan.setVisible(endPlan.isEnabled());
        steer.setEnabled(executing && !closing);
        refreshProgress();
        models.setEnabled(!value && session != null && !closing);
        thinkingDepth.setEnabled(!value && session != null && session.supportsThinkingDepth() && !closing);
        approvalPolicies.setEnabled(!value && session != null && !closing);
        settings.setEnabled(!value && !closing);
        stop.setEnabled(value && currentTurn != null && !closing);
        newChat.setEnabled(!value && session != null && !closing);
        newChatDirectory.setEnabled(!value && session != null && !closing);
        historyList.setEnabled(!value && !closing);
        refreshHistory.setEnabled(!value && !closing);
        actionLayout.show(actionHost, currentTurn != null && value ? "stop" : "send");
        stateDot.setForeground(value ? DesktopTheme.ACCENT : session == null ? DesktopTheme.AMBER : DesktopTheme.GREEN);
    }

    private void cancel() {
        confirmation.cancel();
        if (currentTurn != null) currentTurn.cancel();
        stop.setEnabled(false);
        status.setText("已请求停止，等待当前操作结束…");
    }

    private void closeWindow() {
        if (closing) return;
        closing = true;
        cancel();
        send.setEnabled(false);
        models.setEnabled(false);
        thinkingDepth.setEnabled(false);
        settings.setEnabled(false);
        newChat.setEnabled(false);
        newChatDirectory.setEnabled(false);
        historyList.setEnabled(false);
        refreshHistory.setEnabled(false);
        status.setText("正在保存会话并退出…");
        if (session != null && !busy) shutdown();
        else if (session == null && (initialization == null || initialization.isDone()) && !busy) shutdown();
        // 初始化或请求正在执行时，其 done 回调负责关闭服务。
    }

    private void shutdown() {
        queueHistorySave(snapshotCurrent());
        java.util.concurrent.Future<?> saved = lastHistorySave;
        new SwingWorker<Void, Void>() {
            @Override protected Void doInBackground() throws Exception {
                try { saved.get(); }
                finally { if (session != null) session.close(); }
                return null;
            }

            @Override protected void done() {
                try { get(); }
                catch (Exception e) { System.err.println("保存会话失败：" + errorMessage(e)); }
                disposeWindow();
            }
        }.execute();
    }

    private void disposeWindow() {
        historySaveTimer.stop();
        historyIo.shutdown();
        streamTimer.stop();
        dispose();
    }

    private void flushText() {
        if (pendingText.length() == 0) return;
        append(pendingText.toString());
        pendingText.setLength(0);
    }

    private void append(String text) { transcript.append(text); }

    private record Update(String text, ToolEvent tool, TraceEvent trace) {
        Update(String text, ToolEvent tool) { this(text, tool, null); }
    }

    private static String errorMessage(Exception error) {
        Throwable cause = error instanceof ExecutionException ? error.getCause() : error;
        return cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
    }
}
