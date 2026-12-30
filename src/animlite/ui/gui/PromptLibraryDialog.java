package animlite.ui.gui;

import animlite.model.PromptCategory;
import animlite.model.PromptTerm;
import animlite.service.PromptLibraryException;
import animlite.service.PromptLibraryService;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;

/**
 * ═══ 模块 9 · 词库与润色 ═══
 *
 * 【一句话】本地提示词库的管理界面：四通道搜索（中文名/别名/tag/说明）+ 分类筛选 + 只看收藏，
 *           左表右详情，支持加入正面/负面、新增/编辑/删除/收藏/恢复备份——全部离线，改完即自动保存。
 * 【主流程位置】上游：MainFrame（模块 11）的「提示词库」菜单/按钮 new 本对话框，并传入两个回调
 *              （onAddPositive/onAddNegative 把 tag 追加进主窗口输入框）；
 *              下游：PromptLibraryService（data/prompt_library/library.json）承担查询与持久化，
 *              新增/编辑走内嵌 PromptTermEditor 表单。「加入」只改输入框文本，不提交出图。
 * 【课程知识点】JDialog 模态对话框、JTable + AbstractTableModel（MVC 数据模型）、
 *              DocumentListener 即时搜索、GridBagLayout 表单排版、Consumer 回调解耦界面与服务、
 *              内部类（表格模型/编辑表单/分类行）。
 * 【建议读法】构造器与 buildContent()（界面骨架）→ installListeners()（谁触发什么）
 *              → reload()（搜索/筛选主线）→ addSelected()/增删改收藏各动作
 *              → PromptTermEditor（表单怎么校验保存）。
 *
 * <p>本地提示词库（中文优先的“图书管理系统”）：搜索 / 分类 / 只看收藏 / 详情 /
 * 加入正面·负面 / 新增 / 编辑 / 删除 / 收藏 / 恢复备份。</p>
 *
 * <p>数据完全来自 PromptLibraryService（data/prompt_library/library.json），不联网；
 * 新增/修改/删除立刻由服务自动保存（.bak + .tmp + ATOMIC_MOVE）。
 * 界面里“加入正面/加入负面”只是把 tag 追加到主窗口的创作词输入框，不会提交出图。</p>
 */
public final class PromptLibraryDialog extends JDialog {

    private static final long serialVersionUID = 1L;

    // ── 依赖（构造时注入）──
    private final PromptLibraryService service;      // 词库服务：查询/增删改/收藏/备份全在它
    private final Consumer<String> onAddPositive;    // 「加入正面」回调：主窗口把 tag 追加进创作词框
    private final Consumer<String> onAddNegative;    // 「加入负面」回调：主窗口把 tag 追加进补充负面词框

    // ── 界面组件（字段级声明，buildContent 里组装）──
    private final JTextField searchField = new JTextField();                       // 搜索框：四通道模糊匹配
    private final JComboBox<PromptCategory> categoryBox = new JComboBox<>();       // 分类下拉（含「全部分类」）
    private final JCheckBox favoriteOnly = new JCheckBox("只看收藏");               // 收藏过滤开关
    private final PromptTableModel tableModel = new PromptTableModel();            // 左表数据模型（MVC 的 M）
    private final JTable table = new JTable(tableModel);                           // 词条列表
    private final JTextArea detailArea = new JTextArea(11, 34);                    // 右侧详情（只读）
    private final JLabel countLabel = new JLabel(" ");                             // 底部计数：总数/筛选数/文件路径
    private final JLabel statusLabel = new JLabel(" ");                            // 底部状态：操作结果/加载告警
    private final JButton addPositiveButton = new JButton("加入正面");
    private final JButton addNegativeButton = new JButton("加入负面");
    private final JButton editButton = new JButton("编辑…");
    private final JButton deleteButton = new JButton("删除");
    private final JButton favoriteButton = new JButton("收藏 / 取消收藏");
    private final JButton newButton = new JButton("新增词条…");
    private final JButton restoreButton = new JButton("恢复上次备份");
    private final JButton closeButton = new JButton("关闭");

    private final Map<String, String> categoryNames = new HashMap<>(); // 分类 id → 中文名（详情/表格显示用）
    private List<PromptTerm> rows = new ArrayList<>();                 // 当前筛选结果（表格行与它一一对应）

