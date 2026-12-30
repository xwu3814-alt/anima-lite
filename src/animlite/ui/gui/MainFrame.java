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
 * ═══ 模块 11 · 界面 ═══
 *
 * 【一句话】主窗口（Swing 版）：左侧角色库列表，右侧 refcard / 参数 / 提示词预览，下方任务队列表；
 *           把「选卡 → 填参数 → 看预览 → 提交」串成一条可视化操作线。
 * 【主流程位置】上游：Main / GuiApp（模块 1）把装配好的依赖注入本类构造函数——角色库（模块 3）、
 *              编排器（模块 4）、队列（模块 5）、后端（模块 6）、节点图（模块 7）；
 *              下游：updatePreview / submitTask 调 PromptComposer#compose（模块 4），
 *              submitTask 再调 TaskQueue#submit（模块 5）；400ms 定时器读 TaskQueue#snapshot 刷任务表。
 *              采集对话框 LocalCollectDialog 属模块 8、PromptLibraryDialog / PromptPolishDialog 属模块 9、
 *              ModelCatalogDialog 属模块 10：本类只负责打开它们并接收结果，不实现其内部逻辑。
 * 【课程知识点】Swing MVC（JTable + AbstractTableModel）、事件监听器（ActionListener / DocumentListener /
 *              ListSelectionListener）、javax.swing.Timer 定时刷新、EDT 线程模型与 invokeLater、
 *              GridBagLayout / BorderLayout / JSplitPane 布局、匿名内部类重写 getToolTipText。
 * 【建议读法】先看构造函数（装配主线：装依赖 → buildMenu/buildContent → 三个 refresh → 装监听器和定时器）
 *              → onCardSelected / updatePreview（选卡联动与预览）→ submitTask（提交主线）
 *              → installTimer（任务表怎么自动刷新）→ 各 open*Dialog（弹窗入口，细节在各自模块）。
 *
 * <p>模块小引：界面只做两件事——展示数据、收集输入，绝不直接发 HTTP：出图的慢活全部交给
 * TaskQueue 的工作线程（模块 5），本类连 backend.poll 都不碰。Swing 组件不是线程安全的，
 * 所有控件读写都只在 EDT（事件分发线程）上做；后台线程要改界面必须先 SwingUtilities.invokeLater
 * 切回 EDT（见构造函数里 modelRefresh 的监听器）。任务状态靠一个 400ms 的 javax.swing.Timer
 * 读 TaskQueue#snapshot 拉取（Timer 回调天然在 EDT），而不是让工作线程反向推界面——
 * 「界面拉、后台跑」是本项目的线程分工。输入是用户的鼠标键盘 + 注入的服务对象，
 * 输出是屏幕上的表格/预览和一次 queue.submit 调用。</p>
 *
 * <p>2026-12 改版要点：
 *   - 角色列表来自角色库快照（CharacterRepository.reload）；
 *   - 右侧详情 = RefCard（只读视图），也是提示词身份块的来源；
 *   - 「采集新角色…」：Java 本地轻量采集（Danbooru + 可选 LLM），保存到 data/cards；
 *   - 「手动新增角色…」：不采集、不联网的空白表单，保存前同样走标签检查；
 *   - 新增「使用引导」与「创作词」。</p>
 *
 * <p>线程模型（答辩必问）：
 *   - 所有界面操作都在 EDT（事件分发线程）里做，Swing 组件不是线程安全的；
 *   - 耗时的出图任务不在这里做，交给 TaskQueue 的工作线程；
 *   - 界面靠一个 Timer 每 400ms 从队列取快照刷新，不阻塞、不自己轮询后端。</p>
 */
public class MainFrame extends JFrame {

    private static final long serialVersionUID = 1L;

    static {
        // 外观必须在任何 Swing 组件创建前装好；重复调用是幂等的。
        // 静态块在类第一次被加载时执行，早于任何实例字段初始化（字段里就有 Theme.button/pill）。
        Theme.install();
    }

    // ── 注入的依赖（构造时传入，之后不变；本类只调用它们，不 new 业务对象）──
    private final Path root;                    // 项目根目录：data/、out/ 等路径都从它 resolve
    private final CharacterRepository cards;    // 角色库（模块 3）：列表数据源
    private final PromptComposer composer;      // 提示词编排器（模块 4）：预览和提交都调 compose
    private final TaskQueue queue;              // 任务队列（模块 5）：submit 提交、snapshot 读状态
    private final HistoryStore history;         // 历史存储（模块 5）：传给 HistoryDialog 用
    private final ImageBackend backend;         // 后端接口（模块 6）：只读名称/列表/切换选择，不发 HTTP
    /** 提示词润色（LLM）；配置从 data/settings.json / 环境变量读取。 */
    private final PromptPolishService polishService;
    private final JButton polishButton = Theme.button("润色…", Theme.Kind.GHOST);
    /** 本地模型扫描（data/settings.json → comfyRoot），20 秒自动检测变化。 */
    private final LocalModelCatalog modelCatalog;
    private final ModelRefreshService modelRefresh;
    /** 节点工作流定义（编译预览 / 状态显示用；真实提交由后端使用同一份定义）。 */
    private final animlite.workflow.WorkflowGraph workflowGraph;

    // ── 表格与模型（Swing MVC：JTable 只管画，数据在 TableModel 里）──
    private final CardTableModel cardModel = new CardTableModel();  // 角色表模型：全量 + 关键字过滤后的可见行
    private final TaskTableModel taskModel;                         // 任务表模型：直接读 queue.snapshot()，无自己的缓存
    private final JTable cardTable = new JTable(cardModel);
    private final JTable taskTable;
    /** 左侧角色搜索框；本地新增角色后清空它，保证新角色能立刻被选中显示。 */
    private final JTextField filterField = new JTextField();

    // ── 右侧详情区控件（标题 / 元信息 / refcard 文本 / 提示词预览 / 创作词输入）──
    private final JLabel titleLabel = new JLabel("未选择角色");
    private final JLabel metaLabel = new JLabel(" ");
    private final JTextArea tagArea = new JTextArea(5, 30);
    private final JTextArea previewArea = new JTextArea(4, 30);
    private final JTextField extraTagsField = new JTextField();
    private final JTextField negativeTagsField = new JTextField();
    private final PromptLibraryService promptLibrary;
    private final JLabel cardPreviewLabel = new JLabel("暂无预览", SwingConstants.CENTER);
    private Path currentCardPreview;            // 当前缩略图对应的原图路径；点击看大图时用，null = 没有预览
    private final JComboBox<String> workflowBox = new JComboBox<>();
    private final JComboBox<String> modelBox = new JComboBox<>();
    private boolean populatingOptions;          // 重入保护：程序批量填下拉框时置 true，压掉 addItem 触发的选择事件
    /** 当前后端是否处于离线占位（工作流 / 底模列表为空）；状态栏据此常驻提示。 */
    private boolean offlineMode;
    // ── 生成参数控件（初值只是占位，选中角色后会被卡内默认值覆盖，见 onCardSelected）──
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
        spinner.setEditor(new JSpinner.NumberEditor(spinner, "0")); // NumberEditor 第二参是 DecimalFormat 模式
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

    /** 兼容旧调用（截图 / 其他入口）：未指定依赖时按 root 自动装配。转调八参构造，共享目录/节点图给 null。 */
    public MainFrame(Path root, CharacterRepository cards, PromptComposer composer,
                     TaskQueue queue, HistoryStore history, ImageBackend backend) {
        this(root, cards, composer, queue, history, backend, null, null);
    }

