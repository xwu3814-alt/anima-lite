package animlite.ui.gui;

import animlite.model.CharacterCard;
import animlite.model.CharacterDraft;
import animlite.service.CharacterRepository;
import animlite.service.CharacterTagValidator;
import animlite.service.LocalCharacterCollector;
import animlite.service.LocalCharacterStore;
import animlite.service.PromptLibraryService;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;

/**
 * ═══ 模块 8 · 新增角色 ═══
 *
 * 【一句话】新增角色的对话框界面：自动采集与手动新增两种模式共用同一张表单、
 *           同一个 CharacterDraft、同一套 CharacterTagValidator 检查，最后交
 *           LocalCharacterStore 写盘——「两条路、一个标准」在本类汇合。
 * 【主流程位置】上游：MainFrame（模块 11）菜单「数据 → 采集新角色」（manual=false）
 *              /「数据 → 手动新增」（manual=true）打开本对话框；
 *              下游：保存成功后 getSavedId() 非空，MainFrame 据此重载角色库并选中新卡。
 *              网络采集在后台线程跑，结果经 SwingUtilities.invokeLater 回 EDT 更新界面。
 * 【课程知识点】Swing 模态对话框、GridBagLayout 表单布局、Swing 单线程规则
 *              （后台线程干活 + invokeLater 回 EDT）、busy 标志防重复提交、错误分级确认流。
 * 【建议读法】构造器与 buildContent()（两种模式的界面差异）→ autoCollect()
 *              （后台线程 + invokeLater 的标准写法，重点）→ saveDraft()（检查→确认→覆盖→写盘主线）
 *              → currentDraft() / normalizedDraft()（草稿从表单来、规范化后回表单）。
 *
 * <p>采集新角色（Java 本地轻量版）。</p>
 *
 * <p>流程：角色名 → Danbooru tags / posts / wiki → （可选 LLM）整理成草稿
 * → 用户在表单里核对/修改 → 保存到 data/cards/local_*.json。</p>
 *
 * <p>全部在 Java 内完成；网络请求在后台线程里做，结果通过 invokeLater 回到 EDT。</p>
 *
 * <p>两种模式共用这个类：
 *   - manual=false（默认）：上面有查询行，可「自动采集」或按手填的 Danbooru 标签整理；
 *   - manual=true：隐藏查询行，直接显示空白表单（不联网，不需要 key）。
 * 两种模式保存前都走 CharacterTagValidator，成功后把 local ID 放在 savedId（调用方据此重载）。</p>
 */
public final class LocalCollectDialog extends JDialog {

    private static final long serialVersionUID = 1L; // Swing 组件可序列化，显式版本号避免编译器警告

    // ── 依赖（构造时注入，之后不变）──
    private final Path root;                        // 项目根目录（保存时传给 LocalCharacterStore）
    private final CharacterRepository cards;        // 角色仓库：保存前查同 ID 旧卡用
    private final LocalCharacterCollector collector; // 采集器：自动模式发网络请求
    private final PromptLibraryService promptLibrary; // 本地提示词库：检查时给中文建议/分类
    private final boolean manual;                   // true = 手动新增模式（隐藏查询行，不联网）

    // ── 查询行控件（仅自动模式显示）──
    private final JTextField nameField = new JTextField(16);   // 角色名（搜索词）
    private final JTextField workField = new JTextField(16);   // 作品名（排序加权，可空）
    private final JComboBox<String> tagBox = new JComboBox<>(); // 候选下拉框，可编辑（也当手填输入框）

    // ── 草稿表单控件（两种模式共用）──
    private final JTextField displayNameField = new JTextField(26);
    private final JTextField nameEnField = new JTextField(26);
    private final JTextField workNameField = new JTextField(26);
    private final JTextField triggerField = new JTextField(26);
    private final JTextField subjectField = new JTextField(26);
    private final JTextArea appearanceArea = new JTextArea(3, 28); // 标签多，用可换行文本域
    private final JTextArea clothingArea = new JTextArea(3, 28);
    private final JTextField negativeField = new JTextField(26);

