package com.jiyingda.codly.desktop;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.jiyingda.codly.config.Config;
import com.jiyingda.codly.llm.GatewayLlmClient;
import com.jiyingda.codly.config.SettingsStore;
import com.jiyingda.codly.skill.Skill;
import com.jiyingda.codly.skill.SkillLoader;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.nio.file.Path;
import java.util.List;
import java.util.*;

/** 设置界面只编辑配置文档；校验、持久化和会话应用由独立服务处理。 */
final class SettingsDialog extends JDialog {
    private final SettingsStore store;
    private final SettingsStore.Document original;
    private final Runnable onSaved;
    private final JComboBox<String> provider = new JComboBox<>(new String[]{"qwen", "deepseek", Config.PROVIDER_GATEWAY});
    private final JCheckBox thinking = new JCheckBox("启用思考");
    private final Map<String, JTextField> fields = new LinkedHashMap<>();
    private final Map<String, JSpinner> limits = new LinkedHashMap<>();
    private final JSpinner checkpointDays = new JSpinner(new SpinnerNumberModel(0, 0, 3650, 1));
    private final JTextArea checks = new JTextArea(10, 45);
    private final JTextArea directories = new JTextArea(3, 45);
    private final JTextArea mcp = new JTextArea(16, 60);
    private final JTextPane preview = new JTextPane();
    private final JLabel feedback = new JLabel(" ");
    private final JButton probeButton = new JButton("测试模型连接");
    private ModelProbe activeProbe;
    private final JCheckBox cacheKey = new JCheckBox("按会话发送 prompt_cache_key");
    private final JButton fetchModels = new JButton("获取模型列表");
    private boolean fetching;
    private boolean scanning;
    private final JButton save = new JButton("保存并应用");
    private final JButton refresh = new JButton("刷新 Skills");
    private final JButton cancel = new JButton("取消");
    private final DefaultTableModel skills = new DefaultTableModel(new String[]{"默认激活", "名称", "说明"}, 0) {
        @Override public Class<?> getColumnClass(int column) { return column == 0 ? Boolean.class : String.class; }
        @Override public boolean isCellEditable(int row, int column) { return column == 0; }
    };
    private final JTable skillTable = new JTable(skills);
    private final Map<String, Skill> scanned = new HashMap<>();
    private final Set<String> initiallyEnabled = new LinkedHashSet<>();
    private boolean saving;
    private final JTabbedPane tabs = new JTabbedPane();
    private final JLabel skillSummary = DesktopTheme.label("正在扫描…", 11, DesktopTheme.MUTED, false);

