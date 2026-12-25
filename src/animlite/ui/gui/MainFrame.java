package animlite.ui.gui;

import animlite.backend.ComfyUIBackend;
import animlite.backend.GenerationRequest;
import animlite.backend.ImageBackend;
import animlite.exception.BackendException;
import animlite.model.CharacterCard;
import animlite.model.GenParams;
import animlite.model.ModelKind;
import animlite.model.RefCard;
import animlite.service.AppSettings;
import animlite.service.CharacterRepository;
import animlite.service.HistoryStore;
import animlite.service.LocalModelCatalog;
import animlite.service.ModelRefreshService;
import animlite.service.PromptBundle;
import animlite.service.PromptComposer;
import animlite.service.PromptLibraryService;
import animlite.service.PromptPolishService;
import animlite.service.TaskQueue;
import animlite.workflow.NodeType;
import animlite.workflow.WorkflowNode;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Image;
import java.awt.Insets;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.ImageIcon;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingConstants;
import javax.swing.Timer;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/**
 * 主窗口（Swing 版）：左侧角色库列表，右侧 refcard / 参数 / 提示词预览，下方任务队列表。
 *
 * 2026-12 改版要点：
 *   - 角色列表来自 Anima 角色库快照（CharacterRepository.reload）；
 *   - 右侧详情 = RefCard（只读视图），也是提示词身份块的来源；
 *   - 「采集新角色…」：Java 本地轻量采集（Danbooru + 可选 LLM），保存到 data/cards；
 *   - 「从 Anima 后端采集（可选）…」：原来的 Anima 大项目后端路径；
 *   - 新增「使用引导」与「创作词」。
 *
 * 线程模型（答辩必问）：
 *   - 所有界面操作都在 EDT（事件分发线程）里做，Swing 组件不是线程安全的；
 *   - 耗时的出图任务不在这里做，交给 TaskQueue 的工作线程；
 *   - 界面靠一个 Timer 每 400ms 从队列取快照刷新，不阻塞、不自己轮询后端。
 */
public class MainFrame extends JFrame {

    private static final long serialVersionUID = 1L;

    static {
        // 外观必须在任何 Swing 组件创建前装好；重复调用是幂等的。
        Theme.install();
    }

    private final Path root;
    private final CharacterRepository cards;
    private final PromptComposer composer;
    private final TaskQueue queue;
    private final HistoryStore history;
    private final ImageBackend backend;
    private final String animaUrl;
    private final Path animaRoot;
    /** 提示词润色（LLM）；配置从 data/settings.json / 环境变量读取。 */
    private final PromptPolishService polishService;
    private final JButton polishButton = Theme.button("润色…", Theme.Kind.GHOST);
    /** 本地模型扫描（data/settings.json → comfyRoot），20 秒自动检测变化。 */
    private final LocalModelCatalog modelCatalog;
    private final ModelRefreshService modelRefresh;
    /** 节点工作流定义（编译预览 / 状态显示用；真实提交由后端使用同一份定义）。 */
    private final animlite.workflow.WorkflowGraph workflowGraph;

    private final CardTableModel cardModel = new CardTableModel();
    private final TaskTableModel taskModel;
    private final JTable cardTable = new JTable(cardModel);
    private final JTable taskTable;
    /** 左侧角色搜索框；本地新增角色后清空它，保证新角色能立刻被选中显示。 */
    private final JTextField filterField = new JTextField();

    private final JLabel titleLabel = new JLabel("未选择角色");
    private final JLabel metaLabel = new JLabel(" ");
    private final JTextArea tagArea = new JTextArea(5, 30);
    private final JTextArea previewArea = new JTextArea(4, 30);
    private final JTextField extraTagsField = new JTextField();
    private final JTextField negativeTagsField = new JTextField();
    private final PromptLibraryService promptLibrary;
    private final JLabel cardPreviewLabel = new JLabel("暂无预览", SwingConstants.CENTER);
    private Path currentCardPreview;
    private final JComboBox<String> workflowBox = new JComboBox<>();
    private final JComboBox<String> modelBox = new JComboBox<>();
    private boolean populatingOptions;
    /** 当前后端是否处于离线占位（工作流 / 底模列表为空）；状态栏据此常驻提示。 */
    private boolean offlineMode;
    private final JSpinner widthSpinner = intSpinner(832, 64, 2048, 8);
    private final JSpinner heightSpinner = intSpinner(1216, 64, 2048, 8);
    private final JSpinner stepsSpinner = intSpinner(10, 1, 100, 1);
    private final JSpinner cfgSpinner = decSpinner(1.0, 0.0, 30.0, 0.5);
    private final JTextField seedField = new JTextField("-1", 10);
    private final JLabel statusLabel = new JLabel("就绪");
    private final JLabel modeLabel = new JLabel("文生图");
    /** 操作反馈（showMessage）保留到 statusMessageUntil；此前不让 400ms 定时器覆盖。 */
    private long statusMessageUntil;
    /** 已经提示过终态的任务（taskId:状态），避免定时器每 400ms 重复提示。 */
    private final java.util.Set<String> notifiedTerminal = new java.util.HashSet<>();
    /** 左侧「角色库」标题旁的数量胶囊。 */
    private final JLabel cardCountLabel = Theme.pill("0", Theme.ACCENT_SOFT, Theme.ACCENT);

    /** 整数参数框：编辑器格式用 "0"，默认格式会带千分位，显示成 1,024。 */
    private static JSpinner intSpinner(int value, int min, int max, int step) {
        JSpinner spinner = new JSpinner(new SpinnerNumberModel(value, min, max, step));
        spinner.setEditor(new JSpinner.NumberEditor(spinner, "0"));
        spinner.setPreferredSize(new Dimension(90, 24));
        return spinner;
    }

    /** 小数参数框（CFG）：固定一位小数。 */
    private static JSpinner decSpinner(double value, double min, double max, double step) {
        JSpinner spinner = new JSpinner(new SpinnerNumberModel(value, min, max, step));
        spinner.setEditor(new JSpinner.NumberEditor(spinner, "0.0"));
        spinner.setPreferredSize(new Dimension(80, 24));
        return spinner;
    }

    /** 兼容旧调用（截图 / 其他入口）：未指定依赖时按 root 自动装配。 */
    public MainFrame(Path root, CharacterRepository cards, PromptComposer composer,
                     TaskQueue queue, HistoryStore history, ImageBackend backend) {
        this(root, cards, composer, queue, history, backend,
            "http://127.0.0.1:8000", Paths.get("D:/AI/Anima"), null, null);
    }

    public MainFrame(Path root, CharacterRepository cards, PromptComposer composer,
                     TaskQueue queue, HistoryStore history, ImageBackend backend,
                     String animaUrl, Path animaRoot) {
        this(root, cards, composer, queue, history, backend, animaUrl, animaRoot, null, null);
    }

