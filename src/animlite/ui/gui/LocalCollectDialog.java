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
 * 采集新角色（Java 本地轻量版）。
 *
 * 流程：角色名 → Danbooru tags / posts / wiki → （可选 LLM）整理成草稿
 * → 用户在表单里核对/修改 → 保存到 data/cards/local_*.json。
 *
 * 全部在 Java 内完成；网络请求在后台线程里做，结果通过 invokeLater 回到 EDT。
 *
 * 两种模式共用这个类：
 *   - manual=false（默认）：上面有查询行，可「自动采集」或按手填的 Danbooru 标签整理；
 *   - manual=true：隐藏查询行，直接显示空白表单（不联网，不需要 key）。
 * 两种模式保存前都走 CharacterTagValidator，成功后把 local ID 放在 savedId（调用方据此重载）。
 */
public final class LocalCollectDialog extends JDialog {

    private static final long serialVersionUID = 1L;

    private final Path root;
    private final CharacterRepository cards;
    private final LocalCharacterCollector collector;
    private final PromptLibraryService promptLibrary;
    private final boolean manual;

    private final JTextField nameField = new JTextField(16);
    private final JTextField workField = new JTextField(16);
    private final JComboBox<String> tagBox = new JComboBox<>();

    private final JTextField displayNameField = new JTextField(26);
    private final JTextField nameEnField = new JTextField(26);
    private final JTextField workNameField = new JTextField(26);
    private final JTextField triggerField = new JTextField(26);
    private final JTextField subjectField = new JTextField(26);
    private final JTextArea appearanceArea = new JTextArea(3, 28);
    private final JTextArea clothingArea = new JTextArea(3, 28);
    private final JTextField negativeField = new JTextField(26);

    private final JTextArea statusArea = new JTextArea(3, 44);
    private final JButton collectButton = new JButton("自动采集");
    private final JButton refineButton = new JButton("按所选标签整理");
    private final JButton checkButton = new JButton("检查标签");
    private final JButton saveButton = new JButton("保存到本地角色库");
    private final JButton closeButton = new JButton("关闭");

    private boolean busy;
    private String savedId;
    private String currentNotes = "";

    public LocalCollectDialog(Window owner, Path root, CharacterRepository cards,
                              PromptLibraryService promptLibrary) {
        this(owner, root, cards, promptLibrary, false);
    }

    /**
     * @param manual true 时直接显示空白表单：不查 Danbooru，手动填写后保存。
     *               保存前仍走和自动采集相同的标签检查（CharacterTagValidator）。
     */
    public LocalCollectDialog(Window owner, Path root, CharacterRepository cards,
                              PromptLibraryService promptLibrary, boolean manual) {
        super(owner, manual ? "手动新增角色（写入本地角色库）" : "采集新角色（本地轻量采集）",
            ModalityType.APPLICATION_MODAL);
        this.root = root;
        this.cards = cards;
        this.promptLibrary = promptLibrary;
        this.manual = manual;
        this.collector = new LocalCharacterCollector(root);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);

        setContentPane(buildContent(manual));
        collectButton.addActionListener(e -> autoCollect());
        refineButton.addActionListener(e -> refineFromTagBox());
        checkButton.addActionListener(e -> checkTags());
        saveButton.addActionListener(e -> saveDraft());
        closeButton.addActionListener(e -> dispose());