    SettingsDialog(JFrame owner, SettingsStore store, SettingsStore.Document document, Runnable onSaved) {
        super(owner, document.original() == null ? "欢迎使用 Codly" : "Codly 设置", true);
        this.store = store;
        this.original = document;
        this.onSaved = onSaved;
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setMinimumSize(new Dimension(820, 620));
        setSize(960, 780);
        setLocationRelativeTo(owner);
        DesktopTheme.tabs(tabs);
        tabs.addTab("模型", modelPanel(document.values()));
        tabs.addTab("Skills", skillsPanel(document.values()));
        tabs.addTab("MCP", mcpPanel(document.values()));
        checks.setName("execution.checkCommands");
        JSONObject execution = document.values().getJSONObject("execution");
        if (execution != null) checks.setText(lines(execution.getJSONArray("checkCommands")));
        tabs.addTab("验证", section("验证命令 · 每行一条",
                "例如 mvn test。仅在助手实际运行相同命令时记录结果，保存不会执行命令或授予权限。",
                new JScrollPane(checks)));
        checkpointDays.setName("execution.checkpointDays");
        if (execution != null) checkpointDays.setValue(execution.getIntValue("checkpointDays"));
        JPanel retention = new JPanel(new FlowLayout(FlowLayout.LEADING));
        retention.add(new JLabel("文件快照保留天数"));
        retention.add(checkpointDays);
        retention.add(new JLabel("0 表示不按时间清理，最长 3650 天"));
        JPanel checkpoints = new JPanel(new BorderLayout());
        checkpoints.add(section("检查点", "打开和保存会话时清理过期快照。清理后无法撤销对应修改，文件和对话不受影响。", retention),
                BorderLayout.NORTH);
        tabs.addTab("检查点", checkpoints);
        JPanel budget = new JPanel(new GridLayout(0, 2, 14, 12));
        addLimit(budget, execution, "maxRequests", "模型请求次数", 50, 1, 500);
        addLimit(budget, execution, "maxToolCalls", "工具调用次数", 150, 1, 2000);
        addLimit(budget, execution, "maxTurnSeconds", "执行秒数", 1800, 1, 86400);
        addLimit(budget, execution, "maxTokens", "累计 Token（0 不限制）", 0, 0, 100000000);
        addLimit(budget, execution, "maxRepeatedBatches", "连续相同工具请求", 5, 1, 500);
        JPanel budgetPage = new JPanel(new BorderLayout());
        budgetPage.add(section("单轮执行预算", "每条用户消息重新计数。Token 按主请求实际返回的用量统计。", budget), BorderLayout.NORTH);
        tabs.addTab("执行预算", budgetPage);
        DesktopTheme.button(save, true);
        DesktopTheme.button(cancel, false);
        DesktopTheme.button(refresh, false);
        feedback.setFont(DesktopTheme.font(11, false));
        feedback.setForeground(DesktopTheme.MUTED);
        feedback.setName("settings.feedback");
        feedback.setText("测试仅发送一条简短消息，可能产生少量费用。无需测试也可保存。");
        probeButton.setName("model.probe");
        save.setName("settings.save");
        probeButton.addActionListener(event -> testModel());
        DesktopTheme.button(probeButton, false);
        tabs.addChangeListener(event -> probeButton.setVisible(tabs.getSelectedIndex() == 0));
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        actions.setOpaque(false);
        actions.add(probeButton);
        actions.add(cancel);
        actions.add(save);
        JPanel footer = new JPanel(new BorderLayout(0, 8));
        footer.setOpaque(false);
        footer.add(feedback, BorderLayout.CENTER);
        footer.add(actions, BorderLayout.SOUTH);
        JPanel content = new JPanel(new BorderLayout(0, 20));
        content.setBackground(DesktopTheme.BACKGROUND);
        content.setBorder(BorderFactory.createEmptyBorder(22, 20, 16, 20));
        JPanel heading = new JPanel(new BorderLayout(0, 8));
        heading.setOpaque(false);
        heading.add(DesktopTheme.label(document.original() == null ? "连接模型，开始第一个任务" : "设置工作台", 23, DesktopTheme.TEXT, true), BorderLayout.NORTH);
        JLabel location = DesktopTheme.label("配置保存在本机 · " + Config.getConfigPath(), 11, DesktopTheme.MUTED, false);
        location.setToolTipText(Config.getConfigPath());
        heading.add(location, BorderLayout.CENTER);
        content.add(heading, BorderLayout.NORTH);
        content.add(tabs, BorderLayout.CENTER);
        content.add(footer, BorderLayout.SOUTH);
        setContentPane(content);
        save.addActionListener(event -> save());
        cancel.addActionListener(event -> dispose());
        getRootPane().registerKeyboardAction(event -> { if (!saving) dispose(); },
                KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
        reloadSkills();
    }

    void selectSection(int section) { tabs.setSelectedIndex(Math.max(0, Math.min(2, section))); }

    private JComponent modelPanel(JSONObject values) {
        JPanel content = new JPanel();
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setBackground(DesktopTheme.BACKGROUND);
        content.setBorder(DesktopTheme.padding(0, 4));
        JPanel general = new JPanel(new GridBagLayout());
        general.setOpaque(false);
        provider.setName("provider");
        provider.setFont(DesktopTheme.font(13, false));
        provider.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focused) {
                String label = "deepseek".equals(value) ? "DeepSeek" : "通义千问 / Qwen";
                if (Config.PROVIDER_GATEWAY.equals(value)) {
                    JTextField name = fields.get(Config.PROVIDER_GATEWAY + ".name");
                    label = name == null || name.getText().isBlank() ? "OpenAI 兼容网关" : "OpenAI 兼容 · " + name.getText();
                }
                return super.getListCellRendererComponent(list, label, index, selected, focused);
            }
        });
        provider.setSelectedItem(values.getString("provider") == null ? "qwen" : values.getString("provider").trim().toLowerCase());
        thinking.setOpaque(false);
        thinking.setSelected(values.getBooleanValue("enableThinking"));
        row(general, 0, "当前服务商", provider);
        row(general, 1, "思考模式", thinking);
        content.add(section("模型服务", "选择当前会话使用的模型服务商。", general));
        content.add(Box.createVerticalStrut(14));
        CardLayout layout = new CardLayout();
        JPanel cards = new JPanel(layout) {
            @Override public Dimension getPreferredSize() {
                for (Component component : getComponents()) if (component.isVisible()) return component.getPreferredSize();
                return super.getPreferredSize();
            }
            @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }
        };
        cards.setOpaque(false);
        cards.setAlignmentX(LEFT_ALIGNMENT);
        JPanel qwen = new JPanel(new GridBagLayout());
        qwen.setOpaque(false);
        row(qwen, 0, "API Key", field("qwen.key", values.getString("apiKey"), true));
        row(qwen, 1, "API URL", field("qwen.url", values.getString("apiUrl"), false));
        row(qwen, 2, "默认模型", field("qwen.model", values.getString("defaultModel"), false));
        row(qwen, 3, "可选模型", field("qwen.models", join(values.getJSONArray("availableModels")), false));
        fields.get("qwen.models").setToolTipText("多个模型用逗号分隔");
        cards.add(section("通义千问", "API URL 留空使用默认地址；可选模型用逗号分隔。", qwen), "qwen");
        JSONObject deepseek = values.getJSONObject("deepseek");
        if (deepseek == null) deepseek = new JSONObject();
        JPanel deep = new JPanel(new GridBagLayout());
        deep.setOpaque(false);
        row(deep, 0, "API Key", field("deepseek.key", deepseek.getString("apiKey"), true));
        row(deep, 1, "API URL", field("deepseek.url", deepseek.getString("apiUrl"), false));
        row(deep, 2, "默认模型", field("deepseek.model", deepseek.getString("model"), false));
        row(deep, 3, "可选模型", field("deepseek.models", join(deepseek.getJSONArray("availableModels")), false));
        row(deep, 4, "思考强度", field("deepseek.effort", deepseek.getString("reasoningEffort"), false));
        fields.get("deepseek.effort").setToolTipText("none / low / high / max，留空使用 high");
        cards.add(section("DeepSeek", "默认模型留空使用 deepseek-flash；思考强度默认为 high。", deep), "deepseek");
        cards.add(gatewayPanel(values.getJSONObject(Config.PROVIDER_GATEWAY)), Config.PROVIDER_GATEWAY);
        layout.show(cards, (String) provider.getSelectedItem());
        provider.addActionListener(event -> {
            layout.show(cards, (String) provider.getSelectedItem());
            feedback.setText("切换服务商后可重新测试。");
            content.revalidate();
        });
        content.add(cards);
        content.add(Box.createVerticalStrut(14));
        JPanel search = new JPanel(new GridBagLayout());
        search.setOpaque(false);
        row(search, 0, "API Key", field("iqs.key", values.getString("iqsApiKey"), true));
        content.add(section("联网搜索 · 可选", "配置通义搜索密钥，让 Codly 获取互联网信息。", search));
        content.add(Box.createVerticalGlue());
        for (Component component : content.getComponents()) {
            if (component instanceof JComponent child) child.setAlignmentX(LEFT_ALIGNMENT);
        }
        return DesktopTheme.scroll(content, DesktopTheme.BACKGROUND);
    }

    private JPanel gatewayPanel(JSONObject settings) {
        if (settings == null) settings = new JSONObject();
        String prefix = Config.PROVIDER_GATEWAY + ".";
        JPanel panel = new JPanel(new GridBagLayout());
        panel.setOpaque(false);
        row(panel, 0, "服务名称", field(prefix + "name", settings.getString("name"), false));
        row(panel, 1, "Base URL", field(prefix + "url", settings.getString("baseURL"), false));
        row(panel, 2, "API Key", field(prefix + "key", settings.getString("apiKey"), true));
        row(panel, 3, "默认模型", field(prefix + "model", settings.getString("model"), false));
        JPanel models = new JPanel(new BorderLayout(8, 0));
        models.setOpaque(false);
        models.add(field(prefix + "models", join(settings.getJSONArray("availableModels")), false));
        fetchModels.addActionListener(event -> discoverModels(prefix));
        models.add(fetchModels, BorderLayout.EAST);
        row(panel, 4, "可选模型", models);
        row(panel, 5, "思考强度", field(prefix + "effort", settings.getString("reasoningEffort"), false));
        cacheKey.setOpaque(false);
        cacheKey.setSelected(settings.getBooleanValue("setCacheKey"));
        row(panel, 6, "缓存", cacheKey);
        return section("OpenAI 兼容网关", "Base URL 填至 /v1。可选模型用逗号分隔，获取列表会替换候选项并保留默认模型。", panel);
    }

    private void discoverModels(String prefix) {
        String url = text(prefix + "url");
        String key = text(prefix + "key");
        fetching = true;
        setProbeBusy(prefix, true);
        feedback.setText("正在获取网关模型…");
        new SwingWorker<List<String>, Void>() {
            @Override protected List<String> doInBackground() throws Exception {
                return GatewayLlmClient.discover(url, key);
            }
            @Override protected void done() {
                if (!isDisplayable()) return;
                fetching = false;
                setProbeBusy(prefix, false);
                try {
                    var ids = get();
                    fields.get(prefix + "models").setText(String.join(", ", ids));
                    if (text(prefix + "model").isBlank()) fields.get(prefix + "model").setText(ids.get(0));
                    feedback.setText("已获取 " + ids.size() + " 个模型，保存后生效。");
                } catch (Exception error) {
                    feedback.setText("获取模型失败，请检查 Base URL、API Key 和网络。已保留原列表。");
                }
            }
        }.execute();
    }

    private void setProbeBusy(String prefix, boolean busy) {
        provider.setEnabled(!busy);
        fields.forEach((name, field) -> field.setEditable(!busy || !name.startsWith(prefix)));
        save.setEnabled(!busy && !scanning);
        fetchModels.setEnabled(!busy);
        probeButton.setEnabled(!busy);
    }

    private static JPanel section(String title, String description, JComponent body) {
        JPanel card = DesktopTheme.rounded(DesktopTheme.SURFACE, DesktopTheme.LINE, 16);
        card.setLayout(new BorderLayout(0, 12));
        card.setBorder(DesktopTheme.padding(16, 18));
        JPanel heading = new JPanel(new BorderLayout(0, 6));
        heading.setOpaque(false);
        heading.add(DesktopTheme.label(title, 14, DesktopTheme.TEXT, true), BorderLayout.NORTH);
        heading.add(DesktopTheme.label(description, 11, DesktopTheme.MUTED, false), BorderLayout.CENTER);
        card.add(heading, BorderLayout.NORTH);
        card.add(body, BorderLayout.CENTER);
        card.setAlignmentX(LEFT_ALIGNMENT);
        card.setMaximumSize(new Dimension(Integer.MAX_VALUE, card.getPreferredSize().height));
        return card;
    }

    private JComponent skillsPanel(JSONObject values) {
        directories.setName("skills.directories");
        skillTable.setName("skills.enabled");
        JSONObject config = values.getJSONObject("skills");
        if (config != null) {
            directories.setText(lines(config.getJSONArray("directories")));
            if (config.getJSONArray("enabled") != null) initiallyEnabled.addAll(config.getJSONArray("enabled").toJavaList(String.class));
        }
        DesktopTheme.field(directories);
        JPanel top = new JPanel(new BorderLayout(0, 8));
        top.setOpaque(false);
        JLabel root = DesktopTheme.label("默认来源  " + SkillLoader.skillsRoot(), 11, DesktopTheme.MUTED, false);
        root.setToolTipText(SkillLoader.skillsRoot().toString());
        top.add(root, BorderLayout.NORTH);
        JPanel source = new JPanel(new BorderLayout(0, 6));
        source.setOpaque(false);
        source.add(DesktopTheme.label("额外目录 · 每行一个绝对路径，支持 ~/", 12, DesktopTheme.TEXT, true), BorderLayout.NORTH);
        source.add(DesktopTheme.scroll(directories, DesktopTheme.SURFACE), BorderLayout.CENTER);
        top.add(source, BorderLayout.CENTER);
        refresh.addActionListener(event -> reloadSkills());
        JPanel scan = new JPanel(new BorderLayout());
        scan.setOpaque(false);
        scan.add(skillSummary, BorderLayout.WEST);
        scan.add(refresh, BorderLayout.EAST);
        top.add(scan, BorderLayout.SOUTH);
        skillTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        skillTable.setRowHeight(32);
        skillTable.setFont(DesktopTheme.font(12, false));
        skillTable.setShowGrid(false);
        skillTable.setIntercellSpacing(new Dimension(0, 0));
        skillTable.setSelectionBackground(DesktopTheme.TINT);
        skillTable.setSelectionForeground(DesktopTheme.TEXT);
        skillTable.getTableHeader().setFont(DesktopTheme.font(11, true));
        skillTable.getTableHeader().setBackground(DesktopTheme.BACKGROUND);
        skillTable.getTableHeader().setPreferredSize(new Dimension(0, 32));
        skillTable.getColumnModel().getColumn(0).setMaxWidth(85);
        skillTable.getSelectionModel().addListSelectionListener(event -> {
            int selected = skillTable.getSelectedRow();
            if (selected < 0) return;
            Skill skill = scanned.get((String) skills.getValueAt(selected, 1));
            preview.setText(skill == null ? "未找到此 Skill，请检查目录后刷新。" :
                    skill.getDir().resolve("SKILL.md") + "\n\n" + skill.toFullPromptSection());
            preview.setCaretPosition(0);
        });
        preview.setEditable(false);
        preview.setText("选择一个 Skill 查看说明与完整内容。");
        DesktopTheme.field(preview);
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, DesktopTheme.scroll(skillTable, DesktopTheme.SURFACE), DesktopTheme.scroll(preview, DesktopTheme.SURFACE));
        split.setResizeWeight(0.52);
        split.setBorder(BorderFactory.createEmptyBorder());
        split.setDividerSize(8);
        JPanel panel = new JPanel(new BorderLayout(0, 8));
        panel.setBackground(DesktopTheme.BACKGROUND);
        panel.setBorder(BorderFactory.createEmptyBorder(0, 4, 0, 4));
        panel.add(top, BorderLayout.NORTH);
        panel.add(split, BorderLayout.CENTER);
        panel.add(DesktopTheme.label("勾选后保存即可激活 · 同名 Skill 优先使用默认目录", 11, DesktopTheme.MUTED, false), BorderLayout.SOUTH);
        return panel;
    }

    private JComponent mcpPanel(JSONObject values) {
        mcp.setName("mcpServers");
        Object storedServers = values.get("mcpServers");
        mcp.setText(storedServers == null ? "{}" : JSON.toJSONString(storedServers, true));
        DesktopTheme.field(mcp);
        mcp.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
        mcp.setBackground(DesktopTheme.CODE);
        JPanel panel = new JPanel(new BorderLayout(0, 8));
        panel.setBackground(DesktopTheme.BACKGROUND);
        panel.setBorder(BorderFactory.createEmptyBorder(0, 4, 0, 4));
        JPanel heading = new JPanel(new BorderLayout(0, 8));
        heading.setOpaque(false);
        heading.add(DesktopTheme.label("MCP 服务器", 16, DesktopTheme.TEXT, true), BorderLayout.NORTH);
        heading.add(DesktopTheme.label("支持 HTTP / Streamable HTTP；保存后在下次对话自动连接，可先测试连接。", 12, DesktopTheme.MUTED, false), BorderLayout.CENTER);
        panel.add(heading, BorderLayout.NORTH);
        panel.add(DesktopTheme.scroll(mcp, DesktopTheme.CODE), BorderLayout.CENTER);
        JPanel controls = new JPanel(new FlowLayout(FlowLayout.LEFT));
        controls.setOpaque(false);
        JButton validate = DesktopTheme.button("校验 MCP", false);
        validate.addActionListener(event -> {
            try { SettingsStore.parseMcp(mcp.getText()); feedback.setText("MCP 配置格式有效。"); }
            catch (IllegalArgumentException e) { feedback.setText(e.getMessage()); }
        });
        controls.add(validate);
        JButton format = DesktopTheme.button("格式化 JSON", false);
        format.addActionListener(event -> {
            try { mcp.setText(JSON.toJSONString(SettingsStore.parseMcp(mcp.getText()), true)); }
            catch (IllegalArgumentException e) { feedback.setText(e.getMessage()); }
        });
        controls.add(format);
        JButton test = DesktopTheme.button("测试连接", false);
        test.setName("mcp.testConnection");
        test.addActionListener(event -> {
            final JSONObject servers;
            try { servers = SettingsStore.parseMcp(mcp.getText()); }
            catch (IllegalArgumentException error) { feedback.setText(error.getMessage()); return; }
            test.setEnabled(false);
            feedback.setText("正在连接 MCP 并发现工具…");
            new SwingWorker<String, Void>() {
                @Override protected String doInBackground() {
                    try (var registry = new com.jiyingda.codly.mcp.McpRegistry(servers)) {
                        registry.load(new com.jiyingda.codly.core.CancellationToken(), null);
                        return registry.status();
                    }
                }
                @Override protected void done() {
                    test.setEnabled(true);
                    if (!isDisplayable()) return;
                    try {
                        JTextArea result = new JTextArea(get(), 8, 55);
                        result.setEditable(false); result.setLineWrap(true); result.setWrapStyleWord(true);
                        DesktopTheme.field(result);
                        JOptionPane.showMessageDialog(SettingsDialog.this, new JScrollPane(result), "MCP 连接结果", JOptionPane.INFORMATION_MESSAGE);
                        feedback.setText("MCP 连接测试完成；保存后应用配置。");
                    } catch (Exception error) { feedback.setText("MCP 连接测试失败。"); }
                }
            }.execute();
        });
        controls.add(test);
        panel.add(controls, BorderLayout.SOUTH);
        return panel;
    }

    private void reloadSkills() {
        Set<String> enabled = skills.getRowCount() == 0 ? new LinkedHashSet<>(initiallyEnabled) : selectedSkills();
        List<String> paths = parseLines(directories.getText());
        scanning = true;
        refresh.setEnabled(false);
        save.setEnabled(false);
        new SwingWorker<List<Skill>, Void>() {
            @Override protected List<Skill> doInBackground() { return SkillLoader.loadAll(SkillLoader.roots(paths)); }
            @Override protected void done() {
                try {
                    List<Skill> available = get();
                    scanned.clear();
                    skills.setRowCount(0);
                    for (Skill skill : available) {
                        scanned.put(skill.getName(), skill);
                        skills.addRow(new Object[]{enabled.contains(skill.getName()), skill.getName(), skill.getDescription()});
                    }
                    for (String missing : enabled) {
                        if (!scanned.containsKey(missing)) skills.addRow(new Object[]{true, missing, "未找到，请检查目录"});
                    }
                    skillSummary.setText("已扫描 " + available.size() + " 个 Skill");
                } catch (Exception e) { skillSummary.setText("无法扫描，请检查目录。"); }
                scanning = false;
                refresh.setEnabled(true);
                save.setEnabled(activeProbe == null && !fetching);
            }
        }.execute();
    }

    private JTextField field(String name, String value, boolean secret) {
        JTextField field = secret ? new JPasswordField(30) : new JTextField(30);
        DesktopTheme.field(field);
        field.setName(name);
        field.setText(value == null ? "" : value);
        if (name.startsWith("qwen.") || name.startsWith("deepseek.") || name.startsWith(Config.PROVIDER_GATEWAY + ".")) {
            field.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
                public void insertUpdate(javax.swing.event.DocumentEvent e) { changed(); }
                public void removeUpdate(javax.swing.event.DocumentEvent e) { changed(); }
                public void changedUpdate(javax.swing.event.DocumentEvent e) { changed(); }
                private void changed() { feedback.setText("配置已修改，可重新测试。测试仅发送简短消息，可能产生少量费用。"); }
            });
        }
        fields.put(name, field);
        return field;
    }

    private static void row(JPanel panel, int row, String label, JComponent field) {
        GridBagConstraints constraints = new GridBagConstraints();
        constraints.gridx = 0;
        constraints.gridy = row;
        constraints.anchor = GridBagConstraints.WEST;
        constraints.insets = new Insets(7, 8, 7, 8);
        panel.add(DesktopTheme.label(label, 12, DesktopTheme.MUTED, false), constraints);
        constraints.gridx = 1;
        constraints.weightx = 1;
        constraints.fill = GridBagConstraints.HORIZONTAL;
        panel.add(field, constraints);
    }

    private Set<String> selectedSkills() {
        if (skillTable.isEditing()) skillTable.getCellEditor().stopCellEditing();
        Set<String> names = new LinkedHashSet<>();
        for (int i = 0; i < skills.getRowCount(); i++) {
            if (Boolean.TRUE.equals(skills.getValueAt(i, 0))) names.add((String) skills.getValueAt(i, 1));
        }
        return names;
    }

    private JSONObject collect() {
        JSONObject values = JSON.parseObject(JSON.toJSONString(original.values()));
        values.put("provider", provider.getSelectedItem());
        values.put("enableThinking", thinking.isSelected());
        put(values, "apiKey", "qwen.key");
        put(values, "apiUrl", "qwen.url");
        put(values, "defaultModel", "qwen.model");
        values.put("availableModels", new JSONArray(parseModels(text("qwen.models"))));
        put(values, "iqsApiKey", "iqs.key");
        JSONObject deepseek = values.getJSONObject("deepseek");
        if (deepseek == null) deepseek = new JSONObject(true);
        put(deepseek, "apiKey", "deepseek.key");
        put(deepseek, "apiUrl", "deepseek.url");
        put(deepseek, "model", "deepseek.model");
        put(deepseek, "reasoningEffort", "deepseek.effort");
        deepseek.put("availableModels", new JSONArray(parseModels(text("deepseek.models"))));
        values.put("deepseek", deepseek);
        String prefix = Config.PROVIDER_GATEWAY + ".";
        JSONObject gateway = values.getJSONObject(Config.PROVIDER_GATEWAY);
        if (gateway != null || Config.PROVIDER_GATEWAY.equals(provider.getSelectedItem())
                || !text(prefix + "url").isBlank() || !text(prefix + "key").isBlank()) {
            if (gateway == null) gateway = new JSONObject(true);
            put(gateway, "name", prefix + "name");
            put(gateway, "baseURL", prefix + "url");
            put(gateway, "apiKey", prefix + "key");
            put(gateway, "model", prefix + "model");
            put(gateway, "reasoningEffort", prefix + "effort");
            gateway.put("setCacheKey", cacheKey.isSelected());
            gateway.put("availableModels", new JSONArray(parseModels(text(prefix + "models"))));
            values.put(Config.PROVIDER_GATEWAY, gateway);
        }
        JSONObject skillConfig = values.getJSONObject("skills");
        if (skillConfig == null) skillConfig = new JSONObject(true);
        skillConfig.put("directories", new JSONArray(parseLines(directories.getText())));
        skillConfig.put("enabled", new JSONArray(new ArrayList<>(selectedSkills())));
        values.put("skills", skillConfig);
        values.put("mcpServers", SettingsStore.parseMcp(mcp.getText()));
        JSONObject execution = values.getJSONObject("execution");
        if (!checks.getText().isBlank() || execution != null && execution.containsKey("checkCommands")) {
            if (execution == null) execution = new JSONObject(true);
            execution.put("checkCommands", new JSONArray(parseLines(checks.getText())));
            values.put("execution", execution);
        }
        try { checkpointDays.commitEdit(); }
        catch (java.text.ParseException e) { throw new IllegalArgumentException("请输入 0–3650 之间的整数天数"); }
        int days = (Integer) checkpointDays.getValue();
        if (days > 0 || execution != null && execution.containsKey("checkpointDays")) {
            if (execution == null) execution = new JSONObject(true);
            execution.put("checkpointDays", days);
            values.put("execution", execution);
        }
        if (execution == null) execution = new JSONObject(true);
        for (var limit : limits.entrySet()) {
            try { limit.getValue().commitEdit(); }
            catch (java.text.ParseException error) { throw new IllegalArgumentException("执行预算必须是范围内的整数"); }
            execution.put(limit.getKey(), limit.getValue().getValue());
        }
        values.put("execution", execution);
        SettingsStore.validate(values);
        return values;
    }

    private void addLimit(JPanel panel, JSONObject settings, String key, String title, int initial, int min, int max) {
        int value = settings != null && settings.get(key) != null ? settings.getIntValue(key) : initial;
        var spinner = new JSpinner(new SpinnerNumberModel(Math.max(min, Math.min(max, value)), min, max, 1));
        spinner.setName("execution." + key);
        limits.put(key, spinner);
        panel.add(new JLabel(title));
        panel.add(spinner);
    }

    private void put(JSONObject values, String key, String field) { values.put(key, text(field)); }

    private String text(String name) {
        JTextField field = fields.get(name);
        if (field instanceof JPasswordField password) {
            char[] chars = password.getPassword();
            try { return new String(chars).trim(); }
            finally { Arrays.fill(chars, '\0'); }
        }
        return field.getText().trim();
    }

    private void modelFeedback(String prefix, ModelProbe.Result result) {
        feedback.setText(result.message());
        if (result.field() != null) {
            tabs.setSelectedIndex(0);
            JTextField field = fields.get(prefix + result.field());
            field.scrollRectToVisible(field.getVisibleRect());
            field.requestFocusInWindow();
        }
    }

    private void testModel() {
        if (activeProbe != null || saving) return;
        String selected = (String) provider.getSelectedItem();
        String prefix = selected + ".";
        String key = text(prefix + "key");
        String model = text(prefix + "model");
        if (key.isBlank()) {
            modelFeedback(prefix, new ModelProbe.Result("key", "请填写 API Key。"));
            return;
        }
        if (!"deepseek".equals(selected) && model.isBlank()) {
            modelFeedback(prefix, new ModelProbe.Result("model", "请填写默认模型。"));
            return;
        }
        ModelProbe probe;
        try {
            probe = new ModelProbe(selected, key, text(prefix + "url"), model);
        } catch (IllegalArgumentException e) {
            modelFeedback(prefix, new ModelProbe.Result("url", "请检查 API URL 和 API Key 格式。"));
            return;
        }
        activeProbe = probe;
        setProbeBusy(prefix, true);
        feedback.setText("正在测试模型连接…");
        new SwingWorker<ModelProbe.Result, Void>() {
            @Override protected ModelProbe.Result doInBackground() { return probe.run(); }
            @Override protected void done() {
                if (!isDisplayable()) return;
                activeProbe = null;
                setProbeBusy(prefix, false);
                try { modelFeedback(prefix, get()); }
                catch (Exception e) { feedback.setText("测试未完成，请稍后重试。"); }
            }
        }.execute();
    }

    @Override public void dispose() {
        if (activeProbe != null) activeProbe.cancel();
        super.dispose();
    }

    private void save() {
        JSONObject values;
        try { values = collect(); }
        catch (IllegalArgumentException e) { feedback.setText(e.getMessage()); return; }
        saving = true;
        probeButton.setEnabled(false);
        save.setEnabled(false);
        cancel.setEnabled(false);
        refresh.setEnabled(false);
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        feedback.setText("正在保存…");
        new SwingWorker<Void, Void>() {
            @Override protected Void doInBackground() throws Exception {
                store.save(new SettingsStore.Document(values, original.original()));
                return null;
            }
            @Override protected void done() {
                try {
                    get();
                    dispose();
                    onSaved.run();
                } catch (Exception e) {
                    saving = false;
                    probeButton.setEnabled(true);
                    save.setEnabled(true);
                    cancel.setEnabled(true);
                    refresh.setEnabled(true);
                    setDefaultCloseOperation(DISPOSE_ON_CLOSE);
                    Throwable cause = e.getCause() == null ? e : e.getCause();
                    feedback.setText(cause.getMessage());
                }
            }
        }.execute();
    }

    private static List<String> parseModels(String text) {
        return Arrays.stream(text.split("[,\\n]")).map(String::trim).filter(value -> !value.isEmpty()).distinct().toList();
    }

    private static List<String> parseLines(String text) {
        return text.lines().map(String::trim).filter(value -> !value.isEmpty()).distinct().toList();
    }

    private static String join(JSONArray array) { return array == null ? "" : String.join(", ", array.toJavaList(String.class)); }
    private static String lines(JSONArray array) { return array == null ? "" : String.join("\n", array.toJavaList(String.class)); }
}