    /**
     * 主构造：接收模块 1 注入的全部依赖，完成「存依赖 → 建服务 → 搭界面 → 首刷 → 装监听器/定时器」。
     * 调用方：GuiApp.launch（正常 GUI 入口）、Frameshot.capture（离屏截图）。在 EDT 上执行。
     * 本方法只做装配和界面初始化，不提交任务、不发网络请求。
     *
     * @param sharedCatalog 主入口传进来的本地模型库（与后端共享同一快照）；null 时按 settings 新建
     * @param sharedGraph   主入口加载的节点工作流；null 时从 data/workflow_defs 再读一次
     */
    public MainFrame(Path root, CharacterRepository cards, PromptComposer composer,
                     TaskQueue queue, HistoryStore history, ImageBackend backend,
                     LocalModelCatalog sharedCatalog,
                     animlite.workflow.WorkflowGraph sharedGraph) {
        super("AnimaLite —— 角色库驱动的出图任务管理器");
        // ── 第 1 步：存下注入的依赖（只引用，不复制）──
        this.root = root;
        this.cards = cards;
        this.composer = composer;
        this.queue = queue;
        this.history = history;
        this.backend = backend;
        // ── 第 2 步：界面自用的两个轻服务（润色 / 提示词库），配置坏了只告警不崩 ──
        this.polishService = new PromptPolishService(root);
        this.promptLibrary = new PromptLibraryService(root);
        if (!this.promptLibrary.getLoadMessage().isBlank()) {
            animlite.util.Log.warn(this.promptLibrary.getLoadMessage());
        }
        AppSettings appSettings = AppSettings.load(root);
        // 模型目录优先用主入口共享的快照（和后端看到同一份）；没传才自己按 settings 扫
        if (sharedCatalog != null) {
            this.modelCatalog = sharedCatalog;
        } else {
            String comfyRoot = appSettings.getComfyRoot();
            this.modelCatalog = new LocalModelCatalog(
                comfyRoot == null || comfyRoot.isBlank() ? null : Paths.get(comfyRoot));
        }
        // 节点图同理：共享优先；自己加载失败记 null（界面降级为「工作流未加载」，不影响离线演示）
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
        // ── 第 3 步：模型目录定时刷新（20 秒一次，后台线程扫描磁盘）──
        this.modelRefresh = new ModelRefreshService(this.modelCatalog);
        this.modelRefresh.addListener(summary -> {
            if (summary != null && summary.hasChanges()) {
                // 定时刷新的监听器在后台线程回调；Swing 组件只能在 EDT 上改
                // invokeLater：把「改界面」这段排进 EDT 队列异步执行，本回调立刻返回，不阻塞扫描线程
                javax.swing.SwingUtilities.invokeLater(() -> {
                    refreshBackendOptions();
                    showMessage("本地模型库有变化：新增 " + summary.getAddedCount()
                        + "，删除 " + summary.getRemovedCount() + "，修改 " + summary.getChangedCount());
                });
            }
        });
        this.modelRefresh.start();
        // ── 第 4 步：任务表（模型直接读队列快照；匿名子类只重写 tooltip 行为）──
        this.taskModel = new TaskTableModel(queue);
        this.taskTable = new JTable(taskModel) {
            private static final long serialVersionUID = 1L;

            /**
             * 产物列（第 6 列）存的是绝对路径，列宽不够时表格会截断显示；
             * 悬停时按列宽折行给出全文，其它列仍用「双击预览」的通用提示。
             * Swing 在鼠标悬停时回调本方法；rowAtPoint/columnAtPoint 把鼠标坐标换算成行列号。
             */
            @Override
            public String getToolTipText(MouseEvent event) {
                int row = rowAtPoint(event.getPoint());
                int col = columnAtPoint(event.getPoint());
                if (row >= 0 && col == 6) {
                    Object value = getValueAt(row, col);
                    if (value != null && !value.toString().isBlank()) {
                        // <html><p width> 让 Swing 按 HTML 渲染 tooltip：定宽折行 + 先转义防路径里的特殊字符
                        return "<html><p width='460'>" + escapeHtml(value.toString()) + "</p></html>";
                    }
                }
                return "双击一行：预览该任务在 out/ 下的产物图片";
            }
        };

        // ── 第 5 步：搭界面骨架（菜单 + 内容面板），随后做首次数据刷新 ──
        setDefaultCloseOperation(EXIT_ON_CLOSE); // 关窗即退出 JVM（队列工作线程是守护线程，不会挂住进程）
        setJMenuBar(buildMenu());
        setContentPane(buildContent());
        refreshCards();            // 角色列表首刷
        refreshBackendOptions();   // 工作流/底模下拉框首刷（顺带判定离线模式）
        refreshModeLabel();        // 出图模式标签首刷
        if (cardModel.getRowCount() > 0) {
            cardTable.setRowSelectionInterval(0, 0); // 默认选中第一张卡，触发 onCardSelected 联动
        }
        // ── 第 6 步：装「输入即预览」监听器和 400ms 任务表定时器 ──
        installPreviewListeners();
        installTimer();
        // ── 第 7 步：窗口外观收尾（尺寸/最小尺寸/居中）──
        setBackground(Theme.BG);
        getContentPane().setBackground(Theme.BG);
        setSize(1240, 860);
        setMinimumSize(new Dimension(1080, 720));
        setLocationRelativeTo(null); // 相对 null = 屏幕居中
    }

    // ---------------------------------------------------------------- 界面搭建