    /**
     * @param sharedCatalog 主入口传进来的本地模型库（与后端共享同一快照）；null 时按 settings 新建
     * @param sharedGraph   主入口加载的节点工作流；null 时从 data/workflow_defs 再读一次
     */
    public MainFrame(Path root, CharacterRepository cards, PromptComposer composer,
                     TaskQueue queue, HistoryStore history, ImageBackend backend,
                     String animaUrl, Path animaRoot, LocalModelCatalog sharedCatalog,
                     animlite.workflow.WorkflowGraph sharedGraph) {
        super("AnimaLite —— 角色库驱动的出图任务管理器");
        this.root = root;
        this.cards = cards;
        this.composer = composer;
        this.queue = queue;
        this.history = history;
        this.backend = backend;
        this.animaUrl = (animaUrl == null || animaUrl.isBlank()) ? "http://127.0.0.1:8000" : animaUrl;
        this.animaRoot = animaRoot;
        this.polishService = new PromptPolishService(root);
        this.promptLibrary = new PromptLibraryService(root);
        if (!this.promptLibrary.getLoadMessage().isBlank()) {
            animlite.util.Log.warn(this.promptLibrary.getLoadMessage());
        }
        AppSettings appSettings = AppSettings.load(root);
        if (sharedCatalog != null) {
            this.modelCatalog = sharedCatalog;
        } else {
            String comfyRoot = appSettings.getComfyRoot();
            this.modelCatalog = new LocalModelCatalog(
                comfyRoot == null || comfyRoot.isBlank() ? null : Paths.get(comfyRoot));
        }
        if (sharedGraph != null) {
            this.workflowGraph = sharedGraph;
        } else {
            animlite.workflow.WorkflowGraph loadedGraph;
            try {
                loadedGraph = animlite.workflow.WorkflowGraph.load(
                    root.resolve("data").resolve("workflow_defs").resolve("anima_default.json"));
            } catch (Exception e) {
                loadedGraph = null;
            }
            this.workflowGraph = loadedGraph;
        }
        this.modelRefresh = new ModelRefreshService(this.modelCatalog);
        this.modelRefresh.addListener(summary -> {
            if (summary != null && summary.hasChanges()) {
                // 定时刷新的监听器在后台线程回调；Swing 组件只能在 EDT 上改
                javax.swing.SwingUtilities.invokeLater(() -> {
                    refreshBackendOptions();
                    showMessage("本地模型库有变化：新增 " + summary.getAddedCount()
                        + "，删除 " + summary.getRemovedCount() + "，修改 " + summary.getChangedCount());
                });
            }
        });
        this.modelRefresh.start();
        this.taskModel = new TaskTableModel(queue);
        this.taskTable = new JTable(taskModel) {
            private static final long serialVersionUID = 1L;

            /**
             * 产物列（第 6 列）存的是绝对路径，列宽不够时表格会截断显示；
             * 悬停时按列宽折行给出全文，其它列仍用「双击预览」的通用提示。
             */
            @Override
            public String getToolTipText(MouseEvent event) {
                int row = rowAtPoint(event.getPoint());
                int col = columnAtPoint(event.getPoint());
                if (row >= 0 && col == 6) {
                    Object value = getValueAt(row, col);
                    if (value != null && !value.toString().isBlank()) {
                        return "<html><p width='460'>" + escapeHtml(value.toString()) + "</p></html>";
                    }
                }
                return "双击一行：预览该任务在 out/ 下的产物图片";
            }
        };

        setDefaultCloseOperation(EXIT_ON_CLOSE);
        setJMenuBar(buildMenu());
        setContentPane(buildContent());
        refreshCards();
        refreshBackendOptions();
        refreshModeLabel();
        if (cardModel.getRowCount() > 0) {
            cardTable.setRowSelectionInterval(0, 0);
        }
        installPreviewListeners();
        installTimer();
        setBackground(Theme.BG);
        getContentPane().setBackground(Theme.BG);
        setSize(1240, 860);
        setMinimumSize(new Dimension(1080, 720));
        setLocationRelativeTo(null);
    }

    // ---------------------------------------------------------------- 界面搭建