    // ── 状态区与按钮 ──
    private final JTextArea statusArea = new JTextArea(3, 44);     // 只读状态栏：进度/错误/检查结果首行
    private final JButton collectButton = new JButton("自动采集");
    private final JButton refineButton = new JButton("按所选标签整理");
    private final JButton checkButton = new JButton("检查标签");
    private final JButton saveButton = new JButton("保存到本地角色库");
    private final JButton closeButton = new JButton("关闭");

    private boolean busy;             // 后台采集中标志：true 时全部按钮禁用，防重复提交（只在 EDT 读写）
    private String savedId;           // 保存成功后的本地角色 ID；取消/关闭时为 null
    private String currentNotes = ""; // 采集带来的说明文字：表单里没有对应字段，暂存在这里随草稿传递

    /** 便捷构造：默认自动采集模式（manual=false），MainFrame「采集新角色」菜单用。 */
    public LocalCollectDialog(Window owner, Path root, CharacterRepository cards,
                              PromptLibraryService promptLibrary) {
        this(owner, root, cards, promptLibrary, false);
    }

    /**
     * 完整构造：搭界面、挂监听、按模式给初始状态提示。
     * 调用方：MainFrame 的两个菜单项（各自传 manual）。
     *
     * @param manual true 时直接显示空白表单：不查 Danbooru，手动填写后保存。
     *               保存前仍走和自动采集相同的标签检查（CharacterTagValidator）。
     */
    public LocalCollectDialog(Window owner, Path root, CharacterRepository cards,
                              PromptLibraryService promptLibrary, boolean manual) {
        // APPLICATION_MODAL：模态对话框，挡住主窗口直到关闭——保存/取消的结果不会被并发操作干扰
        super(owner, manual ? "手动新增角色（写入本地角色库）" : "采集新角色（本地轻量采集）",
            ModalityType.APPLICATION_MODAL);
        this.root = root;
        this.cards = cards;
        this.promptLibrary = promptLibrary;
        this.manual = manual;
        this.collector = new LocalCharacterCollector(root); // 读 settings.json 的 llm 配置
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);         // 关窗只销毁对话框，不退出程序

        setContentPane(buildContent(manual));
        // 五个按钮各挂一个动作监听（lambda 即 ActionListener，事件在 EDT 上触发）
        collectButton.addActionListener(e -> autoCollect());
        refineButton.addActionListener(e -> refineFromTagBox());
        checkButton.addActionListener(e -> checkTags());
        saveButton.addActionListener(e -> saveDraft());
        closeButton.addActionListener(e -> dispose());