        if (manual) {
            setStatus("手动新增：直接填下面的字段。至少填「显示名称」和「触发词 / 英文名」，再点「保存到本地角色库」。"
                + "\n保存前会按与自动采集相同的标准检查标签；不需要联网。");
        } else {
            setStatus("就绪：填角色名后点「自动采集」。也可以在标签框里直接填 Danbooru 标签再点「按所选标签整理」。"
                + "\n采集来源：danbooru.donmai.us（需要联网）；LLM：" + collector.configSummary());
        }
        pack();
        setMinimumSize(new Dimension(760, getHeight()));
        setLocationRelativeTo(owner);
    }

    /** 保存成功后为本地角色 ID；取消/关闭时为 null。 */
    public String getSavedId() {
        return savedId;
    }

    private JPanel buildContent(boolean manual) {
        JPanel rootPanel = new JPanel(new BorderLayout(8, 8));
        rootPanel.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));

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

        tagBox.setEditable(true);
        tagBox.setPrototypeDisplayValue("fern_(sousou_no_frieren)");
        tagBox.setToolTipText("可从候选里选，也可以直接填 Danbooru 角色标签（如 fern_(sousou_no_frieren)）");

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

        JPanel form = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(4, 4, 4, 4);
        c.fill = GridBagConstraints.HORIZONTAL;
        c.anchor = GridBagConstraints.WEST;
        int y = 0;

        if (!manual) {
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
            c.gridwidth = 2;
            form.add(findButtons, c);
            c.gridwidth = 1;
        }

        addField(form, c, ++y, "显示名称", displayNameField);
        addField(form, c, ++y, "英文名", nameEnField);
        addField(form, c, ++y, "作品名", workNameField);
        addField(form, c, ++y, "触发词（英文）", triggerField);
        addField(form, c, ++y, "主体标签", subjectField);
        addArea(form, c, ++y, "外观标签", appearanceArea);
        addArea(form, c, ++y, "服装标签", clothingArea);
        addField(form, c, ++y, "负面词（可空）", negativeField);

        JLabel hint = new JLabel("提示：标签用英文逗号分隔；建议使用 Danbooru 标签写法（小写、下划线）。"
            + "直接改下面的字段后再保存也可以。");
        hint.setForeground(new Color(0x666666));
        c.gridy = ++y;
        c.gridx = 0;
        c.gridwidth = 4;
        c.weightx = 1;
        form.add(hint, c);

        rootPanel.add(form, BorderLayout.CENTER);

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

    private void setStatus(String text) {
        statusArea.setText(text == null ? "" : text);
        statusArea.setCaretPosition(0);
    }

    private void setBusy(boolean value) {
        busy = value;
        collectButton.setEnabled(!value);
        refineButton.setEnabled(!value);
        checkButton.setEnabled(!value);
        saveButton.setEnabled(!value);
        closeButton.setEnabled(!value);
    }

    /** 取当前标签框里的文本（编辑框里的内容优先于下拉选择）。 */
    private String selectedTag() {
        Object item = tagBox.isEditable() ? tagBox.getEditor().getItem() : tagBox.getSelectedItem();
        return LocalCharacterStore.normalizeTag(item == null ? "" : String.valueOf(item));
    }

    /**
     * 「自动采集」：后台线程里 搜候选 → 取最高热度 → collect 成草稿，
     * 每个结果都经 invokeLater 回 EDT 更新下拉框 / 表单 / 状态。
     * busy 期间按钮不可点，避免重复提交。
     */
    private void autoCollect() {
        if (busy) {
            return;
        }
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
                List<LocalCharacterCollector.Candidate> candidates = collector.searchCandidates(name, work);
                if (candidates.isEmpty()) {
                    SwingUtilities.invokeLater(() -> {
                        setStatus("没有找到匹配的 character 标签。请改成英文名，或直接在标签框里填 Danbooru 标签"
                            + "（例如 fern_(sousou_no_frieren)），再点「按所选标签整理」。");
                        setBusy(false);
                    });
                    return;
                }
                final String tag = candidates.get(0).tag();
                final int count = candidates.get(0).postCount();
                SwingUtilities.invokeLater(() -> {
                    tagBox.removeAllItems();
                    for (LocalCharacterCollector.Candidate item : candidates) {
                        tagBox.addItem(item.tag());
                    }
                    tagBox.setSelectedItem(tag);
                    setStatus("找到 " + candidates.size() + " 个候选，正在整理 " + tag + "（" + count + " 条帖子）…");
                });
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
                    setStatus("采集失败：" + messageOf(e));
                    setBusy(false);
                });
            }
        }, "local-character-search").start();
    }

    /** 「按所选标签整理」：跳过候选搜索，直接用手填 / 选中的 Danbooru 标签 collect。 */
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

    /** 把采集到的草稿填进表单字段，并在状态栏显示采集提示（warning / notes）；之后用户可继续改。 */
    private void applyDraft(CharacterDraft draft, String tag) {
        tagBox.setSelectedItem(tag);
        displayNameField.setText(draft.name());
        nameEnField.setText(draft.nameEn());
        workNameField.setText(draft.workName());
        triggerField.setText(draft.trigger());
        subjectField.setText(draft.subject());
        appearanceArea.setText(String.join(", ", draft.appearance()));
        clothingArea.setText(String.join(", ", draft.clothing()));
        negativeField.setText(String.join(", ", draft.negative()));
        appearanceArea.setCaretPosition(0);
        clothingArea.setCaretPosition(0);
        currentNotes = draft.notes();
        String text = draft.warning();
        if (!draft.notes().isBlank()) {
            text = (text.isBlank() ? "" : text + "\n") + "说明：" + draft.notes();
        }
        setStatus(text.isBlank() ? "已整理出草稿，请核对后保存。" : text);
    }

    /** 从界面字段读出当前草稿（不是从 collector 的返回值），保存/检查都用它。 */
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
            LocalCharacterStore.parseTags(appearanceArea.getText()),
            LocalCharacterStore.parseTags(clothingArea.getText()),
            LocalCharacterStore.parseTags(negativeField.getText()),
            currentNotes, "");
    }

    /** 把检查结果里规范化 / 归好类的列表替换回草稿，其余字段保持用户输入。 */
    private static CharacterDraft normalizedDraft(CharacterDraft original, CharacterTagValidator.Result check) {
        return new CharacterDraft(
            original.tag(), original.name(), original.nameEn(), original.work(), original.workName(),
            original.trigger(), String.join(", ", check.subject()),
            check.appearance(), check.clothing(), check.negative(), original.notes(), "");
    }

    /** 标签检查 / 保存提示用的可滚动文本窗口（长列表不挤爆对话框）。 */
    private void showReport(String title, String text, int messageType) {
        JTextArea area = new JTextArea(text == null ? "" : text,
            Math.min(18, Math.max(3, (text == null ? "" : text).split("\n", -1).length + 1)), 68);
        area.setEditable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setCaretPosition(0);
        JScrollPane scroll = new JScrollPane(area);
        scroll.setPreferredSize(new Dimension(640, Math.min(360, 28 + area.getRows() * 18)));
        JOptionPane.showMessageDialog(this, scroll, title, messageType);
    }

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

    /** 只检查不改字段；让用户先看「哪些词可改 / 哪些词不进提示词 / 词库是否收录」。 */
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
        setStatus(report.split("\n", 2)[0]);
        showReport("标签检查", report
            + "\n\n点「保存到本地角色库」时也会按同样的标准再检查一次。", JOptionPane.INFORMATION_MESSAGE);
    }

    /**
     * 保存：取当前表单 → CharacterTagValidator 检查 →
     * errors 阻止；有 changes / warnings / libraryMissing 先确认 →
     * 应用检查后的字段 → 同 ID 覆盖确认 → LocalCharacterStore.save → dispose。
     *
     * 成功后 {@link #savedId} 非空，由 MainFrame 重新加载角色库并选中它。
     */
    private void saveDraft() {
        if (busy) {
            return;
        }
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

        CharacterTagValidator.Result check = CharacterTagValidator.validate(draft, promptLibrary);
        String report = CharacterTagValidator.describe(check);
        if (!check.errors().isEmpty()) {
            setStatus(report.split("\n", 2)[0]);
            showReport("标签检查未通过", report + "\n\n请按上面的提示修改后再保存。", JOptionPane.WARNING_MESSAGE);
            return;
        }
        if (!check.changes().isEmpty() || !check.warnings().isEmpty() || !check.libraryMissing().isEmpty()) {
            String message = report + "\n\n"
                + (check.changes().isEmpty() ? "" : "将应用上面的建议修改。\n")
                + "是否继续保存到本地角色库？";
            if (!confirmReport("保存前检查", message)) {
                setStatus(report);
                return;
            }
        }
        CharacterDraft effective = normalizedDraft(draft, check);
        subjectField.setText(String.join(", ", effective.subject()));
        appearanceArea.setText(String.join(", ", effective.appearance()));
        clothingArea.setText(String.join(", ", effective.clothing()));
        negativeField.setText(String.join(", ", effective.negative()));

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
        try {
            LocalCharacterStore.save(root, effective, overwrite);
            savedId = id;
            dispose();
        } catch (Exception e) {
            setStatus("保存失败：" + messageOf(e));
        }
    }

    private static String messageOf(Exception e) {
        String msg = e.getMessage();
        if (msg == null || msg.isBlank()) {
            return e.getClass().getSimpleName();
        }
        return msg.replaceAll("\\s+", " ").trim();
    }
}
