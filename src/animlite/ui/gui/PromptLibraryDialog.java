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
 * 本地提示词库（中文优先的“图书管理系统”）：搜索 / 分类 / 只看收藏 / 详情 /
 * 加入正面·负面 / 新增 / 编辑 / 删除 / 收藏 / 恢复备份。
 *
 * 数据完全来自 PromptLibraryService（data/prompt_library/library.json），不联网；
 * 新增/修改/删除立刻由服务自动保存（.bak + .tmp + ATOMIC_MOVE）。
 * 界面里“加入正面/加入负面”只是把 tag 追加到主窗口的创作词输入框，不会提交出图。
 */
public final class PromptLibraryDialog extends JDialog {

    private static final long serialVersionUID = 1L;

    private final PromptLibraryService service;
    private final Consumer<String> onAddPositive;
    private final Consumer<String> onAddNegative;

    private final JTextField searchField = new JTextField();
    private final JComboBox<PromptCategory> categoryBox = new JComboBox<>();
    private final JCheckBox favoriteOnly = new JCheckBox("只看收藏");
    private final PromptTableModel tableModel = new PromptTableModel();
    private final JTable table = new JTable(tableModel);
    private final JTextArea detailArea = new JTextArea(11, 34);
    private final JLabel countLabel = new JLabel(" ");
    private final JLabel statusLabel = new JLabel(" ");
    private final JButton addPositiveButton = new JButton("加入正面");
    private final JButton addNegativeButton = new JButton("加入负面");
    private final JButton editButton = new JButton("编辑…");
    private final JButton deleteButton = new JButton("删除");
    private final JButton favoriteButton = new JButton("收藏 / 取消收藏");
    private final JButton newButton = new JButton("新增词条…");
    private final JButton restoreButton = new JButton("恢复上次备份");
    private final JButton closeButton = new JButton("关闭");

    private final Map<String, String> categoryNames = new HashMap<>();
    private List<PromptTerm> rows = new ArrayList<>();

    public PromptLibraryDialog(Window owner, PromptLibraryService service,
                               Consumer<String> onAddPositive, Consumer<String> onAddNegative) {
        super(owner, "本地提示词库（中文优先 · 离线可用）", ModalityType.APPLICATION_MODAL);
        this.service = service;
        this.onAddPositive = onAddPositive == null ? s -> { } : onAddPositive;
        this.onAddNegative = onAddNegative == null ? s -> { } : onAddNegative;

        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setContentPane(buildContent());
        reload(null);
        pack();
        setMinimumSize(new Dimension(1040, 640));
        setLocationRelativeTo(owner);
    }