        // 初始状态提示按模式区分：手动强调「同一标准检查」，自动报告采集来源与 LLM 配置
        if (manual) {
            setStatus("手动新增：直接填下面的字段。至少填「显示名称」和「触发词 / 英文名」，再点「保存到本地角色库」。"
                + "\n保存前会按与自动采集相同的标准检查标签；不需要联网。");
        } else {
            setStatus("就绪：填角色名后点「自动采集」。也可以在标签框里直接填 Danbooru 标签再点「按所选标签整理」。"
                + "\n采集来源：danbooru.donmai.us（需要联网）；LLM：" + collector.configSummary());
        }
        pack(); // 按组件首选尺寸收紧窗口
        setMinimumSize(new Dimension(760, getHeight())); // 宽度下限：表单四列不被挤瘪
        setLocationRelativeTo(owner);                    // 居中于主窗口
    }

    /** 保存成功后为本地角色 ID；取消/关闭时为 null。MainFrame 据此决定要不要重载角色库。 */
    public String getSavedId() {
        return savedId;
    }

    /**
     * 搭整个内容面板：北=说明+配置行，中=GridBag 表单，南=状态区+按钮排。
     * 只被构造器调用；manual 决定是否加查询行（角色名/作品/标签框/两个采集按钮）。
     */
    private JPanel buildContent(boolean manual) {
        JPanel rootPanel = new JPanel(new BorderLayout(8, 8));
        rootPanel.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));

        // ── 顶部：HTML 富文本说明（JLabel 支持 <html>）+ 灰色配置行 ──
        JPanel top = new JPanel(new BorderLayout(0, 4));
        JLabel intro = new JLabel(manual
            ? "<html>不采集也能入库：直接填下面的字段，填写后点「保存到本地角色库」。"
                + "<br>保存位置：<code>data/cards/local_*.json</code>，会立刻出现在角色库里；"
                + "<b>保存前按与自动采集相同的标准检查标签</b>（格式、词表、外观/服装归类）。</html>"
            : "<html>输入角色名（英文更容易命中）→ 查 Danbooru 的用户标签、帖子高频词和 Wiki 摘要"
                + " → 整理成下面的草稿 → 核对后保存。<br>保存位置：<code>data/cards/local_*.json</code>，"
                + "会立刻出现在角色库里。</html>");
        top.add(intro, BorderLayout.NORTH);
        JLabel config = new JLabel(manual
            ? "本地提示词库：" + (promptLibrary == null ? "未加载" : promptLibrary.count() + " 条")
                + "（用于中文名 / 别名的标签建议）"
            : "LLM 配置：" + collector.configSummary());
        config.setForeground(new Color(0x555555));
        top.add(config, BorderLayout.SOUTH);
        rootPanel.add(top, BorderLayout.NORTH);

        // 标签框可编辑：既能从候选里选，也能直接手填 Danbooru 标签（refine 路径）
        tagBox.setEditable(true);
        tagBox.setPrototypeDisplayValue("fern_(sousou_no_frieren)"); // 用示例串定宽度，避免下拉框忽宽忽窄
        tagBox.setToolTipText("可从候选里选，也可以直接填 Danbooru 角色标签（如 fern_(sousou_no_frieren)）");

        // 标签文本域：自动换行（按词断行）；状态区只读、透明底、小字号，视觉上像状态栏不像输入框
        for (JTextArea area : new JTextArea[]{appearanceArea, clothingArea}) {
            area.setLineWrap(true);
            area.setWrapStyleWord(true);
        }
        statusArea.setEditable(false);
        statusArea.setLineWrap(true);
        statusArea.setWrapStyleWord(true);
        statusArea.setOpaque(false);
        statusArea.setBorder(BorderFactory.createEmptyBorder(4, 2, 0, 2));
        statusArea.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));

        // ── 中部：GridBagLayout 表单（4 列：标签/输入/标签/输入，y 逐行递增）──
        JPanel form = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(4, 4, 4, 4);          // 单元格四周留白
        c.fill = GridBagConstraints.HORIZONTAL;      // 输入框横向撑满
        c.anchor = GridBagConstraints.WEST;
        int y = 0;

        if (!manual) {
            // 查询行第 1 行：角色名 + 作品（weightx=1 的列吃掉多余宽度）
            c.gridy = y;
            c.gridx = 0;
            c.weightx = 0;
            form.add(new JLabel("角色名"), c);
            c.gridx = 1;
            c.weightx = 1;
            form.add(nameField, c);
            c.gridx = 2;
            c.weightx = 0;
            form.add(new JLabel("作品（可空）"), c);
            c.gridx = 3;
            c.weightx = 1;
            form.add(workField, c);

            // 查询行第 2 行：标签框 + 两个采集按钮（按钮组横跨右侧两列）
            y++;
            c.gridy = y;
            c.gridx = 0;
            c.weightx = 0;
            form.add(new JLabel("Danbooru 标签"), c);
            c.gridx = 1;
            c.weightx = 1;
            c.gridwidth = 1;
            form.add(tagBox, c);
            c.gridx = 2;
            c.gridwidth = 1;
            JPanel findButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
            findButtons.add(collectButton);
            findButtons.add(refineButton);
            c.gridwidth = 2; // 跨第 2、3 列
            form.add(findButtons, c);
            c.gridwidth = 1; // 用完复位，免得影响后续行
        }

        // 草稿字段（两种模式相同）：单行用 addField，多行标签用 addArea
        addField(form, c, ++y, "显示名称", displayNameField);
        addField(form, c, ++y, "英文名", nameEnField);
        addField(form, c, ++y, "作品名", workNameField);
        addField(form, c, ++y, "触发词（英文）", triggerField);
        addField(form, c, ++y, "主体标签", subjectField);
        addArea(form, c, ++y, "外观标签", appearanceArea);
        addArea(form, c, ++y, "服装标签", clothingArea);
        addField(form, c, ++y, "负面词（可空）", negativeField);

        // 表单尾行：写法提示（横跨全部 4 列）
        JLabel hint = new JLabel("提示：标签用英文逗号分隔；建议使用 Danbooru 标签写法（小写、下划线）。"
            + "直接改下面的字段后再保存也可以。");
        hint.setForeground(new Color(0x666666));
        c.gridy = ++y;
        c.gridx = 0;
        c.gridwidth = 4;
        c.weightx = 1;
        form.add(hint, c);

        rootPanel.add(form, BorderLayout.CENTER);

        // ── 底部：状态区在上、按钮排在下（右对齐）──
        JPanel south = new JPanel(new BorderLayout(6, 6));
        south.add(statusArea, BorderLayout.CENTER);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        buttons.add(checkButton);
        buttons.add(saveButton);
        buttons.add(closeButton);
        south.add(buttons, BorderLayout.SOUTH);
        rootPanel.add(south, BorderLayout.SOUTH);
        return rootPanel;
    }

    /** 表单小工具：加一行「左标签 + 横跨 3 列的单行输入框」；用完把 gridwidth 复位。 */
    private static void addField(JPanel form, GridBagConstraints c, int y, String label, JTextField field) {
        c.gridy = y;
        c.gridx = 0;
        c.gridwidth = 1;
        c.weightx = 0;
        form.add(new JLabel(label), c);
        c.gridx = 1;
        c.gridwidth = 3;
        c.weightx = 1;
        form.add(field, c);
        c.gridwidth = 1;
    }

    /** 表单小工具：加一行「左标签 + 带滚动条的多行文本域」（外观/服装标签多，固定 560×64 视口）。 */
    private static void addArea(JPanel form, GridBagConstraints c, int y, String label, JTextArea area) {
        c.gridy = y;
        c.gridx = 0;
        c.gridwidth = 1;
        c.weightx = 0;
        form.add(new JLabel(label), c);
        c.gridx = 1;
        c.gridwidth = 3;
        c.weightx = 1;
        JScrollPane scroll = new JScrollPane(area);
        scroll.setPreferredSize(new Dimension(560, 64));
        form.add(scroll, c);
        c.gridwidth = 1;
    }

    /** 更新状态栏并把光标拨回开头（长文本先看到第一行）。只在 EDT 调。 */
    private void setStatus(String text) {
        statusArea.setText(text == null ? "" : text);
        statusArea.setCaretPosition(0);
    }

    /** 置忙/闲：busy 期间五个按钮全禁用，防止重复采集/重复保存。只在 EDT 调。 */
    private void setBusy(boolean value) {
        busy = value;
        collectButton.setEnabled(!value);
        refineButton.setEnabled(!value);
        checkButton.setEnabled(!value);
        saveButton.setEnabled(!value);
        closeButton.setEnabled(!value);
    }

    /** 取当前标签框里的文本（编辑框里的内容优先于下拉选择），并规范化写法。 */
    private String selectedTag() {
        // 可编辑 JComboBox 的坑：用户手打的字在 editor 里，getSelectedItem 可能还是旧选项
        Object item = tagBox.isEditable() ? tagBox.getEditor().getItem() : tagBox.getSelectedItem();
        return LocalCharacterStore.normalizeTag(item == null ? "" : String.valueOf(item));
    }

    /**
     * 「自动采集」：后台线程里 搜候选 → 取最高热度 → collect 成草稿，
     * 每个结果都经 invokeLater 回 EDT 更新下拉框 / 表单 / 状态。
     * busy 期间按钮不可点，避免重复提交。
     * Swing 单线程规则：网络耗时活绝不能占 EDT（窗口会假死），改界面又必须回 EDT——
     * 所以是「new Thread 干活 + SwingUtilities.invokeLater 交结果」的三明治结构。
     */
    private void autoCollect() {
        if (busy) {
            return; // 双保险：按钮已禁用，这里再挡一次
        }
        // 先在 EDT 上取出输入并存成 final：后台线程只读快照，不回头碰控件（控件非线程安全）
        final String name = nameField.getText().trim();
        final String work = workField.getText().trim();
        if (name.isEmpty()) {
            setStatus("请先填写角色名（推荐填英文名 / Danbooru 标签里的名字）。");
            nameField.requestFocusInWindow();
            return;
        }
        setBusy(true);
        setStatus("正在查 Danbooru 的 character 标签候选…");
        new Thread(() -> {
            try {
                // ── 后台段①：搜候选（网络 IO，可能几秒）──
                List<LocalCharacterCollector.Candidate> candidates = collector.searchCandidates(name, work);
                if (candidates.isEmpty()) {
                    // 没结果也要回 EDT 报信 + 解除 busy，否则按钮永远灰着
                    SwingUtilities.invokeLater(() -> {
                        setStatus("没有找到匹配的 character 标签。请改成英文名，或直接在标签框里填 Danbooru 标签"
                            + "（例如 fern_(sousou_no_frieren)），再点「按所选标签整理」。");
                        setBusy(false);
                    });
                    return;
                }
                final String tag = candidates.get(0).tag();      // 热度最高的候选
                final int count = candidates.get(0).postCount();
                // ── 回 EDT：先把候选填进下拉框让用户看见进度，再继续采集 ──
                SwingUtilities.invokeLater(() -> {
                    tagBox.removeAllItems();
                    for (LocalCharacterCollector.Candidate item : candidates) {
                        tagBox.addItem(item.tag());
                    }
                    tagBox.setSelectedItem(tag);
                    setStatus("找到 " + candidates.size() + " 个候选，正在整理 " + tag + "（" + count + " 条帖子）…");
                });
                // ── 后台段②：按选定标签采集草稿（又一次网络 IO + 可能的 LLM 调用）──
                CharacterDraft draft = collector.collect(tag, name, work);
                SwingUtilities.invokeLater(() -> {
                    applyDraft(draft, tag); // 草稿上表单 + 解除 busy，都在 EDT
                    setBusy(false);
                });
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt(); // 恢复中断标记（并发礼仪），再回 EDT 收尾
                SwingUtilities.invokeLater(() -> {
                    setStatus("采集被中断。");
                    setBusy(false);
                });
            } catch (Exception e) {
                // 网络/解析等一切失败：中文报错进状态栏，解除 busy 让用户重试
                SwingUtilities.invokeLater(() -> {
                    setStatus("采集失败：" + messageOf(e));
                    setBusy(false);
                });
            }
        }, "local-character-search").start(); // 起名便于调试；一次性线程，跑完自然结束
    }

    /** 「按所选标签整理」：跳过候选搜索，直接用手填 / 选中的 Danbooru 标签 collect。线程结构与 autoCollect 相同。 */
    private void refineFromTagBox() {
        if (busy) {
            return;
        }
        final String tag = selectedTag();
        if (tag.isEmpty()) {
            setStatus("请先点「自动采集」，或在标签框里填一个 Danbooru 角色标签。");
            return;
        }
        final String name = nameField.getText().trim();
        final String work = workField.getText().trim();
        setBusy(true);
        setStatus("正在从 Danbooru 整理 " + tag + " …");
        new Thread(() -> {
            try {
                CharacterDraft draft = collector.collect(tag, name, work);
                SwingUtilities.invokeLater(() -> {
                    applyDraft(draft, tag);
                    setBusy(false);
                });
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                SwingUtilities.invokeLater(() -> {
                    setStatus("采集被中断。");
                    setBusy(false);
                });
            } catch (Exception e) {
                SwingUtilities.invokeLater(() -> {
                    setStatus("整理失败：" + messageOf(e));
                    setBusy(false);
                });
            }
        }, "local-character-refine").start();
    }

    /** 把采集到的草稿填进表单字段，并在状态栏显示采集提示（warning / notes）；之后用户可继续改。只在 EDT 调（invokeLater 里）。 */
    private void applyDraft(CharacterDraft draft, String tag) {
        tagBox.setSelectedItem(tag);
        displayNameField.setText(draft.name());
        nameEnField.setText(draft.nameEn());
        workNameField.setText(draft.workName());
        triggerField.setText(draft.trigger());
        subjectField.setText(draft.subject());
        // 列表拼回逗号串供编辑；保存时 currentDraft 再拆开——表单以文本为准
        appearanceArea.setText(String.join(", ", draft.appearance()));
        clothingArea.setText(String.join(", ", draft.clothing()));
        negativeField.setText(String.join(", ", draft.negative()));
        appearanceArea.setCaretPosition(0); // 光标拨回开头，先看到最重要的标签
        clothingArea.setCaretPosition(0);
        currentNotes = draft.notes(); // 说明文字没有输入框，暂存字段里随草稿走
        String text = draft.warning();
        if (!draft.notes().isBlank()) {
            text = (text.isBlank() ? "" : text + "\n") + "说明：" + draft.notes();
        }
        setStatus(text.isBlank() ? "已整理出草稿，请核对后保存。" : text);
    }

    /**
     * 从界面字段读出当前草稿（不是从 collector 的返回值），保存/检查都用它。
     * 这样用户手改过的内容一定生效；作品 slug 由标签重新推导，说明沿用采集时的 currentNotes。
     */
    private CharacterDraft currentDraft() {
        String tag = selectedTag();
        String name = displayNameField.getText().trim();
        String nameEn = nameEnField.getText().trim();
        String workName = workNameField.getText().trim();
        String trigger = triggerField.getText().trim();
        String subject = subjectField.getText().trim();
        return new CharacterDraft(
            tag, name, nameEn,
            LocalCharacterStore.workFromTag(tag), workName,
            trigger, subject,
            LocalCharacterStore.parseTags(appearanceArea.getText()), // 逗号/换行拆分 + 规范化
            LocalCharacterStore.parseTags(clothingArea.getText()),
            LocalCharacterStore.parseTags(negativeField.getText()),
            currentNotes, "");
    }

    /** 把检查结果里规范化 / 归好类的列表替换回草稿，其余字段保持用户输入。保存确认后用它生成最终落盘版本。 */
    private static CharacterDraft normalizedDraft(CharacterDraft original, CharacterTagValidator.Result check) {
        return new CharacterDraft(
            original.tag(), original.name(), original.nameEn(), original.work(), original.workName(),
            original.trigger(), String.join(", ", check.subject()),
            check.appearance(), check.clothing(), check.negative(), original.notes(), "");
    }

    /** 标签检查 / 保存提示用的可滚动文本窗口（长列表不挤爆对话框）。行数按内容自适应，上限 18 行。 */
    private void showReport(String title, String text, int messageType) {
        JTextArea area = new JTextArea(text == null ? "" : text,
            Math.min(18, Math.max(3, (text == null ? "" : text).split("\n", -1).length + 1)), 68);
        area.setEditable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setCaretPosition(0);
        JScrollPane scroll = new JScrollPane(area);
        scroll.setPreferredSize(new Dimension(640, Math.min(360, 28 + area.getRows() * 18))); // 高度封顶 360
        JOptionPane.showMessageDialog(this, scroll, title, messageType);
    }

    /** 同 showReport 但带「是/否」选择：保存前确认用；返回 true = 用户点了「是」。 */
    private boolean confirmReport(String title, String text) {
        JTextArea area = new JTextArea(text == null ? "" : text,
            Math.min(18, Math.max(4, (text == null ? "" : text).split("\n", -1).length + 1)), 68);
        area.setEditable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setCaretPosition(0);
        JScrollPane scroll = new JScrollPane(area);
        scroll.setPreferredSize(new Dimension(640, Math.min(360, 28 + area.getRows() * 18)));
        return JOptionPane.showConfirmDialog(this, scroll, title, JOptionPane.YES_NO_OPTION,
            JOptionPane.WARNING_MESSAGE) == JOptionPane.YES_OPTION;
    }

    /** 只检查不改字段；让用户先看「哪些词可改 / 哪些词不进提示词 / 词库是否收录」。检查标准与保存时完全一致。 */
    private void checkTags() {
        if (busy) {
            return;
        }
        CharacterDraft draft = currentDraft();
        if (draft.name().isBlank()) {
            setStatus("显示名称不能为空。");
            displayNameField.requestFocusInWindow();
            return;
        }
        CharacterTagValidator.Result check = CharacterTagValidator.validate(draft, promptLibrary);
        String report = CharacterTagValidator.describe(check);
        if (report.isBlank()) {
            setStatus("标签检查通过：格式、词表和外观/服装归类都没有发现问题。");
            return;
        }
        setStatus(report.split("\n", 2)[0]); // 状态栏只放首行，全文进弹窗
        showReport("标签检查", report
            + "\n\n点「保存到本地角色库」时也会按同样的标准再检查一次。", JOptionPane.INFORMATION_MESSAGE);
    }

    /**
     * 保存：取当前表单 → CharacterTagValidator 检查 →
     * errors 阻止；有 changes / warnings / libraryMissing 先确认 →
     * 应用检查后的字段 → 同 ID 覆盖确认 → LocalCharacterStore.save → dispose。
     *
     * 成功后 {@link #savedId} 非空，由 MainFrame 重新加载角色库并选中它。
     * 全程在 EDT：检查是纯内存计算、写盘是小文件，不构成卡顿；网络采集才需要后台线程。
     */
    private void saveDraft() {
        if (busy) {
            return;
        }
        // ── 前置：显示名必填；触发词和英文名至少有一个（否则落盘时补不出触发词）──
        CharacterDraft draft = currentDraft();
        if (draft.name().isBlank()) {
            setStatus("显示名称不能为空。");
            displayNameField.requestFocusInWindow();
            return;
        }
        if (draft.trigger().isBlank() && draft.nameEn().isBlank()) {
            setStatus("请填写触发词或英文名（也可以先点「自动采集」自动填入）。");
            return;
        }

        // ── 统一检查（与「检查标签」按钮同一套）：errors 一票否决 ──
        CharacterTagValidator.Result check = CharacterTagValidator.validate(draft, promptLibrary);
        String report = CharacterTagValidator.describe(check);
        if (!check.errors().isEmpty()) {
            setStatus(report.split("\n", 2)[0]);
            showReport("标签检查未通过", report + "\n\n请按上面的提示修改后再保存。", JOptionPane.WARNING_MESSAGE);
            return; // 阻断：绝不带错写盘
        }
        // ── 有建议/提醒/未收录词：弹确认框，用户点头才应用 changes 继续 ──
        if (!check.changes().isEmpty() || !check.warnings().isEmpty() || !check.libraryMissing().isEmpty()) {
            String message = report + "\n\n"
                + (check.changes().isEmpty() ? "" : "将应用上面的建议修改。\n")
                + "是否继续保存到本地角色库？";
            if (!confirmReport("保存前检查", message)) {
                setStatus(report); // 用户取消：留在对话框继续改
                return;
            }
        }
        // ── 应用规范化结果：检查后的列表回填表单（所见即所存），再据此生成最终草稿 ──
        CharacterDraft effective = normalizedDraft(draft, check);
        subjectField.setText(String.join(", ", effective.subject()));
        appearanceArea.setText(String.join(", ", effective.appearance()));
        clothingArea.setText(String.join(", ", effective.clothing()));
        negativeField.setText(String.join(", ", effective.negative()));

        // ── 同 ID 覆盖确认：仓库里已有这张卡时必须问一声，绝不静默覆盖 ──
        String id = LocalCharacterStore.idFor(effective);
        CharacterCard existing = cards.get(id);
        boolean overwrite = false;
        if (existing != null) {
            int answer = JOptionPane.showConfirmDialog(this,
                "本地角色库已有 " + id + "（" + existing.getName() + "）。要覆盖它吗？",
                "覆盖确认", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
            if (answer != JOptionPane.YES_OPTION) {
                return;
            }
            overwrite = true;
        }
        // ── 落盘：成功记 savedId 并关窗；失败留在对话框报错（可重试）──
        try {
            LocalCharacterStore.save(root, effective, overwrite);
            savedId = id;
            dispose();
        } catch (Exception e) {
            setStatus("保存失败：" + messageOf(e));
        }
    }

    /** 异常 → 一行可读消息：无 message 用类名兜底，压平换行免得撑爆状态栏。 */
    private static String messageOf(Exception e) {
        String msg = e.getMessage();
        if (msg == null || msg.isBlank()) {
            return e.getClass().getSimpleName();
        }
        return msg.replaceAll("\\s+", " ").trim();
    }
}