    /**
     * 搭顶部菜单栏：数据 / 提示词 / 工作流 / 模型 / 任务 / 帮助 六个菜单。
     * 构造函数调一次。每个 JMenuItem 的 ActionListener 在用户点击该菜单项时触发（EDT 上），
     * 这里只做「转发到对应方法 / 打开对应对话框」，业务细节都在被调方法里。
     */
    private JMenuBar buildMenu() {
        JMenuBar bar = new JMenuBar();
        bar.setOpaque(true);
        bar.setBackground(Color.WHITE);
        bar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.BORDER));

        // ── 「数据」菜单：角色库的增删载入口 ──
        JMenu dataMenu = new JMenu("数据");
        JMenuItem reload = new JMenuItem("重新加载角色库");
        reload.addActionListener(e -> reloadAll()); // 点击 → 重读快照 + data/cards
        JMenuItem localCollect = new JMenuItem("采集新角色（自动整理并入库）…");
        localCollect.addActionListener(e -> openLocalCollectDialog()); // 点击 → 模块 8 采集对话框
        JMenuItem manualAdd = new JMenuItem("手动新增角色…");
        manualAdd.addActionListener(e -> openManualCharacterDialog()); // 点击 → 模块 8 手动表单
        JMenuItem exit = new JMenuItem("退出");
        exit.addActionListener(e -> dispose()); // 点击 → 关窗（dispose 里先停模型刷新线程）
        dataMenu.add(reload);
        dataMenu.add(localCollect);
        dataMenu.add(manualAdd);
        dataMenu.addSeparator();
        dataMenu.add(exit);

        // ── 「工作流」菜单：编译预览 / 图生图切换 / 放大对比开关 ──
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
        JCheckBoxMenuItem enhanceItem = new JCheckBoxMenuItem("SD 放大 2x + 对比合成（演示）");
        enhanceItem.setSelected(isUpscaleCompareEnabled()); // 勾选状态从节点图现状读，保证菜单和实际一致
        enhanceItem.setToolTipText("在内存里启用 upscale_model（UltimateSDUpscale：放大 2x + 低降噪重绘补细节）与 compare_image；"
            + "提交时产物会是并排对比图（需要 UltimateSDUpscale、Comfyroll 扩展）");
        enhanceItem.addActionListener(e -> {
            // 勾/取消瞬间触发：切换失败（缺节点/缺模型）就把勾选状态拨回去，界面不撒谎
            if (!toggleUpscaleCompare(enhanceItem.isSelected())) {
                enhanceItem.setSelected(!enhanceItem.isSelected());
            }
        });
        workflowMenu.add(enhanceItem);
        workflowMenu.addSeparator();
        JMenuItem workflowInfo = new JMenuItem(workflowGraph == null
            ? "当前：节点工作流未加载"
            : "当前：" + workflowGraph.getName() + "（" + workflowGraph.getNodes().size() + " 个节点）");
        workflowInfo.setEnabled(false); // 纯信息展示项：置灰不可点
        workflowMenu.add(workflowInfo);

        // ── 「模型」菜单：本地模型库对话框（模块 10）与手动重扫 ──
        JMenu modelMenu = new JMenu("模型");
        JMenuItem modelList = new JMenuItem("本地模型库（扫描结果 / 刷新）…");
        modelList.addActionListener(e -> {
            if (modelRefresh.isRunning()) {
                modelRefresh.refreshNow(); // 打开对话框前先同步扫一次，保证看到的是最新磁盘状态
            }
            new ModelCatalogDialog(this, modelCatalog, modelRefresh).setVisible(true); // 模块 10 对话框
        });
        modelMenu.add(modelList);
        JMenuItem modelRefreshItem = new JMenuItem("立即重新扫描磁盘");
        modelRefreshItem.addActionListener(e -> {
            var summary = modelRefresh.refreshNow(); // 同步扫描（磁盘 IO，量小可接受在 EDT 上做）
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
        modelFolder.setEnabled(false); // 纯信息展示项
        modelMenu.add(modelFolder);

        // ── 「任务」菜单：产物预览 / 历史记录 ──
        JMenu taskMenu = new JMenu("任务");
        JMenuItem previewArtifact = new JMenuItem("预览选中产物…（双击任务行）");
        previewArtifact.addActionListener(e -> previewSelectedTask());
        taskMenu.add(previewArtifact);
        taskMenu.addSeparator();
        JMenuItem historyItem = new JMenuItem("查看历史记录…");
        historyItem.addActionListener(e -> new HistoryDialog(this, history).setVisible(true));
        taskMenu.add(historyItem);

        // ── 「提示词」菜单：LLM 润色 / 本地词库（都是模块 9 的对话框）──
        JMenu promptMenu = new JMenu("提示词");
        JMenuItem polishItem = new JMenuItem("润色创作词（LLM）…");
        polishItem.addActionListener(e -> openPolishDialog());
        promptMenu.add(polishItem);
        JMenuItem libraryItem = new JMenuItem("提示词库（本地 " + promptLibrary.count() + " 条）…");
        libraryItem.addActionListener(e -> openPromptLibrary());
        promptMenu.add(libraryItem);
        promptMenu.addSeparator();
        JMenuItem promptTip = new JMenuItem("当前模型状态：" + polishService.status());
        promptTip.setEnabled(false); // 纯信息展示项：LLM 配置状态
        promptMenu.add(promptTip);

        // ── 「帮助」菜单：使用引导 / 关于 ──
        JMenu helpMenu = new JMenu("帮助");
        JMenuItem guide = new JMenuItem("使用引导…");
        guide.addActionListener(e -> GuideDialog.show(this));
        JMenuItem about = new JMenuItem("关于");
        about.addActionListener(e -> JOptionPane.showMessageDialog(this,
            "Anima Lite 2.0\nJava SE 课程作品\n"
                + "角色库快照 + 提示词编排 + 任务队列\n"
                + "提示词润色: " + polishService.status(),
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

    /**
     * 搭内容面板：左「角色库」卡片 + 右详情面板放进水平 JSplitPane，底部整窗宽状态条。
     * 构造函数调一次。这里同时给角色表装「选中联动」和搜索框的「输入即过滤」监听器。
     */
    private JPanel buildContent() {
        // ── 角色表：单选模式 + 列宽 + 选中监听 ──
        cardTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION); // 一次只能选一张卡
        Theme.table(cardTable);
        int[] cardWidths = {84, 72, 64, 44, 52, 40};
        for (int i = 0; i < cardWidths.length; i++) {
            cardTable.getColumnModel().getColumn(i).setPreferredWidth(cardWidths[i]);
        }
        cardTable.getSelectionModel().addListSelectionListener(e -> {
            // 选中变化时触发（鼠标点选 / setRowSelectionInterval 都会走到这）；
            // getValueIsAdjusting()=true 表示拖动过程中的中间事件，跳过，只处理最终落定的那次
            if (!e.getValueIsAdjusting()) {
                onCardSelected(cardTable.getSelectedRow());
            }
        });

        // ── 搜索框：DocumentListener 监听文本变化，边打字边过滤角色表 ──
        filterField.setFont(Theme.font(Font.PLAIN, 12f));
        filterField.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(Theme.BORDER), new EmptyBorder(7, 10, 7, 10)));
        filterField.setPreferredSize(new Dimension(0, 34));
        filterField.getDocument().addDocumentListener(new DocumentListener() {
            // 三个回调分别对应插入字符 / 删除字符 / 属性变化；纯文本框实际只会走前两个，
            // 但接口要求三个都实现，统一转给模型 setKeyword（内部会 fireTableDataChanged 重画表格）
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

        // ── 左侧卡片：搜索行（输入框 + 数量胶囊）在上，滚动角色表在下 ──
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

        // ── 左右分栏：左角色库、右详情；分隔条初始 430px，多出来的宽度按 0.38 比例分给左边 ──
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, buildDetailPanel());
        split.setResizeWeight(0.38);
        split.setDividerLocation(430);
        split.setDividerSize(10);
        split.setBorder(BorderFactory.createEmptyBorder());
        split.setOpaque(true);
        split.setContinuousLayout(true); // 拖分隔条时实时重排（而不是松手才刷新）
        split.setBackground(Theme.BG);

        // ── 整体：分栏占中间，状态条贴底 ──
        JPanel body = new JPanel(new BorderLayout(0, 10));
        body.setOpaque(true);
        body.setBackground(Theme.BG);
        body.setBorder(new EmptyBorder(12, 14, 12, 14));
        body.add(split, BorderLayout.CENTER);
        body.add(buildStatusBar(), BorderLayout.SOUTH);
        return body;
    }

    /** 底部状态条：后端 / 队列计数 / 提示，整窗宽。buildContent 调一次；文字由 showMessage 和 400ms 定时器轮流写。 */
    private JPanel buildStatusBar() {
        JPanel statusBar = new JPanel(new BorderLayout());
        statusBar.setBackground(Theme.NAVY_SOFT);
        statusBar.setBorder(new EmptyBorder(5, 14, 5, 14));
        statusLabel.setForeground(new Color(0xE2E8F0));
        statusLabel.setFont(Theme.font(Font.PLAIN, 11.5f));
        statusBar.add(statusLabel, BorderLayout.CENTER);
        return statusBar;
    }

    /**
     * 搭右侧详情面板（buildContent 经 JSplitPane 调一次）：
     * 上 = 角色标题/元信息；中 = 可滚动的纵向堆叠（refcard 卡 + 参数设置卡）；
     * 下 = 按钮行 + 「任务队列 / 提示词预览」双 Tab。末尾给两个下拉框装切换监听。
     */
    private JPanel buildDetailPanel() {
        JPanel panel = new JPanel(new BorderLayout(0, 8));
        panel.setOpaque(true);
        panel.setBackground(Theme.BG);
        panel.setBorder(new EmptyBorder(10, 16, 10, 16));
        JPanel stack = Theme.column();

        // ── 头部：角色名（大字）+ 作品/形态/来源（小字），onCardSelected 时更新 ──
        JPanel head = new JPanel(new BorderLayout(0, 2));
        head.setOpaque(false);
        titleLabel.setFont(Theme.font(Font.BOLD, 21f));
        titleLabel.setForeground(Theme.NAVY);
        metaLabel.setFont(Theme.font(Font.PLAIN, 11.5f));
        metaLabel.setForeground(Theme.MUTED);
        head.add(titleLabel, BorderLayout.NORTH);
        head.add(metaLabel, BorderLayout.CENTER);
        panel.add(head, BorderLayout.NORTH);

        // ── refcard 文本区：只读、按词折行；内容由 onCardSelected 填 ──
        tagArea.setEditable(false);
        tagArea.setLineWrap(true);
        tagArea.setWrapStyleWord(true);
        tagArea.setFont(Theme.font(Font.PLAIN, 12f));
        tagArea.setBackground(Color.WHITE);
        tagArea.setBorder(new EmptyBorder(2, 2, 2, 2));

        // ── 角色缩略图：点击弹大图预览（ImagePreviewDialog）；currentCardPreview 为 null 时点了没反应 ──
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
                // 单击缩略图触发；MouseAdapter 是适配器类，只重写关心的回调，免得实现整个 MouseListener
                if (currentCardPreview != null) {
                    ImagePreviewDialog.showFile(MainFrame.this, currentCardPreview, titleLabel.getText());
                }
            }
        });

        // refcard 卡片：左边标签文本（占大头），右边缩略图
        JPanel refcardContent = new JPanel(new BorderLayout(10, 0));
        refcardContent.setOpaque(false);
        refcardContent.add(Theme.scroll(tagArea), BorderLayout.CENTER);
        JPanel previewWrap = new JPanel(new BorderLayout());
        previewWrap.setOpaque(false);
        previewWrap.add(cardPreviewLabel, BorderLayout.NORTH);
        refcardContent.add(previewWrap, BorderLayout.EAST);

        stack.add(Theme.card("角色卡 · 触发词与外观标签", refcardContent));
        stack.add(Box.createVerticalStrut(6)); // 垂直垫片：两张卡之间留 6px 空隙
        stack.add(Theme.card("生成参数 · 工作流 · 底模 · 创作词", buildSetupPanel()));

        // ── 提示词预览区：只读文本，updatePreview 写它 ──
        previewArea.setEditable(false);
        previewArea.setLineWrap(true);
        previewArea.setWrapStyleWord(true);
        previewArea.setFont(Theme.font(Font.PLAIN, 11.5f));
        previewArea.setBackground(Color.WHITE);
        previewArea.setBorder(new EmptyBorder(2, 2, 2, 2));

        // 中部整体套滚动pane：内容超高时纵向滚动，禁横向滚动条
        JScrollPane stackScroll = new JScrollPane(stack);
        stackScroll.setBorder(BorderFactory.createEmptyBorder());
        stackScroll.getViewport().setBackground(Theme.BG);
        stackScroll.setOpaque(false);
        stackScroll.setHorizontalScrollBarPolicy(javax.swing.ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        stackScroll.getVerticalScrollBar().setUnitIncrement(18); // 滚轮一格滚 18px，默认 1px 太慢
        panel.add(stackScroll, BorderLayout.CENTER);

        // ── 底部按钮行：采集 / 刷新预览 / 打开输出目录 / 提交任务（点击即触发对应方法）──
        JPanel south = new JPanel(new BorderLayout(0, 8));
        south.setOpaque(false);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        buttons.setOpaque(false);
        JButton collectButton = Theme.button("采集新角色…", Theme.Kind.SECONDARY);
        collectButton.setToolTipText("查 Danbooru 自动整理，保存到本地角色库");
        collectButton.addActionListener(e -> openLocalCollectDialog());
        JButton previewButton = Theme.button("刷新预览", Theme.Kind.SECONDARY);
        previewButton.addActionListener(e -> updatePreview()); // 手动兜底：平时输入变化已自动刷
        JButton openOutButton = Theme.button("打开输出目录", Theme.Kind.SECONDARY);
        openOutButton.setToolTipText("在系统文件管理器里打开本项目的 out/ 目录");
        openOutButton.addActionListener(e -> openOutputDir());
        JButton submitButton = Theme.button("提交任务", Theme.Kind.PRIMARY);
        submitButton.addActionListener(e -> submitTask()); // 主操作按钮：唯一的提交入口
        buttons.add(collectButton);
        buttons.add(previewButton);
        buttons.add(openOutButton);
        buttons.add(submitButton);
        south.add(buttons, BorderLayout.NORTH);

        // ── 任务队列表：列宽 + 双击预览监听 ──
        Theme.table(taskTable);
        taskTable.setRowHeight(26);
        int[] taskWidths = {58, 110, 140, 56, 44, 58, 210};
        for (int i = 0; i < taskWidths.length; i++) {
            taskTable.getColumnModel().getColumn(i).setPreferredWidth(taskWidths[i]);
        }
        taskTable.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                // 左键双击某行时触发 → 预览该行任务的产物图片
                if (e.getClickCount() == 2 && javax.swing.SwingUtilities.isLeftMouseButton(e)) {
                    previewSelectedTask();
                }
            }
        });

        // ── 双 Tab：任务队列表 / 提示词预览，固定高度 126px ──
        JTabbedPane tabs = new JTabbedPane();
        tabs.setFont(Theme.font(Font.BOLD, 11.5f));
        tabs.setBackground(Color.WHITE);
        tabs.addTab("任务队列", Theme.scroll(taskTable));
        tabs.addTab("提示词预览", Theme.scroll(previewArea));
        JPanel bottom = Theme.card(null, tabs);
        bottom.setPreferredSize(new Dimension(0, 126));
        south.add(bottom, BorderLayout.CENTER);
        panel.add(south, BorderLayout.SOUTH);

        // ── 工作流/底模下拉框：用户手动切换时通知后端换选择（populatingOptions 挡掉程序填充引发的假事件）──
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

    /** 工作流 / 底模 / 出图模式 / 创作词 / 补充负面词：压成一张卡片，减少纵向碎片。buildDetailPanel 调一次。 */
    private JPanel buildSetupPanel() {
        JPanel content = new JPanel();
        content.setOpaque(false);
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS)); // 纵向盒式布局：一行行往下摞

        // 第一行组：五个生成参数（宽/高/步数/CFG/种子）
        content.add(buildParamsPanel());
        content.add(Box.createVerticalStrut(6));

        // 第二行：工作流下拉 + 底模下拉 + 出图模式标签（左），图生图入口按钮（右）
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
        img2imgButton.addActionListener(e -> openImg2ImgDialog()); // 点击 → 图生图设置对话框
        backendRow.add(img2imgButton, BorderLayout.EAST);

        // 第三行：创作词输入框 + 「润色…」按钮（LLM 建议只写回这个框，不自动提交）
        JPanel extraRow = new JPanel(new BorderLayout(8, 0));
        extraRow.setOpaque(false);
        extraRow.add(Theme.muted("创作词"), BorderLayout.WEST);
        extraTagsField.setToolTipText("创作层：动作 / 表情 / 构图 / 光照 / 场景等；英文逗号分隔，也可先写中文草稿再点「润色…」。不改角色身份");
        styleField(extraTagsField);
        extraRow.add(extraTagsField, BorderLayout.CENTER);
        polishButton.setToolTipText("调用 LLM 把中文/英文草稿润色成英文标签建议（只改创作词，不自动提交）");
        polishButton.addActionListener(e -> openPolishDialog()); // 绑定按钮 → 润色对话框
        extraRow.add(polishButton, BorderLayout.EAST);

        // 第四行：补充负面词输入框（提示词库「加入负面」也写这里）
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

    /** 输入框统一成细描边 + 内边距，和卡片风格一致。buildSetupPanel 对两个创作词框各调一次。 */
    private static void styleField(JTextField field) {
        field.setFont(Theme.font(Font.PLAIN, 12f));
        field.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(Theme.BORDER), new EmptyBorder(5, 8, 5, 8)));
    }

    /**
     * 五个生成参数一行摆开：GridBagLayout 按 gridx 0..9 依次放「标签+控件」对。
     * buildSetupPanel 调一次。控件值的读取在 collectParams，改动监听在 installPreviewListeners。
     */
    private JPanel buildParamsPanel() {
        JPanel params = new JPanel(new GridBagLayout());
        params.setOpaque(false);
        GridBagConstraints p = new GridBagConstraints(); // 一份约束反复改 gridx 复用：每格间距 10px、靠左对齐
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
        p.weightx = 1; // 末尾空格子吃掉全部剩余宽度，把前面的控件挤成紧凑一排
        params.add(new JLabel(" "), p);
        params.setMinimumSize(new Dimension(0, 56));
        return params;
    }

    // ---------------------------------------------------------------- 数据与刷新

    /**
     * 把后端支持的工作流 / 底模填进下拉框（离线后端返回空列表，就不显示内容）。
     * 调用方：构造首刷、模型目录变化回调（invokeLater 切回 EDT 后）。
     * 全程置 populatingOptions=true：removeAllItems/addItem 会触发 ActionEvent，
     * 不加这个标志会把「程序填充」误当成「用户切换」而错调 backend.select*。
     */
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
                modelBox.setSelectedItem(current); // 回填后端当前选中的底模，界面与后端保持一致
            }
        } finally {
            populatingOptions = false; // finally 保证中途抛异常也能复位标志，不然下拉框从此失灵
        }
        // 列表为空 = 离线 Mock：禁用两个下拉框并记下 offlineMode，状态栏据此常驻离线提示
        boolean usable = workflowBox.getItemCount() > 0;
        workflowBox.setEnabled(usable);
        modelBox.setEnabled(usable);
        this.offlineMode = !usable;
        String offlineHint = usable ? null
            : "离线模式：工作流 / 底模列表为空——启动时没连上 ComfyUI 会自动回退离线，加 --online 可强制联网";
        workflowBox.setToolTipText(offlineHint);
        modelBox.setToolTipText(offlineHint);
    }

    /** 把仓库里的全部角色同步给表格模型（调用方：构造、重新加载、本地新增后）。顺带更新数量胶囊和窗口标题。 */
    private void refreshCards() {
        cardModel.setCards(cards.all()); // 模型内部 applyFilter → fireTableDataChanged，表格自动重画
        cardCountLabel.setText(String.valueOf(cards.size()));
        setTitle("AnimaLite — 角色库 " + cards.size() + " 张 · " + backend.name());
    }

    /** 「数据 → 重新加载角色库」：重新读快照 + data/cards，再刷新列表并选中第一张。菜单点击时触发。 */
    private void reloadAll() {
        cards.reload(root);
        refreshCards();
        if (cardModel.getRowCount() > 0) {
            cardTable.setRowSelectionInterval(0, 0); // 选中第一行 → 触发 selection 监听 → onCardSelected
        }
        showMessage("已重新加载：角色库快照 " + cards.getLibraryCount()
            + " 张 + 自定义 " + cards.getCustomCount() + " 张");
    }

    /** 来源枚举转中文短标签（详情区 metaLabel 用）：anima=快照 / local=本地采集 / 其它=自定义卡。 */
    private static String sourceLabel(CharacterCard card) {
        if ("anima".equalsIgnoreCase(card.getSource())) {
            return "角色库快照";
        }
        if ("local".equalsIgnoreCase(card.getSource())) {
            return "本地采集";
        }
        return "自定义卡";
    }

    /**
     * 本地轻量采集：Danbooru 抓取 + 可选 LLM 整理 → 核对 → 写 data/cards/local_*.json。
     * 弹窗关闭且 savedId 非空时，重载角色库并选中新角色。
     * 入口：「数据」菜单项 / 底部「采集新角色…」按钮。对话框本体属模块 8（LocalCollectDialog）。
     */
    private void openLocalCollectDialog() {
        LocalCollectDialog dialog = new LocalCollectDialog(this, root, cards, promptLibrary);
        dialog.setVisible(true); // 模态对话框：这句会阻塞到用户关闭（仍在 EDT，模态有自己的事件泵）
        reloadAfterLocalSave(dialog.getSavedId()); // 关闭后问结果：保存了才重载
    }

    /** 不采集、手动填写字段后直接写入本地角色库；保存前同样走 CharacterTagValidator。复用模块 8 对话框的手动模式（末参 true）。 */
    private void openManualCharacterDialog() {
        LocalCollectDialog dialog = new LocalCollectDialog(this, root, cards, promptLibrary, true);
        dialog.setVisible(true);
        reloadAfterLocalSave(dialog.getSavedId());
    }

    /**
     * 本地保存成功后的收尾（两个采集入口共用）：重载角色库 → 清空搜索词 → 定位并选中新卡 → 状态栏报数。
     * id 为 null 表示用户没保存就关了对话框，直接返回不动任何东西。
     */
    private void reloadAfterLocalSave(String id) {
        if (id == null) {
            return;
        }
        cards.reload(root);
        filterField.setText(""); // 清过滤词：否则新角色可能被旧关键字滤掉，选不中
        refreshCards();
        int row = cardModel.indexOf(cards.get(id)); // 在「过滤后的可见行」里找新卡的行号
        if (row >= 0) {
            cardTable.setRowSelectionInterval(row, row);
            cardTable.scrollRectToVisible(cardTable.getCellRect(row, 0, true)); // 滚动表格让新卡露出来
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
            Files.createDirectories(outDir); // 已存在则什么都不做（幂等）
            if (!Desktop.isDesktopSupported()
                || !Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                throw new IOException("当前桌面环境不支持打开文件夹");
            }
            Desktop.getDesktop().open(outDir.toFile()); // 交给操作系统默认文件管理器
            showMessage("已打开输出目录：" + outDir.toAbsolutePath());
        } catch (IOException | IllegalArgumentException | UnsupportedOperationException e) {
            // multi-catch：三种失败统一弹窗提示；异常若冒到 EDT 只会打印栈、用户毫无感知
            JOptionPane.showMessageDialog(this,
                "无法打开输出目录：\n" + outDir.toAbsolutePath() + "\n\n" + e.getMessage(),
                "操作失败", JOptionPane.WARNING_MESSAGE);
        }
    }

    /**
     * 打开 LLM 润色对话框（模块 9 PromptPolishDialog）。预填“创作词”；采用后只写回这一个文本框，
     * 用户还可以继续编辑，点「提交任务」才会真正出图。
     * 第二个参数是「采用建议」回调：用户在对话框里点采用时执行（EDT 上），
     * 写回文本框 → 光标移到末尾 → 状态栏说明未提交 → 顺手刷预览。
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

    /**
     * 打开本地提示词库（模块 9 PromptLibraryDialog）；加入正面/负面只改创作词文本框，不自动提交，也不碰身份块。
     * 两个 lambda 分别是「加入正面」「加入负面」回调，都转 appendTag 去重追加；关窗后刷一次预览。
     */
    private void openPromptLibrary() {
        PromptLibraryDialog dialog = new PromptLibraryDialog(this, promptLibrary,
            tag -> appendTag(extraTagsField, tag),
            tag -> appendTag(negativeTagsField, tag));
        dialog.setVisible(true);
        updatePreview();
    }

    /** 把 tag 追加到创作词输入框末尾；已存在（忽略大小写）就不重复加。提示词库回调调用。 */
    private void appendTag(JTextField field, String tag) {
        String text = field.getText() == null ? "" : field.getText().trim();
        for (String part : text.split("[,\\n]")) { // 按逗号或换行拆现有词，逐个比对
            if (part.trim().equalsIgnoreCase(tag)) {
                return; // 已有同名词：静默不加，避免重复标签
            }
        }
        field.setText(text.isEmpty() ? tag : text + ", " + tag);
        field.setCaretPosition(field.getText().length()); // 光标移末尾，方便继续手输
        showMessage("已加入创作词：" + tag + "（未提交）");
    }

    /**
     * 选中角色时加载它的标准预览缩略图（data/previews/&lt;id 的 / 换成 __&gt;.jpg）。
     * 按需加载、只加载当前选中的这一张；没有预览就显示“暂无预览”。点击缩略图看大图。
     * onCardSelected 调它；三种落空情况（无卡/无文件/图损坏）都回落到占位文案。
     */
    private void updateCardPreview(CharacterCard card) {
        currentCardPreview = null;
        if (card == null) {
            cardPreviewLabel.setIcon(null);
            cardPreviewLabel.setText("暂无预览");
            return;
        }
        // id 里可能带 "/"（如 series/name），文件名不允许，替换成 "__"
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
        if (w <= 0 || h <= 0) { // 宽高非法 = 文件损坏或格式不认
            cardPreviewLabel.setIcon(null);
            cardPreviewLabel.setText("暂无预览");
            return;
        }
        // 等比缩放到 126×186 盒子内（取两方向比例的较小者，保证不超框）
        double scale = Math.min(126.0 / w, 186.0 / h);
        int scaledW = Math.max(1, (int) Math.round(w * scale));
        int scaledH = Math.max(1, (int) Math.round(h * scale));
        Image scaled = icon.getImage().getScaledInstance(scaledW, scaledH, Image.SCALE_SMOOTH); // 平滑缩放，缩略图不糊
        cardPreviewLabel.setText("");
        cardPreviewLabel.setIcon(new ImageIcon(scaled));
        currentCardPreview = file; // 记住原图路径：点击缩略图时给 ImagePreviewDialog 看大图
    }

    /**
     * 选中角色后的联动（表格 selection 监听器调用）：
     * 缩略图 → refcard 文本 → 把角色默认参数填回参数区 → 刷新提示词预览。
     * 这里只读 CharacterCard，不改它。row 无效（-1 / 越界）时 getCard 返回 null，走清空分支。
     */
    private void onCardSelected(int row) {
        CharacterCard card = cardModel.getCard(row);
        updateCardPreview(card);
        if (card == null) {
            // 没选卡：右侧全部还原成占位状态
            titleLabel.setText("未选择角色");
            metaLabel.setText(" ");
            tagArea.setText("");
            previewArea.setText("");
            return;
        }
        // ── 标题与元信息：中文名 / 英文名 + 作品·形态·来源·状态 ──
        RefCard ref = new RefCard(card); // RefCard 是角色卡的只读视图（模块 3），renderText 出整段文本
        titleLabel.setText(card.getName()
            + (card.getNameEn().isBlank() ? "" : "  /  " + card.getNameEn()));
        String sourceLabel = sourceLabel(card);
        metaLabel.setText("作品: " + (card.getWorkName().isBlank() ? card.getSeries() : card.getWorkName())
            + "  ·  形态: " + card.getMorph()
            + "  ·  来源: " + sourceLabel
            + (card.getStatus().isBlank() ? "" : "  ·  " + card.getStatus()));
        // refcard 文本从「触发词:」开始截取：前面的名字/作品行上面已经展示过，不重复
        String refText = ref.renderText();
        int from = refText.indexOf("触发词:");
        tagArea.setText(from >= 0 ? refText.substring(from) : refText);
        tagArea.setCaretPosition(0); // 光标回开头：文本区默认滚到末尾，这里让用户从头看

        // ── 参数回填：换卡即用该卡的默认宽高/步数/CFG/seed（setValue 会触发 ChangeListener → 自动刷预览）──
        GenParams defaults = card.getDefaults();
        widthSpinner.setValue(defaults.getWidth());
        heightSpinner.setValue(defaults.getHeight());
        stepsSpinner.setValue(defaults.getSteps());
        cfgSpinner.setValue(defaults.getCfg());
        seedField.setText(String.valueOf(defaults.getSeed()));
        updatePreview(); // 兜底再刷一次：即使参数没变（监听器不触发）预览也要跟着换卡更新
    }

    /**
     * 把界面上的参数收集成 GenParams；非法时抛 IllegalArgumentException，由调用方提示。
     * updatePreview / submitTask / showWorkflowPreview 三处共用。
     * 种子解析失败抛 NumberFormatException（它是 IllegalArgumentException 的子类，调用方分开接给出更准的文案）。
     */
    private GenParams collectParams() {
        GenParams params = new GenParams(
            ((Number) widthSpinner.getValue()).intValue(), // Spinner.getValue 返回 Object，实际是 Number，强转取整
            ((Number) heightSpinner.getValue()).intValue(),
            ((Number) stepsSpinner.getValue()).intValue(),
            ((Number) cfgSpinner.getValue()).doubleValue(),
            Long.parseLong(seedField.getText().trim())); // 种子是自由文本框：非整数在这里炸
        params.validate(); // 范围自检（模块 3 GenParams）：宽高/步数越界抛中文异常
        return params;
    }

    /** 读创作词框 → 拆成标签列表（updatePreview / submitTask 用）。与 extraNegativeTags 一组：只是取的框不同。 */
    private List<String> extraTags() {
        return splitExtra(extraTagsField.getText());
    }

    /** 读补充负面词框 → 拆成标签列表。 */
    private List<String> extraNegativeTags() {
        return splitExtra(negativeTagsField.getText());
    }

    /** 按逗号/换行拆词：去空白、丢空段、去重（contains 判重，量小够用）。空文本返回空列表而非 null。 */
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

    /** 历史/队列里的“创作”列：只放创作词摘要，不再带场景 id。压缩空白、超 80 字截断加省略号；空则 "-"。 */
    private String creativeSummary() {
        String text = extraTagsField.getText();
        if (text == null || text.isBlank()) {
            return "-";
        }
        text = text.replaceAll("\\s+", " ").trim(); // 连续空白（含换行）压成一个空格，表格里不换行
        return text.length() <= 80 ? text : text.substring(0, 80) + "…";
    }

    /**
     * 刷新提示词预览：身份块 + 创作词 + 参数 → PromptBundle → 只读文本框。
     * 只做 compose，不提交（提交在 {@link #submitTask()}）。
     * 调用方：选卡联动、参数/文本监听器、「刷新预览」按钮、润色/词库采用后、图生图切换后。
     * 失败行为：没选卡给引导文案；种子/参数非法把错误写进预览区本身（不弹窗，打字过程中别打扰用户）。
     */
    private void updatePreview() {
        CharacterCard card = cardModel.getCard(cardTable.getSelectedRow());
        if (card == null) {
            // 区分「库是空的」和「有卡但没选」，给不同的下一步指引
            previewArea.setText(cards.size() == 0
                ? "角色库为空：先点「数据 → 采集新角色…」或「数据 → 手动新增角色…」加一张卡。"
                : "先在左边选一张角色卡。");
            return;
        }
        try {
            // 与提交完全同一条编排路径：预览看到什么，提交就是什么（所见即所提）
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
            previewArea.setCaretPosition(0); // 回到开头，正/负面串很长时先看到 positive
        } catch (NumberFormatException e) {
            previewArea.setText("种子必须是整数。");
        } catch (IllegalArgumentException e) {
            previewArea.setText("参数不合法：" + e.getMessage());
        }
    }

    /**
     * 提交任务：compose → TaskQueue.submit（立刻返回 taskId，不阻塞界面）。
     * 参数 / 种子非法或文本校验被拦截时弹中文提示，不入队。
     * 唯一触发点：底部「提交任务」按钮。真正的 HTTP 提交/轮询在队列工作线程里（模块 5），
     * 本方法在 EDT 上只做「编排 + 登记」，毫秒级返回；后续状态由 400ms 定时器刷出来。
     */
    private void submitTask() {
        CharacterCard card = cardModel.getCard(cardTable.getSelectedRow());
        if (card == null) {
            JOptionPane.showMessageDialog(this, "请先在左边选择一张角色卡", "提示", JOptionPane.WARNING_MESSAGE);
            return;
        }
        try {
            PromptBundle bundle = composer.compose(card, collectParams(), extraTags(), extraNegativeTags());
            // submit 内部：安全校验 → 编号建档 → 丢线程池，立刻返回任务号（见 TaskQueue#submit）
            String taskId = queue.submit(bundle, card.getId(), creativeSummary());
            showMessage("已提交 " + taskId + "，后台线程处理中…（后端：" + backend.name() + "）");
        } catch (NumberFormatException e) {
            JOptionPane.showMessageDialog(this, "种子必须是整数", "参数错误", JOptionPane.ERROR_MESSAGE);
        } catch (IllegalArgumentException e) {
            // 参数越界 / SafetyGuard 拦截都走这里：中文原因直接弹给用户，任务根本没进队列
            JOptionPane.showMessageDialog(this, e.getMessage(), "参数错误", JOptionPane.ERROR_MESSAGE);
        }
    }

    /**
     * 「工作流 → 节点与编译预览」：展示 enabled 的节点链，并在真实后端下编译出 ComfyUI API JSON。
     * 不提交、不改界面数据，只是把「节点图 → API JSON」的对应关系摆出来看。
     * instanceof 模式匹配（Java 16+）：只有真 ComfyUI 后端才有 previewApiJson，Mock 走降级分支只展示提示词。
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
                // 逐节点列出启用状态：type 为 null（未知类型）时退回显示原始 typeId
                sb.append("节点（第一版固定槽位、自动连线，不是自由拖线画布）：\n");
                for (WorkflowNode node : workflowGraph.getNodes()) {
                    sb.append(node.isEnabled() ? "  [启用] " : "  [关闭] ")
                        .append(node.getType() == null ? node.getTypeId() : node.getType().getDisplayName())
                        .append("  (id=").append(node.getId()).append(")\n");
                }
                sb.append('\n');
            }
            if (backend instanceof ComfyUIBackend comfyBackend && workflowGraph != null) {
                // 真实后端：把同一份 PromptBundle 打包成 GenerationRequest，编译出将要提交的 API JSON（只看不发）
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

    /** 在节点图里找第一个指定类型的节点；图未加载或没有该类型返回 null。图生图/放大对比等开关都靠它定位节点。 */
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

    /**
     * 刷新“出图模式”标签：文生图 / 图生图（denoise、底图名）。
     * 判定依据是节点图里两个起始节点的 enabled 状态：img2img 启用优先显示图生图，否则看 txt2img。
     * 调用方：构造首刷、restoreTxt2Img / applyImg2Img 切换后。
     */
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
            String d = denoise == null ? "0.55" : String.valueOf(denoise); // 参数缺失给默认值兜底
            String file = image == null || String.valueOf(image).isBlank() ? "未选底图" : String.valueOf(image);
            modeLabel.setText("图生图 · denoise " + d + " · 底图 " + file);
        } else if (gen != null && gen.isEnabled()) {
            modeLabel.setText("文生图");
        } else {
            modeLabel.setText("未启用起始节点"); // 两个起始节点都关着：提交会失败，先把状态亮出来
        }
    }

    /**
     * 打开“图生图设置”：选底图 + 手选 denoise；确认后切换到 IMG2IMG 起始节点。
     * 入口：「工作流」菜单项 / 设置面板「图生图…」按钮。
     * Img2ImgDialog.open 返回 null=用户取消；choice.restore()=用户选了恢复文生图；否则走 applyImg2Img。
     */
    private void openImg2ImgDialog() {
        if (workflowGraph == null) {
            JOptionPane.showMessageDialog(this, "工作流定义没有加载，无法切换图生图。", "工作流",
                JOptionPane.WARNING_MESSAGE);
            return;
        }
        WorkflowNode img = nodeOfType(NodeType.IMG2IMG);
        double currentDenoise = 0.55; // 对话框初值：带上当前节点的 denoise，没有就用默认 0.55
        if (img != null) {
            Object v = img.getParam("denoise");
            if (v instanceof Number n) { // instanceof 模式匹配：是数字才取值，字符串等脏数据不炸
                currentDenoise = n.doubleValue();
            }
        }
        Img2ImgDialog.Choice choice = Img2ImgDialog.open(this, root, currentDenoise);
        if (choice == null) {
            return; // 用户取消：什么都不改
        }
        if (choice.restore()) {
            restoreTxt2Img();
            return;
        }
        applyImg2Img(choice);
    }

    /** 恢复默认文生图：启用 txt2img、关闭 img2img（底图/denoise 参数留着，下次可继续用）。菜单项 / 对话框「恢复」触发。 */
    private void restoreTxt2Img() {
        WorkflowNode gen = nodeOfType(NodeType.TXT2IMG);
        if (gen == null) {
            JOptionPane.showMessageDialog(this, "当前工作流没有 txt2img 节点。", "工作流", JOptionPane.WARNING_MESSAGE);
            return;
        }
        WorkflowNode img = nodeOfType(NodeType.IMG2IMG);
        if (img != null) {
            img.setEnabled(false); // 只关不清参：image/denoise 留在节点上，下次切回图生图还能用
        }
        gen.setEnabled(true);
        refreshModeLabel(); // 模式标签跟着节点状态走
        updatePreview();
    }

    /**
     * 应用图生图：把选中的底图复制到 ComfyUI/input/（LoadImage 只认 input 根目录里的文件名），
     * 设置 img2img 节点的 image 与 denoise，并启用 img2img、关闭 txt2img。
     * openImg2ImgDialog 确认后调用。任何一步失败（没配 comfyRoot / 格式不支持 / 复制 IO 错）
     * 都弹窗告知并保持原模式不变。注意：这里改的是内存里的节点图，不写回 JSON 文件。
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
            // 校验扩展名白名单：LoadImage 认的常见格式才放行
            String sourceName = choice.source().getFileName().toString();
            int dot = sourceName.lastIndexOf('.');
            String ext = dot < 0 ? "" : sourceName.substring(dot + 1).toLowerCase();
            if (!List.of("png", "jpg", "jpeg", "webp", "bmp").contains(ext)) {
                JOptionPane.showMessageDialog(this, "不支持的图片格式：" + ext, "图生图", JOptionPane.WARNING_MESSAGE);
                return;
            }
            // 目标名用 UUID 随机段：避免和用户 input 目录里已有文件重名，也不暴露原始路径
            String targetName = "animlite_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12) + "." + ext;
            Path target = inputDir.resolve(targetName);
            Files.copy(choice.source(), target, StandardCopyOption.REPLACE_EXISTING);

            // 节点图里没有 img2img 节点就现补一个（老版本 JSON 可能没带）
            WorkflowNode img = nodeOfType(NodeType.IMG2IMG);
            if (img == null) {
                img = new WorkflowNode("img2img", NodeType.IMG2IMG);
                workflowGraph.addNode(img);
            }
            img.setEnabled(true);
            img.setParam("image", targetName); // 只存文件名：LoadImage 从 input 根目录按名找
            img.setParam("denoise", choice.denoise());
            WorkflowNode gen = nodeOfType(NodeType.TXT2IMG);
            if (gen != null) {
                gen.setEnabled(false); // 两个起始节点互斥：启用图生图就必须关文生图
            }
            refreshModeLabel();
            updatePreview();
        } catch (Exception ex) {
            // 兜底接所有异常（IO/安全等）：弹窗报错，不让异常冒到 EDT
            JOptionPane.showMessageDialog(this, "设置图生图失败：" + ex.getMessage(), "图生图",
                JOptionPane.ERROR_MESSAGE);
        }
    }

    /** 读当前节点图判断「放大+对比」是否都启用（菜单勾选框的初始状态用）。图未加载视为关闭。 */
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
        return upscale && compare; // 两个都开才算开启：只开一半不构成对比链路
    }

    /**
     * 演示开关（只在内存里改，不直接写 JSON）：
     * 启用「SD 放大 2x」+「对比合成」后，提交会走 UpscaleModelLoader → UltimateSDUpscale（放大 2x 后再低降噪重绘补细节）
     * → CR Simple Image Compare → SaveImage，产物是一张前后并排对比图。关闭时恢复默认链，不改其他节点。
     * 菜单勾选框触发；返回 false = 切换失败（图未加载/缺节点/缺放大模型），调用方据此把勾选拨回去。
     */
    private boolean toggleUpscaleCompare(boolean on) {
        if (workflowGraph == null) {
            JOptionPane.showMessageDialog(this, "工作流定义没有加载，无法切换。", "工作流", JOptionPane.WARNING_MESSAGE);
            return false;
        }
        // 先定位两个目标节点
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
            // 开启前置检查：本地必须扫得到放大模型，否则提交了也跑不起来
            var upscales = modelCatalog.get(ModelKind.UPSCALE);
            if (upscales.isEmpty()) {
                JOptionPane.showMessageDialog(this,
                    "本地模型库没有放大模型（upscale_models/）。先放一个放大模型（如 4x_foolhardy_Remacri.pth）并在「模型 → 本地模型库」刷新。",
                    "工作流", JOptionPane.WARNING_MESSAGE);
                return false;
            }
            // 选模型策略：优先常用 4x_foolhardy_Remacri.pth；都没有就退 4x 模型，再没有拿第一个兜底。
            // 目标倍率由 UltimateSDUpscale 的 upscale_by=2 决定，跟放大模型自身倍率（2x/4x）无关。
            String chosen = null;
            for (var entry : upscales) {
                if (entry.getName().toLowerCase().contains("remacri")) {
                    chosen = entry.getName();
                    break;
                }
            }
            if (chosen == null) {
                for (var entry : upscales) {
                    if (entry.getName().toLowerCase().contains("4x")) {
                        chosen = entry.getName();
                        break;
                    }
                }
            }
            if (chosen == null) {
                chosen = upscales.get(0).getName();
            }
            upscaleNode.setEnabled(true);
            upscaleNode.setParam("model", chosen);
            compareNode.setEnabled(true);
            compareNode.setParam("mode", "before_vs_after"); // 对比模式：原图 vs 放大后并排
            showMessage("已启用：SD 放大 2x（" + chosen + " + 低降噪重绘）+ 对比合成。提交/编译预览时生效（产物为并排对比图）");
        } else {
            upscaleNode.setEnabled(false);
            compareNode.setEnabled(false);
            showMessage("已关闭：SD 放大与对比合成（恢复默认文生图链）");
        }
        return true;
    }

    /**
     * 双击任务行 / 菜单「任务 → 预览选中产物」：打开图片预览。
     * 只允许 out/ 下的任务产物（ImagePreviewDialog 里再校验一次）。
     * 行号越界静默返回（快照可能在双击瞬间变短）；非 SUCCESS 或无产物路径弹提示不开窗。
     */
    private void previewSelectedTask() {
        int row = taskTable.getSelectedRow();
        if (row < 0) {
            JOptionPane.showMessageDialog(this, "先在下方任务队列表里选中一行。", "预览产物",
                JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        var records = queue.snapshot(); // 以快照为准取记录，而不是信表格缓存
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

    /** 只读文本窗口（编译预览、运维信息用）。非模态：不挡主窗操作；等宽字体方便看 JSON 对齐。 */
    private void showTextWindow(String title, String text) {
        JDialog dialog = new JDialog(this, title, false); // 第三参 false = 非模态
        JTextArea area = new JTextArea(text, 34, 100);
        area.setEditable(false);
        area.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        area.setLineWrap(false); // 不折行：JSON 长行靠横向滚动看，保住结构
        dialog.setContentPane(new JScrollPane(area));
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE); // 关这只窗只销毁自己，不退程序
        dialog.setSize(1040, 700);
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }

    /**
     * 参数 / 种子 / 补充词一改就刷新预览，不用每次点按钮。构造函数调一次。
     * JSpinner 用 ChangeListener（值变化触发）；JTextField 用 DocumentListener（文本变化触发），
     * 两类事件都在 EDT 上回调，updatePreview 里改控件是安全的。
     */
    private void installPreviewListeners() {
        javax.swing.event.ChangeListener cl = e -> updatePreview(); // 一个监听器实例挂四个 spinner
        widthSpinner.addChangeListener(cl);
        heightSpinner.addChangeListener(cl);
        stepsSpinner.addChangeListener(cl);
        cfgSpinner.addChangeListener(cl);
        DocumentListener dl = new DocumentListener() {
            // 插入/删除字符各触发一次；changedUpdate 是属性变化（纯文本框基本不走），一并实现满足接口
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

    /**
     * 状态栏操作反馈：显示 5 秒，之后恢复定时器写的后端/队列状态，避免提示被 400ms 刷新立刻冲掉。
     * 各操作成功/失败处调用。实现方式：记下截止时刻，installTimer 里过了截止才允许覆盖 statusLabel。
     */
    private void showMessage(String text) {
        statusLabel.setText(text == null ? "" : text);
        statusMessageUntil = System.currentTimeMillis() + 5000L; // 保护期 5 秒：期间定时器不碰状态栏文字
    }

    /**
     * 界面定时器：每 400ms 把队列快照刷到任务表；第一次看到任务变成
     * 成功 / 失败时只提示一次（notifiedTerminal 去重），成功时自动选中该行。
     * 所有控件更新都在 EDT 上（Timer 的回调本来就在 EDT）。
     * 这是「界面拉、后台跑」的拉取端：javax.swing.Timer 不是 java.util.Timer，
     * 它的 ActionListener 由 Swing 事件泵在 EDT 上派发，所以这里改表格/状态栏无需再 invokeLater。
     * 400ms 与 TaskQueue 的轮询间隔同量级：状态变化最多晚 0.4 秒可见，肉眼无感又不空转。
     */
    private void installTimer() {
        Timer timer = new Timer(400, e -> {
            // ① 通知任务表重画：TaskTableModel 没有缓存，fireTableDataChanged 后 JTable
            //    重新调 getRowCount/getValueAt，每次都现读 queue.snapshot()，拿到的就是最新状态
            taskModel.fireTableDataChanged();
            java.util.List<animlite.model.TaskRecord> snap = queue.snapshot();
            // ② 倒序扫快照：最新的任务在尾部，倒着找先命中最近完成的，提示更及时
            for (int i = snap.size() - 1; i >= 0; i--) {
                var rec = snap.get(i);
                if (rec.getState() == animlite.model.TaskRecord.State.SUCCESS
                    || rec.getState() == animlite.model.TaskRecord.State.FAILED) {
                    String key = rec.getTaskId() + ":" + rec.getState();
                    if (notifiedTerminal.add(key)) { // Set.add 返回 true = 第一次见到该终态，才提示（每 400ms 会重复扫到）
                        if (rec.getState() == animlite.model.TaskRecord.State.SUCCESS) {
                            showMessage("任务 " + rec.getTaskId() + " 完成 — 选中该任务行后双击可预览产物");
                            if (i < taskTable.getRowCount()) {
                                // 自动选中刚完成的行并滚动到可见：用户双击即可看产物
                                taskTable.setRowSelectionInterval(i, i);
                                taskTable.scrollRectToVisible(taskTable.getCellRect(i, 0, true));
                            }
                        } else {
                            // 失败消息压成单行、截 120 字：状态栏只有一行，长栈信息放不下
                            String msg = rec.getMessage() == null ? "" : rec.getMessage().replace('\n', ' ');
                            showMessage("任务 " + rec.getTaskId() + " 失败："
                                + (msg.length() > 120 ? msg.substring(0, 120) + "…" : msg));
                        }
                    }
                }
            }
            // ③ 常规状态文案：showMessage 的 5 秒保护期过了才写，避免操作反馈被立刻冲掉
            if (System.currentTimeMillis() >= statusMessageUntil) {
                String base = "后端 " + backend.name()
                    + " ｜ 进行中 " + queue.runningCount() + " 个 ｜ 已提交 " + snap.size()
                    + " 个 ｜ 本地模型 " + modelCatalog.count()
                    + " 个（" + (modelCatalog.isAvailable() ? "目录可用" : shorten(modelCatalog.getStatus())) + "）";
                // 离线提示放最前面：状态栏右侧会被窗口宽度裁掉，放末尾看不见
                statusLabel.setText(offlineMode ? "离线模式：工作流 / 底模不可用 ｜ " + base : base);
            }
        });
        timer.start(); // 启动后每 400ms 触发一次，直到窗口销毁；无需手动 stop（进程退出即止）
    }

    /** 路径里可能有 & / < 等字符，塞进 HTML tooltip 前先转义。 */
    private static String escapeHtml(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** 长路径截尾显示（菜单/状态栏宽度有限）：超 48 字保留末 46 字加省略号；空路径给配置指引。 */
    private static String shorten(String path) {
        if (path == null || path.isBlank()) {
            return "未配置（data/settings.json → comfyRoot）";
        }
        return path.length() > 48 ? "…" + path.substring(path.length() - 46) : path;
    }

    /**
     * 关窗收尾：先停掉模型目录的后台刷新线程，再走 JFrame 的销毁。
     * 「退出」菜单项 / 窗口关闭按钮触发；不停线程的话扫描定时器会拖着进程不放。
     */
    @Override
    public void dispose() {
        modelRefresh.close();
        super.dispose();
    }
}