    private JPanel buildContent() {
        JPanel root = new JPanel(new BorderLayout(8, 8));
        root.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));

        JPanel top = new JPanel(new BorderLayout(8, 8));
        JPanel searchPanel = new JPanel(new BorderLayout(6, 0));
        searchPanel.add(new JLabel("搜索"), BorderLayout.WEST);
        searchField.setToolTipText("中文名 / 别名 / tag / 说明，忽略大小写");
        searchPanel.add(searchField, BorderLayout.CENTER);
        top.add(searchPanel, BorderLayout.CENTER);

        JPanel filters = new JPanel();
        filters.add(new JLabel("分类"));
        categoryBox.addItem(new PromptCategory("all", "全部分类", -1));
        for (PromptCategory category : service.categories()) {
            categoryBox.addItem(category);
            categoryNames.put(category.getId(), category.getName());
        }
        filters.add(categoryBox);
        filters.add(favoriteOnly);
        top.add(filters, BorderLayout.EAST);
        root.add(top, BorderLayout.NORTH);

        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setRowHeight(23);
        table.getColumnModel().getColumn(0).setPreferredWidth(155);
        table.getColumnModel().getColumn(1).setPreferredWidth(180);
        table.getColumnModel().getColumn(2).setPreferredWidth(60);
        table.getColumnModel().getColumn(3).setPreferredWidth(40);
        JScrollPane tableScroll = new JScrollPane(table);
        tableScroll.setBorder(BorderFactory.createTitledBorder("词条列表（中文名 / tag / 分类 / 收藏）"));

        JPanel right = new JPanel(new BorderLayout(4, 4));
        detailArea.setEditable(false);
        detailArea.setLineWrap(true);
        detailArea.setWrapStyleWord(true);
        JScrollPane detailScroll = new JScrollPane(detailArea);
        detailScroll.setBorder(BorderFactory.createTitledBorder("词条详情（中文说明）"));
        right.add(detailScroll, BorderLayout.CENTER);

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

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, tableScroll, right);
        split.setResizeWeight(0.62);
        split.setDividerLocation(630);
        root.add(split, BorderLayout.CENTER);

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

    private void installListeners() {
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
        if (keepTag == null) {
            keepTag = selectedTag();
        }
        String keyword = searchField.getText();
        PromptCategory cat = (PromptCategory) categoryBox.getSelectedItem();
        String categoryId = (cat == null || "all".equals(cat.getId())) ? null : cat.getId();
        rows = new ArrayList<>(service.search(keyword, categoryId, favoriteOnly.isSelected()));
        tableModel.setRows(rows);

        countLabel.setText("共 " + service.count() + " 条  ·  当前筛选 " + rows.size() + " 条  ·  "
            + service.getLibraryFile());
        if (service.getLoadMessage() != null && !service.getLoadMessage().isBlank()) {
            statusLabel.setText(service.getLoadMessage());
        } else {
            statusLabel.setText("本地保存：自动备份 library.json.bak");
        }

        if (rows.isEmpty()) {
            detailArea.setText("没有匹配的词条。可以换个关键词，或点「新增词条…」。");
            updateButtons(null);
            return;
        }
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
            table.setRowSelectionInterval(0, 0);
        }
        updateDetail();
    }

    private String selectedTag() {
        int row = table.getSelectedRow();
        if (row < 0 || row >= rows.size()) {
            return null;
        }
        return rows.get(row).getTag();
    }

    private PromptTerm selectedTerm() {
        int row = table.getSelectedRow();
        if (row < 0 || row >= rows.size()) {
            return null;
        }
        return rows.get(row);
    }

    private void updateButtons(PromptTerm term) {
        boolean has = term != null;
        addPositiveButton.setEnabled(has);
        addNegativeButton.setEnabled(has);
        editButton.setEnabled(has);
        deleteButton.setEnabled(has);
        favoriteButton.setEnabled(has);
        favoriteButton.setText(has && term.isFavorite() ? "★ 取消收藏" : "☆ 收藏");
    }

    private void updateDetail() {
        PromptTerm term = selectedTerm();
        updateButtons(term);
        if (term == null) {
            detailArea.setText("选择左边一条词条查看详情。");
            detailArea.setCaretPosition(0);
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("中文名：").append(term.getZh().isBlank() ? term.getTag() : term.getZh()).append('\n');
        sb.append("tag：").append(term.getTag()).append('\n');
        sb.append("分类：").append(categoryNames.getOrDefault(term.getCategory(), term.getCategory())).append('\n');
        sb.append("别名：").append(term.getAliases().isEmpty() ? "（无）" : String.join(" / ", term.getAliases())).append('\n');
        sb.append("来源：").append(term.getSource()).append("　收藏：").append(term.isFavorite() ? "是" : "否").append("\n\n");
        sb.append("说明：").append(term.getDescription().isBlank() ? "（暂无中文说明，可点「编辑」补充）" : term.getDescription()).append('\n');
        if (!term.getExample().isBlank()) {
            sb.append('\n').append("示例：").append(term.getExample()).append('\n');
        }
        detailArea.setText(sb.toString());
        detailArea.setCaretPosition(0);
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
            onAddPositive.accept(term.getTag());
            statusLabel.setText("已加入「创作词」：" + term.getTag() + "（未提交出图）");
        } else {
            onAddNegative.accept(term.getTag());
            statusLabel.setText("已加入「补充负面词」：" + term.getTag() + "（未提交出图）");
        }
    }

    /** 打开词条编辑对话框（新增），成功后重新查询并选中新词。 */
    private void addTerm() {
        PromptTerm saved = PromptTermEditor.open(this, service, null);
        if (saved != null) {
            reload(saved.getTag());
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
            showError(e.getMessage());
        }
    }

    private void toggleFavoriteSelected() {
        PromptTerm term = selectedTerm();
        if (term == null) {
            return;
        }
        try {
            service.toggleFavorite(term.getTag());
            reload(term.getTag());
            statusLabel.setText((term.isFavorite() ? "已取消收藏：" : "已收藏：") + term.getTag());
        } catch (PromptLibraryException e) {
            showError(e.getMessage());
        }
    }

    /** 用 library.json.bak 覆盖当前词库（服务里会再做一次校验 / 写盘）。 */
    private void restoreBackup() {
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

    private void showError(String message) {
        JOptionPane.showMessageDialog(this, message, "提示词库", JOptionPane.ERROR_MESSAGE);
    }

    /** 左表的数据模型。 */
    private final class PromptTableModel extends AbstractTableModel {
        private final String[] columns = {"中文名", "tag", "分类", "收藏"};
        private List<PromptTerm> data = List.of();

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
        private final PromptTerm original;
        private final JTextField tagField = new JTextField(24);
        private final JTextField zhField = new JTextField(24);
        private final JTextField aliasesField = new JTextField(24);
        private final JComboBox<PromptCategory> categoryBox = new JComboBox<>();
        private final JTextArea descriptionArea = new JTextArea(3, 24);
        private final JTextField exampleField = new JTextField(24);
        private final JCheckBox favoriteBox = new JCheckBox("收藏");
        private final JLabel statusLabel = new JLabel(" ");
        private PromptTerm result;

        private PromptTermEditor(Window owner, PromptLibraryService service, PromptTerm original) {
            super(owner, original == null ? "新增词条" : "编辑词条", ModalityType.APPLICATION_MODAL);
            this.service = service;
            this.original = original;
            setDefaultCloseOperation(DISPOSE_ON_CLOSE);
            setContentPane(buildContent());
            if (original != null) {
                tagField.setText(original.getTag());
                zhField.setText(original.getZh());
                aliasesField.setText(String.join(", ", original.getAliases()));
                descriptionArea.setText(original.getDescription());
                exampleField.setText(original.getExample());
                favoriteBox.setSelected(original.isFavorite());
                for (int i = 0; i < categoryBox.getItemCount(); i++) {
                    if (categoryBox.getItemAt(i).getId().equals(original.getCategory())) {
                        categoryBox.setSelectedIndex(i);
                        break;
                    }
                }
            }
            pack();
            setLocationRelativeTo(owner);
            tagField.requestFocusInWindow();
        }

        static PromptTerm open(Window owner, PromptLibraryService service, PromptTerm original) {
            PromptTermEditor editor = new PromptTermEditor(owner, service, original);
            editor.setVisible(true);
            return editor.result;
        }

        private JPanel buildContent() {
            JPanel root = new JPanel(new BorderLayout(8, 8));
            root.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));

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
            cancel.addActionListener(e -> dispose());
            return root;
        }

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

        private void save() {
            PromptCategory category = (PromptCategory) categoryBox.getSelectedItem();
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
                    result = service.add(term);
                } else {
                    result = service.update(original.getTag(), term);
                }
                dispose();
            } catch (PromptLibraryException e) {
                statusLabel.setForeground(new Color(0xB00020));
                statusLabel.setText(e.getMessage());
                JOptionPane.showMessageDialog(this, e.getMessage(), "保存失败", JOptionPane.ERROR_MESSAGE);
            }
        }
    }

    /** 分类下拉 + 收藏勾选的一行。 */
    private static final class CategoryPanel extends JPanel {
        private static final long serialVersionUID = 1L;

        CategoryPanel(JComboBox<PromptCategory> categoryBox, JCheckBox favoriteBox) {
            super(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 4, 0));
            add(new JLabel("分类 *"));
            add(categoryBox);
            add(favoriteBox);
        }
    }
}