    /**
     * 建对话框。调用方：MainFrame 打开词库时 new 一次。
     * APPLICATION_MODAL 模态：打开期间主窗口不可操作，避免两边同时改词库。
     * 回调为 null 时给空实现（s -> {}），后续 accept 不用判空。
     */
    public PromptLibraryDialog(Window owner, PromptLibraryService service,
                               Consumer<String> onAddPositive, Consumer<String> onAddNegative) {
        super(owner, "本地提示词库（中文优先 · 离线可用）", ModalityType.APPLICATION_MODAL);
        this.service = service;
        this.onAddPositive = onAddPositive == null ? s -> { } : onAddPositive;
        this.onAddNegative = onAddNegative == null ? s -> { } : onAddNegative;

        setDefaultCloseOperation(DISPOSE_ON_CLOSE); // 关窗口只释放本对话框，不退整个程序
        setContentPane(buildContent());
        reload(null);                               // 首次装载：无筛选条件，列出全部词条
        pack();
        setMinimumSize(new Dimension(1040, 640));   // 保底尺寸：左表右详情不被挤没
        setLocationRelativeTo(owner);               // 居中于主窗口
    }

    /**
     * 组装整个界面：上（搜索+筛选）/ 中（左表右详情分割面板）/ 下（全局按钮+计数状态）。
     * 只被构造器调用；最后 installListeners() 挂事件。
     */
    private JPanel buildContent() {
        JPanel root = new JPanel(new BorderLayout(8, 8));
        root.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));

        // ── 顶部：搜索框（中）+ 分类/收藏筛选（右）──
        JPanel top = new JPanel(new BorderLayout(8, 8));
        JPanel searchPanel = new JPanel(new BorderLayout(6, 0));
        searchPanel.add(new JLabel("搜索"), BorderLayout.WEST);
        searchField.setToolTipText("中文名 / 别名 / tag / 说明，忽略大小写"); // 四通道搜索的提示
        searchPanel.add(searchField, BorderLayout.CENTER);
        top.add(searchPanel, BorderLayout.CENTER);

        JPanel filters = new JPanel();
        filters.add(new JLabel("分类"));
        categoryBox.addItem(new PromptCategory("all", "全部分类", -1)); // 哨兵项：id=all 表示不过滤分类
        for (PromptCategory category : service.categories()) {
            categoryBox.addItem(category);
            categoryNames.put(category.getId(), category.getName()); // 顺手建 id→中文名映射
        }
        filters.add(categoryBox);
        filters.add(favoriteOnly);
        top.add(filters, BorderLayout.EAST);
        root.add(top, BorderLayout.NORTH);

        // ── 中部左：词条表格（单选模式，列宽按内容预设）──
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION); // 所有动作都只针对一条选中词
        table.setRowHeight(23);
        table.getColumnModel().getColumn(0).setPreferredWidth(155); // 中文名
        table.getColumnModel().getColumn(1).setPreferredWidth(180); // tag
        table.getColumnModel().getColumn(2).setPreferredWidth(60);  // 分类
        table.getColumnModel().getColumn(3).setPreferredWidth(40);  // 收藏星标
        JScrollPane tableScroll = new JScrollPane(table);
        tableScroll.setBorder(BorderFactory.createTitledBorder("词条列表（中文名 / tag / 分类 / 收藏）"));

        // ── 中部右：详情区（只读、按词换行）+ 针对选中词的动作按钮 ──
        JPanel right = new JPanel(new BorderLayout(4, 4));
        detailArea.setEditable(false);
        detailArea.setLineWrap(true);
        detailArea.setWrapStyleWord(true); // 按整词换行，不把英文标签拦腰截断
        JScrollPane detailScroll = new JScrollPane(detailArea);
        detailScroll.setBorder(BorderFactory.createTitledBorder("词条详情（中文说明）"));
        right.add(detailScroll, BorderLayout.CENTER);

        // GridBagLayout 排 2 列 3 行动作按钮：加入正面/负面、编辑/删除、收藏
        JPanel actionPanel = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(2, 2, 2, 2);
        c.fill = GridBagConstraints.HORIZONTAL;
        c.gridx = 0;
        c.gridy = 0;
        c.weightx = 1;
        actionPanel.add(addPositiveButton, c);
        c.gridx = 1;
        actionPanel.add(addNegativeButton, c);
        c.gridx = 0;
        c.gridy = 1;
        actionPanel.add(editButton, c);
        c.gridx = 1;
        actionPanel.add(deleteButton, c);
        c.gridx = 0;
        c.gridy = 2;
        actionPanel.add(favoriteButton, c);
        right.add(actionPanel, BorderLayout.SOUTH);

        // 左右分割面板：可拖动，初始左占约 62%
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, tableScroll, right);
        split.setResizeWeight(0.62);
        split.setDividerLocation(630);
        root.add(split, BorderLayout.CENTER);

        // ── 底部：全局操作按钮（左）+ 计数/状态两行标签（中）──
        JPanel bottom = new JPanel(new BorderLayout(8, 0));
        JPanel bottomButtons = new JPanel();
        bottomButtons.add(newButton);
        bottomButtons.add(restoreButton);
        bottomButtons.add(closeButton);
        bottom.add(bottomButtons, BorderLayout.WEST);
        JPanel labels = new JPanel(new BorderLayout());
        countLabel.setForeground(new Color(0x333333));
        labels.add(countLabel, BorderLayout.NORTH);
        labels.add(statusLabel, BorderLayout.SOUTH);
        bottom.add(labels, BorderLayout.CENTER);
        root.add(bottom, BorderLayout.SOUTH);

        installListeners();
        return root;
    }

    /**
     * 集中挂所有事件监听：搜索/筛选变化 → reload；表格选中 → 刷详情；各按钮 → 对应动作方法。
     * 全部运行在 EDT（Swing 事件线程），词库是本地内存+小文件操作，无需后台线程。
     */
    private void installListeners() {
        // DocumentListener 三个回调都要覆盖：插入/删除/属性变化都触发即时搜索（边打字边筛）
        DocumentListener dl = new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                reload(null);
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                reload(null);
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                reload(null);
            }
        };
        searchField.getDocument().addDocumentListener(dl);
        categoryBox.addActionListener(e -> reload(null));
        favoriteOnly.addActionListener(e -> reload(null));
        table.getSelectionModel().addListSelectionListener(e -> {
            // getValueIsAdjusting：拖动连续选择时中间态不刷详情，松手定下来才刷一次
            if (!e.getValueIsAdjusting()) {
                updateDetail();
            }
        });

        addPositiveButton.addActionListener(e -> addSelected(true));
        addNegativeButton.addActionListener(e -> addSelected(false));
        editButton.addActionListener(e -> editSelected());
        deleteButton.addActionListener(e -> deleteSelected());
        favoriteButton.addActionListener(e -> toggleFavoriteSelected());
        newButton.addActionListener(e -> addTerm());
        restoreButton.addActionListener(e -> restoreBackup());
        closeButton.addActionListener(e -> dispose());
    }

    /** 按当前搜索词 / 分类 / 只看收藏重新查询；尽量保持 keepTag 那一行被选中。 */
    private void reload(String keepTag) {
        // keepTag 未指定时记住当前选中词：刷新后尽量还原选中，避免用户每次打字都丢焦点行
        if (keepTag == null) {
            keepTag = selectedTag();
        }
        // ── 组装三个筛选条件交给服务（四通道关键词匹配在服务里做）──
        String keyword = searchField.getText();
        PromptCategory cat = (PromptCategory) categoryBox.getSelectedItem();
        String categoryId = (cat == null || "all".equals(cat.getId())) ? null : cat.getId(); // all → 不过滤
        rows = new ArrayList<>(service.search(keyword, categoryId, favoriteOnly.isSelected()));
        tableModel.setRows(rows); // 通知表格整体重绘（fireTableDataChanged）

        // ── 底部计数与状态：总数/筛选数/文件路径；加载有告警就显示告警 ──
        countLabel.setText("共 " + service.count() + " 条  ·  当前筛选 " + rows.size() + " 条  ·  "
            + service.getLibraryFile());
        if (service.getLoadMessage() != null && !service.getLoadMessage().isBlank()) {
            statusLabel.setText(service.getLoadMessage());
        } else {
            statusLabel.setText("本地保存：自动备份 library.json.bak");
        }

        // ── 空结果：给引导文案、禁用动作按钮，直接返回 ──
        if (rows.isEmpty()) {
            detailArea.setText("没有匹配的词条。可以换个关键词，或点「新增词条…」。");
            updateButtons(null);
            return;
        }
        // ── 还原选中：优先找 keepTag 那行（忽略大小写），找到就选中并滚动到可见 ──
        boolean selected = false;
        if (keepTag != null) {
            for (int i = 0; i < rows.size(); i++) {
                if (rows.get(i).getTag().equalsIgnoreCase(keepTag)) {
                    table.setRowSelectionInterval(i, i);
                    table.scrollRectToVisible(table.getCellRect(i, 0, true));
                    selected = true;
                    break;
                }
            }
        }
        if (!selected) {
            table.setRowSelectionInterval(0, 0); // 找不到原选中行就退回首行，保证详情区总有内容
        }
        updateDetail();
    }

    /** 当前选中行的 tag；无选中或越界返回 null（reload 记选中用）。 */
    private String selectedTag() {
        int row = table.getSelectedRow();
        if (row < 0 || row >= rows.size()) {
            return null;
        }
        return rows.get(row).getTag();
    }

    /** 当前选中的词条对象；无选中或越界返回 null（各动作方法的统一入口检查）。 */
    private PromptTerm selectedTerm() {
        int row = table.getSelectedRow();
        if (row < 0 || row >= rows.size()) {
            return null;
        }
        return rows.get(row);
    }

    /** 按有无选中词统一启停五个动作按钮；收藏按钮文案随当前收藏状态切换（★/☆）。 */
    private void updateButtons(PromptTerm term) {
        boolean has = term != null;
        addPositiveButton.setEnabled(has);
        addNegativeButton.setEnabled(has);
        editButton.setEnabled(has);
        deleteButton.setEnabled(has);
        favoriteButton.setEnabled(has);
        favoriteButton.setText(has && term.isFavorite() ? "★ 取消收藏" : "☆ 收藏");
    }

    /** 刷新右侧详情区：拼中文名/tag/分类/别名/来源/收藏/说明/示例；无选中给引导文案。 */
    private void updateDetail() {
        PromptTerm term = selectedTerm();
        updateButtons(term);
        if (term == null) {
            detailArea.setText("选择左边一条词条查看详情。");
            detailArea.setCaretPosition(0);
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("中文名：").append(term.getZh().isBlank() ? term.getTag() : term.getZh()).append('\n'); // 没中文名就显示 tag
        sb.append("tag：").append(term.getTag()).append('\n');
        sb.append("分类：").append(categoryNames.getOrDefault(term.getCategory(), term.getCategory())).append('\n'); // 未知分类退回 id
        sb.append("别名：").append(term.getAliases().isEmpty() ? "（无）" : String.join(" / ", term.getAliases())).append('\n');
        sb.append("来源：").append(term.getSource()).append("　收藏：").append(term.isFavorite() ? "是" : "否").append("\n\n");
        sb.append("说明：").append(term.getDescription().isBlank() ? "（暂无中文说明，可点「编辑」补充）" : term.getDescription()).append('\n');
        if (!term.getExample().isBlank()) {
            sb.append('\n').append("示例：").append(term.getExample()).append('\n');
        }
        detailArea.setText(sb.toString());
        detailArea.setCaretPosition(0); // 滚回顶部：换词条后从头看
    }

    /**
     * 「加入正面 / 加入负面」：把选中词的 tag 交给主窗口的回调，只追加到「创作词 / 补充负面词」
     * 输入框，不提交任务，也不改角色身份。
     */
    private void addSelected(boolean positive) {
        PromptTerm term = selectedTerm();
        if (term == null) {
            return;
        }
        if (positive) {
            onAddPositive.accept(term.getTag()); // 回调进 MainFrame：追加文本，出图与否由用户另行决定
            statusLabel.setText("已加入「创作词」：" + term.getTag() + "（未提交出图）");
        } else {
            onAddNegative.accept(term.getTag());
            statusLabel.setText("已加入「补充负面词」：" + term.getTag() + "（未提交出图）");
        }
    }

    /** 打开词条编辑对话框（新增），成功后重新查询并选中新词。 */
    private void addTerm() {
        PromptTerm saved = PromptTermEditor.open(this, service, null); // original=null 表示新增模式
        if (saved != null) {
            reload(saved.getTag()); // 刷新后定位到新词，用户立刻看到成果
            statusLabel.setText("已新增并保存：" + saved.getTag());
        }
    }

    /** 编辑选中的词条；PromptTermEditor 负责表单校验，保存由 PromptLibraryService 完成。 */
    private void editSelected() {
        PromptTerm term = selectedTerm();
        if (term == null) {
            return;
        }
        PromptTerm saved = PromptTermEditor.open(this, service, term);
        if (saved != null) {
            reload(saved.getTag());
            statusLabel.setText("已保存修改：" + saved.getTag());
        }
    }

    /** 删除前确认（服务会自动备份，可撤销）；只删词库记录，不改已经写进输入框的文本。 */
    private void deleteSelected() {
        PromptTerm term = selectedTerm();
        if (term == null) {
            return;
        }
        // 破坏性操作先弹确认框，文案讲清「删的是什么、不删的是什么、可恢复」
        int answer = JOptionPane.showConfirmDialog(this,
            "删除词库条目「" + (term.getZh().isBlank() ? term.getTag() : term.getZh()) + " (" + term.getTag() + ")」？\n"
                + "只删除词库记录，不改已经写进输入框/任务的提示词文本；删除前会自动备份，可恢复。",
            "确认删除", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
        if (answer != JOptionPane.YES_OPTION) {
            return;
        }
        try {
            service.delete(term.getTag());
            reload(null);
            statusLabel.setText("已删除：" + term.getTag());
        } catch (PromptLibraryException e) {
            showError(e.getMessage()); // 服务层中文异常直接弹窗，不崩界面
        }
    }

    /** 收藏/取消收藏选中词：服务翻转标记并落盘，刷新后保持该行选中；文案按翻转前状态描述。 */
    private void toggleFavoriteSelected() {
        PromptTerm term = selectedTerm();
        if (term == null) {
            return;
        }
        try {
            service.toggleFavorite(term.getTag());
            reload(term.getTag());
            // term 是翻转前的旧对象：isFavorite()=true 说明刚才是收藏、现在取消了
            statusLabel.setText((term.isFavorite() ? "已取消收藏：" : "已收藏：") + term.getTag());
        } catch (PromptLibraryException e) {
            showError(e.getMessage());
        }
    }

    /** 用 library.json.bak 覆盖当前词库（服务里会再做一次校验 / 写盘）。 */
    private void restoreBackup() {
        // 恢复会丢当前未备份改动：先确认再动手
        int answer = JOptionPane.showConfirmDialog(this,
            "用上一次保存前的备份 library.json.bak 覆盖当前词库？当前未备份的改动会丢失。",
            "恢复上次备份", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
        if (answer != JOptionPane.YES_OPTION) {
            return;
        }
        try {
            service.restoreBackup();
            reload(null);
            statusLabel.setText("已从备份恢复。");
        } catch (PromptLibraryException e) {
            showError(e.getMessage());
        }
    }

    /** 统一的错误弹窗（服务层 PromptLibraryException 的中文消息直接展示）。 */
    private void showError(String message) {
        JOptionPane.showMessageDialog(this, message, "提示词库", JOptionPane.ERROR_MESSAGE);
    }

    /** 左表的数据模型。 */
    private final class PromptTableModel extends AbstractTableModel {
        private final String[] columns = {"中文名", "tag", "分类", "收藏"};
        private List<PromptTerm> data = List.of(); // 初始空表；reload 时被整体替换

        /** 整体换数据并通知表格重绘（行数/内容都可能变，用 fireTableDataChanged 最省心）。 */
        void setRows(List<PromptTerm> newRows) {
            this.data = newRows == null ? List.of() : newRows;
            fireTableDataChanged();
        }

        @Override
        public int getRowCount() {
            return data.size();
        }

        @Override
        public int getColumnCount() {
            return columns.length;
        }

        @Override
        public String getColumnName(int column) {
            return columns[column];
        }

        /** 单元格取值：中文名缺省显示 tag；分类显示中文名；收藏列用 ★ 标记。 */
        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            PromptTerm term = data.get(rowIndex);
            switch (columnIndex) {
                case 0:
                    return term.getZh().isBlank() ? term.getTag() : term.getZh();
                case 1:
                    return term.getTag();
                case 2:
                    return categoryNames.getOrDefault(term.getCategory(), term.getCategory());
                default:
                    return term.isFavorite() ? "★" : "";
            }
        }
    }

    /**
     * 新增 / 编辑词条的小表单。保存失败（重复 tag、字段不合法、空字段）留在表单里并显示中文原因；
     * 保存成功返回写入后的 PromptTerm。
     */
    private static final class PromptTermEditor extends JDialog {
        private static final long serialVersionUID = 1L;

        private final PromptLibraryService service;
        private final PromptTerm original;   // null = 新增模式；非 null = 编辑模式（tag 主键以它为准）
        private final JTextField tagField = new JTextField(24);
        private final JTextField zhField = new JTextField(24);
        private final JTextField aliasesField = new JTextField(24);
        private final JComboBox<PromptCategory> categoryBox = new JComboBox<>();
        private final JTextArea descriptionArea = new JTextArea(3, 24);
        private final JTextField exampleField = new JTextField(24);
        private final JCheckBox favoriteBox = new JCheckBox("收藏");
        private final JLabel statusLabel = new JLabel(" ");
        private PromptTerm result;           // 保存成功的产物；open() 把它带回给调用方（取消则为 null）

        /** 私有构造：只经 open() 创建。编辑模式下把原词条各字段回填进表单。 */
        private PromptTermEditor(Window owner, PromptLibraryService service, PromptTerm original) {
            super(owner, original == null ? "新增词条" : "编辑词条", ModalityType.APPLICATION_MODAL);
            this.service = service;
            this.original = original;
            setDefaultCloseOperation(DISPOSE_ON_CLOSE);
            setContentPane(buildContent());
            if (original != null) {
                // ── 编辑模式：逐字段回填 ──
                tagField.setText(original.getTag());
                zhField.setText(original.getZh());
                aliasesField.setText(String.join(", ", original.getAliases()));
                descriptionArea.setText(original.getDescription());
                exampleField.setText(original.getExample());
                favoriteBox.setSelected(original.isFavorite());
                // 分类下拉按 id 匹配选中（下拉项是对象，不能直接 setSelectedItem 字符串）
                for (int i = 0; i < categoryBox.getItemCount(); i++) {
                    if (categoryBox.getItemAt(i).getId().equals(original.getCategory())) {
                        categoryBox.setSelectedIndex(i);
                        break;
                    }
                }
            }
            pack();
            setLocationRelativeTo(owner);
            tagField.requestFocusInWindow(); // 焦点落在主键输入框，新增时直接开打
        }

        /**
         * 静态入口：建表单 → setVisible(true) 阻塞（模态）→ 用户保存/取消后返回 result。
         * 调用方：外层 addTerm()/editSelected()。返回 null 表示用户取消或没保存成功。
         */
        static PromptTerm open(Window owner, PromptLibraryService service, PromptTerm original) {
            PromptTermEditor editor = new PromptTermEditor(owner, service, original);
            editor.setVisible(true); // 模态对话框：这行会阻塞到对话框关闭
            return editor.result;
        }

        /** 组装表单：顶部规则说明 / 中部 GridBag 字段区 / 底部保存取消 + 错误状态行。 */
        private JPanel buildContent() {
            JPanel root = new JPanel(new BorderLayout(8, 8));
            root.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));

            // HTML 标签让 JLabel 支持换行与加粗：讲清 tag 主键规则与 source 语义
            JLabel intro = new JLabel("<html>tag 是主键（英文小写下划线，如 purple_hair）。"
                + "<br>新增词条 source=user；编辑内置词不改 source。保存后自动写 library.json。</html>");
            root.add(intro, BorderLayout.NORTH);

            JPanel form = new JPanel(new GridBagLayout());
            GridBagConstraints c = new GridBagConstraints();
            c.insets = new Insets(3, 4, 3, 4);
            c.anchor = GridBagConstraints.WEST;
            c.gridx = 0;
            c.gridy = 0;
            c.fill = GridBagConstraints.HORIZONTAL;

            addRow(form, "tag *", tagField, 0);
            addRow(form, "中文名", zhField, 1);

            // 分类下拉 + 收藏勾选合成一行（CategoryPanel），跨两列
            for (PromptCategory category : service.categories()) {
                categoryBox.addItem(category);
            }
            CategoryPanel pair = new CategoryPanel(categoryBox, favoriteBox);
            GridBagConstraints cp = new GridBagConstraints();
            cp.insets = new Insets(3, 4, 3, 4);
            cp.anchor = GridBagConstraints.WEST;
            cp.gridx = 0;
            cp.gridy = 2;
            cp.gridwidth = 2;
            cp.fill = GridBagConstraints.HORIZONTAL;
            form.add(pair, cp);

            addRow(form, "别名（逗号分隔）", aliasesField, 3);
            addRow(form, "示例（英文/中英）", exampleField, 4);

            // 说明是多行文本域：带滚动 pane，BOTH 填充让它随窗口伸缩
            JScrollPane descScroll = new JScrollPane(descriptionArea);
            descriptionArea.setLineWrap(true);
            descriptionArea.setWrapStyleWord(true);
            descScroll.setBorder(javax.swing.BorderFactory.createTitledBorder("说明（中文）"));
            GridBagConstraints dc = new GridBagConstraints();
            dc.insets = new Insets(3, 4, 3, 4);
            dc.gridx = 0;
            dc.gridy = 5;
            dc.gridwidth = 2;
            dc.weightx = 1;
            dc.fill = GridBagConstraints.BOTH;
            form.add(descScroll, dc);

            root.add(form, BorderLayout.CENTER);

            JPanel bottom = new JPanel(new BorderLayout(8, 0));
            JButton save = new JButton("保存");
            JButton cancel = new JButton("取消");
            JPanel buttons = new JPanel();
            buttons.add(save);
            buttons.add(cancel);
            bottom.add(buttons, BorderLayout.EAST);
            bottom.add(statusLabel, BorderLayout.CENTER);
            root.add(bottom, BorderLayout.SOUTH);

            save.addActionListener(e -> save());
            cancel.addActionListener(e -> dispose()); // 取消：直接关，result 保持 null
            return root;
        }

        /** GridBag 表单的一行：左标签（第 0 列）+ 右输入框（第 1 列，横向拉伸）。 */
        private static void addRow(JPanel form, String label, JTextField field, int y) {
            GridBagConstraints lc = new GridBagConstraints();
            lc.insets = new Insets(3, 4, 3, 4);
            lc.anchor = GridBagConstraints.WEST;
            lc.gridx = 0;
            lc.gridy = y;
            form.add(new JLabel(label), lc);
            GridBagConstraints fc = new GridBagConstraints();
            fc.insets = new Insets(3, 4, 3, 4);
            fc.gridx = 1;
            fc.gridy = y;
            fc.weightx = 1;
            fc.fill = GridBagConstraints.HORIZONTAL;
            form.add(field, fc);
        }

        /**
         * 保存：收集表单 → 组 PromptTerm → 交服务 add/update（校验与落盘都在服务里）。
         * 成功关窗并把结果存进 result；失败红字提示 + 弹窗，留在表单让用户改。
         */
        private void save() {
            PromptCategory category = (PromptCategory) categoryBox.getSelectedItem();
            // 别名拆逗号：中英文逗号都认（[,，]），去空白、跳过空段
            List<String> aliases = new ArrayList<>();
            String rawAliases = aliasesField.getText();
            if (rawAliases != null) {
                for (String part : rawAliases.split("[,，]")) {
                    String alias = part.trim();
                    if (!alias.isEmpty()) {
                        aliases.add(alias);
                    }
                }
            }
            PromptTerm term = new PromptTerm(tagField.getText(), zhField.getText(), aliases,
                category == null ? "" : category.getId(), descriptionArea.getText(), exampleField.getText(),
                favoriteBox.isSelected());
            try {
                if (original == null) {
                    result = service.add(term);                          // 新增：tag 重复等由服务拒绝
                } else {
                    result = service.update(original.getTag(), term);    // 编辑：以原 tag 定位记录
                }
                dispose(); // 只有保存成功才关窗
            } catch (PromptLibraryException e) {
                statusLabel.setForeground(new Color(0xB00020)); // 红字错误
                statusLabel.setText(e.getMessage());
                JOptionPane.showMessageDialog(this, e.getMessage(), "保存失败", JOptionPane.ERROR_MESSAGE);
            }
        }
    }

    /** 分类下拉 + 收藏勾选的一行。 */
    private static final class CategoryPanel extends JPanel {
        private static final long serialVersionUID = 1L;

        /** 纯布局容器：FlowLayout 左对齐把「分类 *」标签、下拉、收藏勾选排成一行。 */
        CategoryPanel(JComboBox<PromptCategory> categoryBox, JCheckBox favoriteBox) {
            super(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 4, 0));
            add(new JLabel("分类 *"));
            add(categoryBox);
            add(favoriteBox);
        }
    }
}