    private JMenuBar buildMenu() {
        JMenuBar bar = new JMenuBar();
        bar.setOpaque(true);
        bar.setBackground(Color.WHITE);
        bar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.BORDER));

        JMenu dataMenu = new JMenu("数据");
        JMenuItem reload = new JMenuItem("重新加载角色库");
        reload.addActionListener(e -> reloadAll());
        JMenuItem localCollect = new JMenuItem("采集新角色（自动整理并入库）…");
        localCollect.addActionListener(e -> openLocalCollectDialog());
        JMenuItem manualAdd = new JMenuItem("手动新增角色…");
        manualAdd.addActionListener(e -> openManualCharacterDialog());
        JMenuItem exit = new JMenuItem("退出");
        exit.addActionListener(e -> dispose());
        dataMenu.add(reload);
        dataMenu.add(localCollect);
        dataMenu.add(manualAdd);
        dataMenu.addSeparator();
        JMenuItem collect = new JMenuItem("从 Anima 后端采集（可选）…");
        collect.addActionListener(e -> openCollectDialog());
        dataMenu.add(collect);
        dataMenu.addSeparator();
        dataMenu.add(exit);

        JMenu workflowMenu = new JMenu("工作流");
        JMenuItem workflowPreview = new JMenuItem("节点与编译预览…（当前角色 / 参数）");
        workflowPreview.addActionListener(e -> showWorkflowPreview());
        workflowMenu.add(workflowPreview);
        workflowMenu.addSeparator();
        JMenuItem img2imgItem = new JMenuItem("图生图（选择底图 / 降噪）…");
        img2imgItem.addActionListener(e -> openImg2ImgDialog());
        workflowMenu.add(img2imgItem);
        JMenuItem txt2imgItem = new JMenuItem("恢复文生图（默认）");
        txt2imgItem.addActionListener(e -> restoreTxt2Img());
        workflowMenu.add(txt2imgItem);
        workflowMenu.addSeparator();
        JCheckBoxMenuItem enhanceItem = new JCheckBoxMenuItem("模型放大 2x + 对比合成（演示）");
        enhanceItem.setSelected(isUpscaleCompareEnabled());
        enhanceItem.setToolTipText("在内存里启用 upscale_model 与 compare_image；提交时产物会是并排对比图（需要 Comfyroll 扩展）");
        enhanceItem.addActionListener(e -> {
            if (!toggleUpscaleCompare(enhanceItem.isSelected())) {
                enhanceItem.setSelected(!enhanceItem.isSelected());
            }
        });
        workflowMenu.add(enhanceItem);
        workflowMenu.addSeparator();
        JMenuItem workflowInfo = new JMenuItem(workflowGraph == null
            ? "当前：节点工作流未加载"
            : "当前：" + workflowGraph.getName() + "（" + workflowGraph.getNodes().size() + " 个节点）");
        workflowInfo.setEnabled(false);
        workflowMenu.add(workflowInfo);

        JMenu modelMenu = new JMenu("模型");
        JMenuItem modelList = new JMenuItem("本地模型库（扫描结果 / 刷新）…");
        modelList.addActionListener(e -> {
            if (modelRefresh.isRunning()) {
                modelRefresh.refreshNow();
            }
            new ModelCatalogDialog(this, modelCatalog, modelRefresh).setVisible(true);
        });
        modelMenu.add(modelList);
        JMenuItem modelRefreshItem = new JMenuItem("立即重新扫描磁盘");
        modelRefreshItem.addActionListener(e -> {
            var summary = modelRefresh.refreshNow();
            JOptionPane.showMessageDialog(this,
                summary.isFailed() ? "扫描失败：" + summary.getError()
                    : (summary.hasChanges()
                        ? "已刷新：新增 " + summary.getAddedCount() + "，删除 " + summary.getRemovedCount()
                            + "，修改 " + summary.getChangedCount() + "；共 " + modelCatalog.count() + " 个模型"
                        : "已重新扫描：没有发现变化（共 " + modelCatalog.count() + " 个模型）"),
                "本地模型库", JOptionPane.INFORMATION_MESSAGE);
        });
        modelMenu.add(modelRefreshItem);
        JMenuItem modelFolder = new JMenuItem("当前扫描目录："
            + shorten(modelCatalog.getComfyRoot() == null ? "" : modelCatalog.getComfyRoot().toString()));
        modelFolder.setEnabled(false);
        modelMenu.add(modelFolder);

        JMenu taskMenu = new JMenu("任务");
        JMenuItem previewArtifact = new JMenuItem("预览选中产物…（双击任务行）");
        previewArtifact.addActionListener(e -> previewSelectedTask());
        taskMenu.add(previewArtifact);
        taskMenu.addSeparator();
        JMenuItem historyItem = new JMenuItem("查看历史记录…");
        historyItem.addActionListener(e -> new HistoryDialog(this, history).setVisible(true));
        taskMenu.add(historyItem);

        JMenu promptMenu = new JMenu("提示词");
        JMenuItem polishItem = new JMenuItem("润色创作词（LLM）…");
        polishItem.addActionListener(e -> openPolishDialog());
        promptMenu.add(polishItem);
        JMenuItem libraryItem = new JMenuItem("提示词库（本地 " + promptLibrary.count() + " 条）…");
        libraryItem.addActionListener(e -> openPromptLibrary());
        promptMenu.add(libraryItem);
        promptMenu.addSeparator();
        JMenuItem promptTip = new JMenuItem("当前模型状态：" + polishService.status());
        promptTip.setEnabled(false);
        promptMenu.add(promptTip);

        JMenu helpMenu = new JMenu("帮助");
        JMenuItem guide = new JMenuItem("使用引导…");
        guide.addActionListener(e -> GuideDialog.show(this));
        JMenuItem about = new JMenuItem("关于");
        about.addActionListener(e -> JOptionPane.showMessageDialog(this,
            "Anima Lite 2.0\nJava SE 课程作品\n"
                + "角色库（Anima 角色库快照）+ 提示词编排 + 任务队列\n"
                + "提示词润色: " + polishService.status() + "\n"
                + "采集后端: " + animaUrl,
            "关于", JOptionPane.INFORMATION_MESSAGE));
        helpMenu.add(guide);
        helpMenu.add(about);

        bar.add(dataMenu);
        bar.add(promptMenu);
        bar.add(workflowMenu);
        bar.add(modelMenu);
        bar.add(taskMenu);
        bar.add(helpMenu);
        return bar;
    }

    private JPanel buildContent() {
        cardTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        Theme.table(cardTable);
        int[] cardWidths = {84, 72, 64, 44, 52, 40};
        for (int i = 0; i < cardWidths.length; i++) {
            cardTable.getColumnModel().getColumn(i).setPreferredWidth(cardWidths[i]);
        }
        cardTable.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                onCardSelected(cardTable.getSelectedRow());
            }
        });

        filterField.setFont(Theme.font(Font.PLAIN, 12f));
        filterField.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(Theme.BORDER), new EmptyBorder(7, 10, 7, 10)));
        filterField.setPreferredSize(new Dimension(0, 34));
        filterField.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                cardModel.setKeyword(filterField.getText());
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                cardModel.setKeyword(filterField.getText());
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                cardModel.setKeyword(filterField.getText());
            }
        });

        JPanel leftContent = new JPanel(new BorderLayout(0, 8));
        leftContent.setOpaque(false);
        JPanel filterPanel = new JPanel(new BorderLayout(8, 0));
        filterPanel.setOpaque(false);
        filterPanel.add(filterField, BorderLayout.CENTER);
        filterPanel.add(cardCountLabel, BorderLayout.EAST);
        leftContent.add(filterPanel, BorderLayout.NORTH);
        leftContent.add(Theme.scroll(cardTable), BorderLayout.CENTER);

        JPanel left = Theme.card("角色库", leftContent);
        left.setMinimumSize(new Dimension(360, 0));

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, buildDetailPanel());
        split.setResizeWeight(0.38);
        split.setDividerLocation(430);
        split.setDividerSize(10);
        split.setBorder(BorderFactory.createEmptyBorder());
        split.setOpaque(true);
        split.setContinuousLayout(true);
        split.setBackground(Theme.BG);

        JPanel body = new JPanel(new BorderLayout(0, 10));
        body.setOpaque(true);
        body.setBackground(Theme.BG);
        body.setBorder(new EmptyBorder(12, 14, 12, 14));
        body.add(split, BorderLayout.CENTER);
        body.add(buildStatusBar(), BorderLayout.SOUTH);
        return body;
    }

    /** 底部状态条：后端 / 队列计数 / 提示，整窗宽。 */
    private JPanel buildStatusBar() {
        JPanel statusBar = new JPanel(new BorderLayout());
        statusBar.setBackground(Theme.NAVY_SOFT);
        statusBar.setBorder(new EmptyBorder(5, 14, 5, 14));
        statusLabel.setForeground(new Color(0xE2E8F0));
        statusLabel.setFont(Theme.font(Font.PLAIN, 11.5f));
        statusBar.add(statusLabel, BorderLayout.CENTER);
        return statusBar;
    }

    private JPanel buildDetailPanel() {
        JPanel panel = new JPanel(new BorderLayout(0, 8));
        panel.setOpaque(true);
        panel.setBackground(Theme.BG);
        panel.setBorder(new EmptyBorder(10, 16, 10, 16));
        JPanel stack = Theme.column();

        JPanel head = new JPanel(new BorderLayout(0, 2));
        head.setOpaque(false);
        titleLabel.setFont(Theme.font(Font.BOLD, 21f));
        titleLabel.setForeground(Theme.NAVY);
        metaLabel.setFont(Theme.font(Font.PLAIN, 11.5f));
        metaLabel.setForeground(Theme.MUTED);
        head.add(titleLabel, BorderLayout.NORTH);
        head.add(metaLabel, BorderLayout.CENTER);
        panel.add(head, BorderLayout.NORTH);

        tagArea.setEditable(false);
        tagArea.setLineWrap(true);
        tagArea.setWrapStyleWord(true);
        tagArea.setFont(Theme.font(Font.PLAIN, 12f));
        tagArea.setBackground(Color.WHITE);
        tagArea.setBorder(new EmptyBorder(2, 2, 2, 2));

        cardPreviewLabel.setPreferredSize(new Dimension(92, 130));
        cardPreviewLabel.setFont(Theme.font(Font.PLAIN, 11f));
        cardPreviewLabel.setForeground(Theme.FAINT);
        cardPreviewLabel.setOpaque(true);
        cardPreviewLabel.setBackground(new Color(0xF8FAFC));
        cardPreviewLabel.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(Theme.BORDER), new EmptyBorder(7, 7, 7, 7)));
        cardPreviewLabel.setToolTipText("角色标准预览（点击看大图）");
        cardPreviewLabel.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (currentCardPreview != null) {
                    ImagePreviewDialog.showFile(MainFrame.this, currentCardPreview, titleLabel.getText());
                }
            }
        });

        JPanel refcardContent = new JPanel(new BorderLayout(10, 0));
        refcardContent.setOpaque(false);
        refcardContent.add(Theme.scroll(tagArea), BorderLayout.CENTER);
        JPanel previewWrap = new JPanel(new BorderLayout());
        previewWrap.setOpaque(false);
        previewWrap.add(cardPreviewLabel, BorderLayout.NORTH);
        refcardContent.add(previewWrap, BorderLayout.EAST);

        stack.add(Theme.card("角色卡 · 触发词与外观标签", refcardContent));
        stack.add(Box.createVerticalStrut(6));
        stack.add(Theme.card("生成参数 · 工作流 · 底模 · 创作词", buildSetupPanel()));

        previewArea.setEditable(false);
        previewArea.setLineWrap(true);
        previewArea.setWrapStyleWord(true);
        previewArea.setFont(Theme.font(Font.PLAIN, 11.5f));
        previewArea.setBackground(Color.WHITE);
        previewArea.setBorder(new EmptyBorder(2, 2, 2, 2));

        JScrollPane stackScroll = new JScrollPane(stack);
        stackScroll.setBorder(BorderFactory.createEmptyBorder());
        stackScroll.getViewport().setBackground(Theme.BG);
        stackScroll.setOpaque(false);
        stackScroll.setHorizontalScrollBarPolicy(javax.swing.ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        stackScroll.getVerticalScrollBar().setUnitIncrement(18);
        panel.add(stackScroll, BorderLayout.CENTER);

        JPanel south = new JPanel(new BorderLayout(0, 8));
        south.setOpaque(false);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        buttons.setOpaque(false);
        JButton collectButton = Theme.button("采集新角色…", Theme.Kind.SECONDARY);
        collectButton.setToolTipText("查 Danbooru 自动整理，保存到本地角色库（不需要 Anima 后端）");
        collectButton.addActionListener(e -> openLocalCollectDialog());
        JButton previewButton = Theme.button("刷新预览", Theme.Kind.SECONDARY);
        previewButton.addActionListener(e -> updatePreview());
        JButton openOutButton = Theme.button("打开输出目录", Theme.Kind.SECONDARY);
        openOutButton.setToolTipText("在系统文件管理器里打开本项目的 out/ 目录");
        openOutButton.addActionListener(e -> openOutputDir());
        JButton submitButton = Theme.button("提交任务", Theme.Kind.PRIMARY);
        submitButton.addActionListener(e -> submitTask());
        buttons.add(collectButton);
        buttons.add(previewButton);
        buttons.add(openOutButton);
        buttons.add(submitButton);
        south.add(buttons, BorderLayout.NORTH);

        Theme.table(taskTable);
        taskTable.setRowHeight(26);
        int[] taskWidths = {58, 110, 140, 56, 44, 58, 210};
        for (int i = 0; i < taskWidths.length; i++) {
            taskTable.getColumnModel().getColumn(i).setPreferredWidth(taskWidths[i]);
        }
        taskTable.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && javax.swing.SwingUtilities.isLeftMouseButton(e)) {
                    previewSelectedTask();
                }
            }
        });

        JTabbedPane tabs = new JTabbedPane();
        tabs.setFont(Theme.font(Font.BOLD, 11.5f));
        tabs.setBackground(Color.WHITE);
        tabs.addTab("任务队列", Theme.scroll(taskTable));
        tabs.addTab("提示词预览", Theme.scroll(previewArea));
        JPanel bottom = Theme.card(null, tabs);
        bottom.setPreferredSize(new Dimension(0, 126));
        south.add(bottom, BorderLayout.CENTER);
        panel.add(south, BorderLayout.SOUTH);

        workflowBox.addActionListener(e -> {
            if (!populatingOptions && workflowBox.getSelectedItem() != null) {
                backend.selectWorkflow(String.valueOf(workflowBox.getSelectedItem()));
                showMessage("已切换工作流：" + workflowBox.getSelectedItem() + " · 底模 " + backend.currentModel());
            }
        });
        modelBox.addActionListener(e -> {
            if (!populatingOptions && modelBox.getSelectedItem() != null) {
                backend.selectModel(String.valueOf(modelBox.getSelectedItem()));
                showMessage("已切换底模：" + backend.currentModel());
            }
        });
        return panel;
    }

    /** 工作流 / 底模 / 出图模式 / 创作词 / 补充负面词：压成一张卡片，减少纵向碎片。 */
    private JPanel buildSetupPanel() {
        JPanel content = new JPanel();
        content.setOpaque(false);
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));

        content.add(buildParamsPanel());
        content.add(Box.createVerticalStrut(6));

        JPanel backendRow = new JPanel(new BorderLayout(8, 0));
        backendRow.setOpaque(false);
        JPanel backendLeft = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        backendLeft.setOpaque(false);
        backendLeft.add(Theme.muted("工作流"));
        workflowBox.setPreferredSize(new Dimension(150, 28));
        backendLeft.add(workflowBox);
        backendLeft.add(Theme.muted("底模"));
        modelBox.setPreferredSize(new Dimension(200, 28));
        backendLeft.add(modelBox);
        backendLeft.add(Theme.muted("出图模式"));
        modeLabel.setFont(Theme.font(Font.BOLD, 12f));
        modeLabel.setForeground(Theme.ACCENT);
        backendLeft.add(modeLabel);
        backendRow.add(backendLeft, BorderLayout.WEST);
        JButton img2imgButton = Theme.button("图生图…", Theme.Kind.GHOST);
        img2imgButton.setToolTipText("选底图 + 手选 denoise；底图会复制到 ComfyUI/input 并启用 img2img 节点");
        img2imgButton.addActionListener(e -> openImg2ImgDialog());
        backendRow.add(img2imgButton, BorderLayout.EAST);

        JPanel extraRow = new JPanel(new BorderLayout(8, 0));
        extraRow.setOpaque(false);
        extraRow.add(Theme.muted("创作词"), BorderLayout.WEST);
        extraTagsField.setToolTipText("创作层：动作 / 表情 / 构图 / 光照 / 场景等；英文逗号分隔，也可先写中文草稿再点「润色…」。不改角色身份");
        styleField(extraTagsField);
        extraRow.add(extraTagsField, BorderLayout.CENTER);
        polishButton.setToolTipText("调用 LLM 把中文/英文草稿润色成英文标签建议（只改创作词，不自动提交）");
        extraRow.add(polishButton, BorderLayout.EAST);

        JPanel negativeRow = new JPanel(new BorderLayout(8, 0));
        negativeRow.setOpaque(false);
        negativeRow.add(Theme.muted("补充负面词"), BorderLayout.WEST);
        negativeTagsField.setToolTipText("可选：追加到负面提示词的标签（可来自提示词库「加入负面」），英文逗号分隔");
        styleField(negativeTagsField);
        negativeRow.add(negativeTagsField, BorderLayout.CENTER);

        content.add(backendRow);
        content.add(Box.createVerticalStrut(5));
        content.add(extraRow);
        content.add(Box.createVerticalStrut(6));
        content.add(negativeRow);
        return content;
    }

    /** 输入框统一成细描边 + 内边距，和卡片风格一致。 */
    private static void styleField(JTextField field) {
        field.setFont(Theme.font(Font.PLAIN, 12f));
        field.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(Theme.BORDER), new EmptyBorder(5, 8, 5, 8)));
    }

    private JPanel buildParamsPanel() {
        JPanel params = new JPanel(new GridBagLayout());
        params.setOpaque(false);
        GridBagConstraints p = new GridBagConstraints();
        p.insets = new Insets(0, 0, 0, 10);
        p.anchor = GridBagConstraints.WEST;
        p.gridy = 0;
        p.gridx = 0;
        params.add(Theme.muted("宽"), p);
        p.gridx = 1;
        params.add(widthSpinner, p);
        p.gridx = 2;
        params.add(Theme.muted("高"), p);
        p.gridx = 3;
        params.add(heightSpinner, p);
        p.gridx = 4;
        params.add(Theme.muted("步数"), p);
        p.gridx = 5;
        params.add(stepsSpinner, p);
        p.gridx = 6;
        params.add(Theme.muted("CFG"), p);
        p.gridx = 7;
        cfgSpinner.setPreferredSize(new Dimension(80, 24));
        params.add(cfgSpinner, p);
        p.gridx = 8;
        params.add(Theme.muted("种子"), p);
        p.gridx = 9;
        seedField.setPreferredSize(new Dimension(110, 24));
        params.add(seedField, p);
        p.gridx = 10;
        p.weightx = 1;
        params.add(new JLabel(" "), p);
        params.setMinimumSize(new Dimension(0, 56));
        return params;
    }

    // ---------------------------------------------------------------- 数据与刷新

    /** 把后端支持的工作流 / 底模填进下拉框（离线后端返回空列表，就不显示内容）。 */
    private void refreshBackendOptions() {
        populatingOptions = true;
        try {
            workflowBox.removeAllItems();
            for (String name : backend.availableWorkflows()) {
                workflowBox.addItem(name);
            }
            modelBox.removeAllItems();
            for (String name : backend.availableModels()) {
                modelBox.addItem(name);
            }
            String current = backend.currentModel();
            if (current != null && modelBox.getItemCount() > 0) {
                modelBox.setSelectedItem(current);
            }
        } finally {
            populatingOptions = false;
        }
        boolean usable = workflowBox.getItemCount() > 0;
        workflowBox.setEnabled(usable);
        modelBox.setEnabled(usable);
        this.offlineMode = !usable;
        String offlineHint = usable ? null
            : "离线模式：工作流 / 底模列表为空——启动时没连上 ComfyUI 会自动回退离线，加 --online 可强制联网";
        workflowBox.setToolTipText(offlineHint);
        modelBox.setToolTipText(offlineHint);
    }

    private void refreshCards() {
        cardModel.setCards(cards.all());
        cardCountLabel.setText(String.valueOf(cards.size()));
        setTitle("AnimaLite — 角色库 " + cards.size() + " 张 · " + backend.name());
    }

    private void reloadAll() {
        cards.reload(root);
        refreshCards();
        if (cardModel.getRowCount() > 0) {
            cardTable.setRowSelectionInterval(0, 0);
        }
        showMessage("已重新加载：Anima 快照 " + cards.getLibraryCount()
            + " 张 + 自定义 " + cards.getCustomCount() + " 张");
    }

    /** 采集入库并刷新快照后由 CollectDialog 回调（已在 EDT）。 */
    private void reloadLibraryAfterCollect() {
        cards.reload(root);
        refreshCards();
        showMessage("角色库已刷新：Anima 快照 " + cards.getLibraryCount()
            + " 张 + 自定义 " + cards.getCustomCount() + " 张");
    }

    private void openCollectDialog() {
        CollectDialog dialog = new CollectDialog(this, cards, root, animaRoot, animaUrl,
            this::reloadLibraryAfterCollect);
        dialog.setVisible(true);
    }

    private static String sourceLabel(CharacterCard card) {
        if ("anima".equalsIgnoreCase(card.getSource())) {
            return "Anima 角色库快照";
        }
        if ("local".equalsIgnoreCase(card.getSource())) {
            return "本地采集";
        }
        return "自定义卡";
    }

    /**
     * 本地轻量采集：Danbooru 抓取 + 可选 LLM 整理 → 核对 → 写 data/cards/local_*.json。
     * 弹窗关闭且 savedId 非空时，重载角色库并选中新角色。
     */
    private void openLocalCollectDialog() {
        LocalCollectDialog dialog = new LocalCollectDialog(this, root, cards, promptLibrary);
        dialog.setVisible(true);
        reloadAfterLocalSave(dialog.getSavedId());
    }

    /** 不采集、手动填写字段后直接写入本地角色库；保存前同样走 CharacterTagValidator。 */
    private void openManualCharacterDialog() {
        LocalCollectDialog dialog = new LocalCollectDialog(this, root, cards, promptLibrary, true);
        dialog.setVisible(true);
        reloadAfterLocalSave(dialog.getSavedId());
    }

    private void reloadAfterLocalSave(String id) {
        if (id == null) {
            return;
        }
        cards.reload(root);
        filterField.setText("");
        refreshCards();
        int row = cardModel.indexOf(cards.get(id));
        if (row >= 0) {
            cardTable.setRowSelectionInterval(row, row);
            cardTable.scrollRectToVisible(cardTable.getCellRect(row, 0, true));
        }
        CharacterCard added = cards.get(id);
        showMessage("已保存本地角色：" + (added == null ? id : added.getName())
            + "（角色库共 " + cards.size() + " 张）");
    }

    /**
     * 「打开输出目录」：用系统文件管理器打开 root/out。
     * 目录不在时先建（Desktop.open 对不存在的路径会抛 IllegalArgumentException），
     * 平台不支持或打开失败都用 JOptionPane 告诉用户，不让异常冒到 EDT。
     */
    private void openOutputDir() {
        Path outDir = root.resolve("out");
        try {
            Files.createDirectories(outDir);
            if (!Desktop.isDesktopSupported()
                || !Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                throw new IOException("当前桌面环境不支持打开文件夹");
            }
            Desktop.getDesktop().open(outDir.toFile());
            showMessage("已打开输出目录：" + outDir.toAbsolutePath());
        } catch (IOException | IllegalArgumentException | UnsupportedOperationException e) {
            JOptionPane.showMessageDialog(this,
                "无法打开输出目录：\n" + outDir.toAbsolutePath() + "\n\n" + e.getMessage(),
                "操作失败", JOptionPane.WARNING_MESSAGE);
        }
    }

    /**
     * 打开 LLM 润色对话框。预填“创作词”；采用后只写回这一个文本框，
     * 用户还可以继续编辑，点「提交任务」才会真正出图。
     */
    private void openPolishDialog() {
        PromptPolishDialog dialog = new PromptPolishDialog(this, polishService, extraTagsField.getText(),
            suggestion -> {
                extraTagsField.setText(suggestion);
                extraTagsField.setCaretPosition(suggestion.length());
                showMessage("已采用润色建议（" + polishService.getConfig().getModel()
                    + "）— 未提交，请核对后点「提交任务」");
                updatePreview();
            });
        dialog.setVisible(true);
    }

    /** 打开本地提示词库；加入正面/负面只改创作词文本框，不自动提交，也不碰身份块。 */
    private void openPromptLibrary() {
        PromptLibraryDialog dialog = new PromptLibraryDialog(this, promptLibrary,
            tag -> appendTag(extraTagsField, tag),
            tag -> appendTag(negativeTagsField, tag));
        dialog.setVisible(true);
        updatePreview();
    }

    /** 把 tag 追加到创作词输入框末尾；已存在（忽略大小写）就不重复加。 */
    private void appendTag(JTextField field, String tag) {
        String text = field.getText() == null ? "" : field.getText().trim();
        for (String part : text.split("[,\\n]")) {
            if (part.trim().equalsIgnoreCase(tag)) {
                return;
            }
        }
        field.setText(text.isEmpty() ? tag : text + ", " + tag);
        field.setCaretPosition(field.getText().length());
        showMessage("已加入创作词：" + tag + "（未提交）");
    }

    /**
     * 选中角色时加载它的标准预览缩略图（data/previews/&lt;id 的 / 换成 __&gt;.jpg）。
     * 按需加载、只加载当前选中的这一张；没有预览就显示“暂无预览”。点击缩略图看大图。
     */
    private void updateCardPreview(CharacterCard card) {
        currentCardPreview = null;
        if (card == null) {
            cardPreviewLabel.setIcon(null);
            cardPreviewLabel.setText("暂无预览");
            return;
        }
        Path file = root.resolve("data").resolve("previews")
            .resolve(card.getId().replace("/", "__") + ".jpg");
        if (!Files.isRegularFile(file)) {
            cardPreviewLabel.setIcon(null);
            cardPreviewLabel.setText("暂无预览");
            return;
        }
        ImageIcon icon = new ImageIcon(file.toString());
        int w = icon.getIconWidth();
        int h = icon.getIconHeight();
        if (w <= 0 || h <= 0) {
            cardPreviewLabel.setIcon(null);
            cardPreviewLabel.setText("暂无预览");
            return;
        }
        double scale = Math.min(126.0 / w, 186.0 / h);
        int scaledW = Math.max(1, (int) Math.round(w * scale));
        int scaledH = Math.max(1, (int) Math.round(h * scale));
        Image scaled = icon.getImage().getScaledInstance(scaledW, scaledH, Image.SCALE_SMOOTH);
        cardPreviewLabel.setText("");
        cardPreviewLabel.setIcon(new ImageIcon(scaled));
        currentCardPreview = file;
    }

    private void onCardSelected(int row) {
        CharacterCard card = cardModel.getCard(row);
        updateCardPreview(card);
        if (card == null) {
            titleLabel.setText("未选择角色");
            metaLabel.setText(" ");
            tagArea.setText("");
            previewArea.setText("");
            return;
        }
        RefCard ref = new RefCard(card);
        titleLabel.setText(card.getName()
            + (card.getNameEn().isBlank() ? "" : "  /  " + card.getNameEn()));
        String sourceLabel = sourceLabel(card);
        metaLabel.setText("作品: " + (card.getWorkName().isBlank() ? card.getSeries() : card.getWorkName())
            + "  ·  形态: " + card.getMorph()
            + "  ·  来源: " + sourceLabel
            + (card.getStatus().isBlank() ? "" : "  ·  " + card.getStatus()));
        String refText = ref.renderText();
        int from = refText.indexOf("触发词:");
        tagArea.setText(from >= 0 ? refText.substring(from) : refText);
        tagArea.setCaretPosition(0);

        GenParams defaults = card.getDefaults();
        widthSpinner.setValue(defaults.getWidth());
        heightSpinner.setValue(defaults.getHeight());
        stepsSpinner.setValue(defaults.getSteps());
        cfgSpinner.setValue(defaults.getCfg());
        seedField.setText(String.valueOf(defaults.getSeed()));
        updatePreview();
    }

    /** 把界面上的参数收集成 GenParams；非法时抛 IllegalArgumentException，由调用方提示。 */
    private GenParams collectParams() {
        GenParams params = new GenParams(
            ((Number) widthSpinner.getValue()).intValue(),
            ((Number) heightSpinner.getValue()).intValue(),
            ((Number) stepsSpinner.getValue()).intValue(),
            ((Number) cfgSpinner.getValue()).doubleValue(),
            Long.parseLong(seedField.getText().trim()));
        params.validate();
        return params;
    }

    private List<String> extraTags() {
        return splitExtra(extraTagsField.getText());
    }

    private List<String> extraNegativeTags() {
        return splitExtra(negativeTagsField.getText());
    }

    private static List<String> splitExtra(String text) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return out;
        }
        for (String part : text.split("[,\\n]")) {
            String t = part.trim();
            if (!t.isEmpty() && !out.contains(t)) {
                out.add(t);
            }
        }
        return out;
    }

    /** 历史/队列里的“创作”列：只放创作词摘要，不再带场景 id。 */
    private String creativeSummary() {
        String text = extraTagsField.getText();
        if (text == null || text.isBlank()) {
            return "-";
        }
        text = text.replaceAll("\\s+", " ").trim();
        return text.length() <= 80 ? text : text.substring(0, 80) + "…";
    }

    private void updatePreview() {
        CharacterCard card = cardModel.getCard(cardTable.getSelectedRow());
        if (card == null) {
            previewArea.setText(cards.size() == 0
                ? "角色库为空：先点「数据 → 采集新角色…」或运行 sync_library.bat 导出快照。"
                : "先在左边选一张角色卡。");
            return;
        }
        try {
            PromptBundle bundle = composer.compose(card, collectParams(), extraTags(), extraNegativeTags());
            StringBuilder sb = new StringBuilder();
            sb.append("positive:\n").append(bundle.getPositive());
            sb.append("\n\nnegative:\n").append(bundle.getNegative());
            sb.append("\n\nparams:\n").append(bundle.getParams());
            if (!bundle.getWarnings().isEmpty()) {
                sb.append("\n\n编排提示:\n");
                for (String w : bundle.getWarnings()) {
                    sb.append("  · ").append(w).append('\n');
                }
            }
            previewArea.setText(sb.toString());
            previewArea.setCaretPosition(0);
        } catch (NumberFormatException e) {
            previewArea.setText("种子必须是整数。");
        } catch (IllegalArgumentException e) {
            previewArea.setText("参数不合法：" + e.getMessage());
        }
    }

    private void submitTask() {
        CharacterCard card = cardModel.getCard(cardTable.getSelectedRow());
        if (card == null) {
            JOptionPane.showMessageDialog(this, "请先在左边选择一张角色卡", "提示", JOptionPane.WARNING_MESSAGE);
            return;
        }
        try {
            PromptBundle bundle = composer.compose(card, collectParams(), extraTags(), extraNegativeTags());
            String taskId = queue.submit(bundle, card.getId(), creativeSummary());
            showMessage("已提交 " + taskId + "，后台线程处理中…（后端：" + backend.name() + "）");
        } catch (NumberFormatException e) {
            JOptionPane.showMessageDialog(this, "种子必须是整数", "参数错误", JOptionPane.ERROR_MESSAGE);
        } catch (IllegalArgumentException e) {
            JOptionPane.showMessageDialog(this, e.getMessage(), "参数错误", JOptionPane.ERROR_MESSAGE);
        }
    }

    /**
     * 「工作流 → 节点与编译预览」：展示 enabled 的节点链，并在真实后端下编译出 ComfyUI API JSON。
     * 不提交、不改界面数据，只是把「节点图 → API JSON」的对应关系摆出来看。
     */
    private void showWorkflowPreview() {
        CharacterCard card = cardModel.getCard(cardTable.getSelectedRow());
        if (card == null) {
            JOptionPane.showMessageDialog(this, "请先在左边选择一张角色卡", "提示", JOptionPane.WARNING_MESSAGE);
            return;
        }
        try {
            PromptBundle bundle = composer.compose(card, collectParams(), extraTags(), extraNegativeTags());
            StringBuilder sb = new StringBuilder();
            sb.append("角色：").append(card.getName()).append("\n");
            sb.append("工作流：").append(workflowGraph == null ? "未加载（data/workflow_defs/anima_default.json）"
                : workflowGraph.getName()).append("\n\n");
            if (workflowGraph != null) {
                sb.append("节点（第一版固定槽位、自动连线，不是自由拖线画布）：\n");
                for (WorkflowNode node : workflowGraph.getNodes()) {
                    sb.append(node.isEnabled() ? "  [启用] " : "  [关闭] ")
                        .append(node.getType() == null ? node.getTypeId() : node.getType().getDisplayName())
                        .append("  (id=").append(node.getId()).append(")\n");
                }
                sb.append('\n');
            }
            if (backend instanceof ComfyUIBackend comfyBackend && workflowGraph != null) {
                GenerationRequest req = new GenerationRequest(bundle.getPositive(), bundle.getNegative(),
                    bundle.getParams(), bundle.getLoras());
                sb.append("—— ComfyUI API JSON（编译预览，尚未提交）——\n");
                sb.append(comfyBackend.previewApiJson(req));
            } else {
                sb.append("当前是离线 / Mock 后端：只显示节点结构；用 --online 启动可看到编译出的 ComfyUI API JSON。\n\n");
                sb.append("—— 当前提示词（正）——\n").append(bundle.getPositive())
                    .append("\n\n—— 负面 ——\n").append(bundle.getNegative());
            }
            showTextWindow("节点工作流 · 编译预览", sb.toString());
        } catch (NumberFormatException e) {
            JOptionPane.showMessageDialog(this, "种子必须是整数", "参数错误", JOptionPane.ERROR_MESSAGE);
        } catch (BackendException | IllegalArgumentException e) {
            JOptionPane.showMessageDialog(this, e.getMessage(), "编译预览失败", JOptionPane.ERROR_MESSAGE);
        }
    }

    private WorkflowNode nodeOfType(NodeType type) {
        if (workflowGraph == null) {
            return null;
        }
        for (WorkflowNode node : workflowGraph.getNodes()) {
            if (node.getType() == type) {
                return node;
            }
        }
        return null;
    }

    /** 刷新“出图模式”标签：文生图 / 图生图（denoise、底图名）。 */
    private void refreshModeLabel() {
        if (workflowGraph == null) {
            modeLabel.setText("工作流未加载");
            return;
        }
        WorkflowNode img = nodeOfType(NodeType.IMG2IMG);
        WorkflowNode gen = nodeOfType(NodeType.TXT2IMG);
        if (img != null && img.isEnabled()) {
            Object image = img.getParam("image");
            Object denoise = img.getParam("denoise");
            String d = denoise == null ? "0.55" : String.valueOf(denoise);
            String file = image == null || String.valueOf(image).isBlank() ? "未选底图" : String.valueOf(image);
            modeLabel.setText("图生图 · denoise " + d + " · 底图 " + file);
        } else if (gen != null && gen.isEnabled()) {
            modeLabel.setText("文生图");
        } else {
            modeLabel.setText("未启用起始节点");
        }
    }

    /** 打开“图生图设置”：选底图 + 手选 denoise；确认后切换到 IMG2IMG 起始节点。 */
    private void openImg2ImgDialog() {
        if (workflowGraph == null) {
            JOptionPane.showMessageDialog(this, "工作流定义没有加载，无法切换图生图。", "工作流",
                JOptionPane.WARNING_MESSAGE);
            return;
        }
        WorkflowNode img = nodeOfType(NodeType.IMG2IMG);
        double currentDenoise = 0.55;
        if (img != null) {
            Object v = img.getParam("denoise");
            if (v instanceof Number n) {
                currentDenoise = n.doubleValue();
            }
        }
        Img2ImgDialog.Choice choice = Img2ImgDialog.open(this, root, currentDenoise);
        if (choice == null) {
            return;
        }
        if (choice.restore()) {
            restoreTxt2Img();
            return;
        }
        applyImg2Img(choice);
    }

    /** 恢复默认文生图：启用 txt2img、关闭 img2img（底图/denoise 参数留着，下次可继续用）。 */
    private void restoreTxt2Img() {
        WorkflowNode gen = nodeOfType(NodeType.TXT2IMG);
        if (gen == null) {
            JOptionPane.showMessageDialog(this, "当前工作流没有 txt2img 节点。", "工作流", JOptionPane.WARNING_MESSAGE);
            return;
        }
        WorkflowNode img = nodeOfType(NodeType.IMG2IMG);
        if (img != null) {
            img.setEnabled(false);
        }
        gen.setEnabled(true);
        refreshModeLabel();
        updatePreview();
    }

    /**
     * 应用图生图：把选中的底图复制到 ComfyUI/input/（LoadImage 只认 input 根目录里的文件名），
     * 设置 img2img 节点的 image 与 denoise，并启用 img2img、关闭 txt2img。
     */
    private void applyImg2Img(Img2ImgDialog.Choice choice) {
        Path comfyRoot = modelCatalog.getComfyRoot();
        if (comfyRoot == null) {
            JOptionPane.showMessageDialog(this,
                "未配置 comfyRoot，无法把底图复制到 ComfyUI/input/。\n请检查 data/settings.json。",
                "图生图", JOptionPane.WARNING_MESSAGE);
            return;
        }
        Path inputDir = comfyRoot.resolve("input");
        try {
            Files.createDirectories(inputDir);
            String sourceName = choice.source().getFileName().toString();
            int dot = sourceName.lastIndexOf('.');
            String ext = dot < 0 ? "" : sourceName.substring(dot + 1).toLowerCase();
            if (!List.of("png", "jpg", "jpeg", "webp", "bmp").contains(ext)) {
                JOptionPane.showMessageDialog(this, "不支持的图片格式：" + ext, "图生图", JOptionPane.WARNING_MESSAGE);
                return;
            }
            String targetName = "animlite_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12) + "." + ext;
            Path target = inputDir.resolve(targetName);
            Files.copy(choice.source(), target, StandardCopyOption.REPLACE_EXISTING);

            WorkflowNode img = nodeOfType(NodeType.IMG2IMG);
            if (img == null) {
                img = new WorkflowNode("img2img", NodeType.IMG2IMG);
                workflowGraph.addNode(img);
            }
            img.setEnabled(true);
            img.setParam("image", targetName);
            img.setParam("denoise", choice.denoise());
            WorkflowNode gen = nodeOfType(NodeType.TXT2IMG);
            if (gen != null) {
                gen.setEnabled(false);
            }
            refreshModeLabel();
            updatePreview();
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "设置图生图失败：" + ex.getMessage(), "图生图",
                JOptionPane.ERROR_MESSAGE);
        }
    }

    private boolean isUpscaleCompareEnabled() {
        if (workflowGraph == null) {
            return false;
        }
        boolean upscale = false;
        boolean compare = false;
        for (WorkflowNode node : workflowGraph.getNodes()) {
            if (node.getType() == NodeType.UPSCALE_MODEL) {
                upscale = node.isEnabled();
            } else if (node.getType() == NodeType.COMPARE_IMAGE) {
                compare = node.isEnabled();
            }
        }
        return upscale && compare;
    }

    /**
     * 演示开关（只在内存里改，不直接写 JSON）：
     * 启用「模型放大 2x」+「对比合成」后，提交会走 UpscaleModelLoader → CR Simple Image Compare → SaveImage，
     * 产物是一张前后并排对比图。关闭时恢复默认链，不改其他节点。
     */
    private boolean toggleUpscaleCompare(boolean on) {
        if (workflowGraph == null) {
            JOptionPane.showMessageDialog(this, "工作流定义没有加载，无法切换。", "工作流", JOptionPane.WARNING_MESSAGE);
            return false;
        }
        WorkflowNode upscaleNode = null;
        WorkflowNode compareNode = null;
        for (WorkflowNode node : workflowGraph.getNodes()) {
            if (node.getType() == NodeType.UPSCALE_MODEL) {
                upscaleNode = node;
            } else if (node.getType() == NodeType.COMPARE_IMAGE) {
                compareNode = node;
            }
        }
        if (upscaleNode == null || compareNode == null) {
            JOptionPane.showMessageDialog(this,
                "当前工作流缺少 upscale_model 或 compare_image 节点（data/workflow_defs/anima_default.json）。",
                "工作流", JOptionPane.WARNING_MESSAGE);
            return false;
        }
        if (on) {
            var upscales = modelCatalog.get(ModelKind.UPSCALE);
            if (upscales.isEmpty()) {
                JOptionPane.showMessageDialog(this,
                    "本地模型库没有放大模型（upscale_models/）。先放一个 2x 模型并在「模型 → 本地模型库」刷新。",
                    "工作流", JOptionPane.WARNING_MESSAGE);
                return false;
            }
            String chosen = null;
            for (var entry : upscales) {
                if (entry.getName().toLowerCase().contains("2x")) {
                    chosen = entry.getName();
                    break;
                }
            }
            if (chosen == null) {
                chosen = upscales.get(0).getName();
            }
            upscaleNode.setEnabled(true);
            upscaleNode.setParam("model", chosen);
            compareNode.setEnabled(true);
            compareNode.setParam("mode", "before_vs_after");
            showMessage("已启用：模型放大（" + chosen + "）+ 对比合成。提交/编译预览时生效（产物为并排对比图）");
        } else {
            upscaleNode.setEnabled(false);
            compareNode.setEnabled(false);
            showMessage("已关闭：模型放大与对比合成（恢复默认文生图链）");
        }
        return true;
    }

    /**
     * 双击任务行 / 菜单「任务 → 预览选中产物」：打开图片预览。
     * 只允许 out/ 下的任务产物（ImagePreviewDialog 里再校验一次）。
     */
    private void previewSelectedTask() {
        int row = taskTable.getSelectedRow();
        if (row < 0) {
            JOptionPane.showMessageDialog(this, "先在下方任务队列表里选中一行。", "预览产物",
                JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        var records = queue.snapshot();
        if (row >= records.size()) {
            return;
        }
        var record = records.get(row);
        if (record.getState() != animlite.model.TaskRecord.State.SUCCESS || record.getOutputPath() == null) {
            JOptionPane.showMessageDialog(this, "这条任务还没有成功产物（状态：" + record.getState().getLabel() + "）。",
                "预览产物", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        ImagePreviewDialog.show(this, root, record.getOutputPath());
    }

    /** 只读文本窗口（编译预览、运维信息用）。 */
    private void showTextWindow(String title, String text) {
        JDialog dialog = new JDialog(this, title, false);
        JTextArea area = new JTextArea(text, 34, 100);
        area.setEditable(false);
        area.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        area.setLineWrap(false);
        dialog.setContentPane(new JScrollPane(area));
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        dialog.setSize(1040, 700);
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }

    /** 参数 / 种子 / 补充词一改就刷新预览，不用每次点按钮。 */
    private void installPreviewListeners() {
        javax.swing.event.ChangeListener cl = e -> updatePreview();
        widthSpinner.addChangeListener(cl);
        heightSpinner.addChangeListener(cl);
        stepsSpinner.addChangeListener(cl);
        cfgSpinner.addChangeListener(cl);
        DocumentListener dl = new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                updatePreview();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                updatePreview();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                updatePreview();
            }
        };
        seedField.getDocument().addDocumentListener(dl);
        extraTagsField.getDocument().addDocumentListener(dl);
        negativeTagsField.getDocument().addDocumentListener(dl);
    }

    /** 状态栏操作反馈：显示 5 秒，之后恢复定时器写的后端/队列状态，避免提示被 400ms 刷新立刻冲掉。 */
    private void showMessage(String text) {
        statusLabel.setText(text == null ? "" : text);
        statusMessageUntil = System.currentTimeMillis() + 5000L;
    }

    private void installTimer() {
        Timer timer = new Timer(400, e -> {
            taskModel.fireTableDataChanged();
            java.util.List<animlite.model.TaskRecord> snap = queue.snapshot();
            for (int i = snap.size() - 1; i >= 0; i--) {
                var rec = snap.get(i);
                if (rec.getState() == animlite.model.TaskRecord.State.SUCCESS
                    || rec.getState() == animlite.model.TaskRecord.State.FAILED) {
                    String key = rec.getTaskId() + ":" + rec.getState();
                    if (notifiedTerminal.add(key)) {
                        if (rec.getState() == animlite.model.TaskRecord.State.SUCCESS) {
                            showMessage("任务 " + rec.getTaskId() + " 完成 — 选中该任务行后双击可预览产物");
                            if (i < taskTable.getRowCount()) {
                                taskTable.setRowSelectionInterval(i, i);
                                taskTable.scrollRectToVisible(taskTable.getCellRect(i, 0, true));
                            }
                        } else {
                            String msg = rec.getMessage() == null ? "" : rec.getMessage().replace('\n', ' ');
                            showMessage("任务 " + rec.getTaskId() + " 失败："
                                + (msg.length() > 120 ? msg.substring(0, 120) + "…" : msg));
                        }
                    }
                }
            }
            if (System.currentTimeMillis() >= statusMessageUntil) {
                String base = "后端 " + backend.name()
                    + " ｜ 进行中 " + queue.runningCount() + " 个 ｜ 已提交 " + snap.size()
                    + " 个 ｜ 本地模型 " + modelCatalog.count()
                    + " 个（" + (modelCatalog.isAvailable() ? "目录可用" : shorten(modelCatalog.getStatus())) + "）";
                // 离线提示放最前面：状态栏右侧会被窗口宽度裁掉，放末尾看不见
                statusLabel.setText(offlineMode ? "离线模式：工作流 / 底模不可用 ｜ " + base : base);
            }
        });
        timer.start();
    }

    /** 路径里可能有 & / < 等字符，塞进 HTML tooltip 前先转义。 */
    private static String escapeHtml(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String shorten(String path) {
        if (path == null || path.isBlank()) {
            return "未配置（data/settings.json → comfyRoot）";
        }
        return path.length() > 48 ? "…" + path.substring(path.length() - 46) : path;
    }

    @Override
    public void dispose() {
        modelRefresh.close();
        super.dispose();
    }
}
