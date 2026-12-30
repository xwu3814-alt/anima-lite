package animlite.ui.gui;

import animlite.model.CharacterCard;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import javax.swing.table.AbstractTableModel;

/**
 * ═══ 模块 11 · 界面 ═══
 *
 * 【一句话】角色卡表格的数据模型（Swing 的 MVC：视图只负责画，数据全在模型里）：
 *           持有全部角色卡 + 关键字过滤后的可见行，JTable 通过三个回调方法读它。
 * 【主流程位置】上游：MainFrame 加载角色库后调 setCards()，搜索框每次输入调 setKeyword()；
 *              视图端：JTable 自动回调 getRowCount/getColumnCount/getValueAt 画格子，
 *              MainFrame 选中某行时用 getCard(row) 反查角色卡去编排提示词（模块 4）。
 * 【课程知识点】表格 MVC（AbstractTableModel 模板方法）、fireTableDataChanged 事件通知、
 *              「全量列表 + 可见列表」双列表过滤模式、Locale.ROOT 大小写归一。
 * 【建议读法】先看三个 @Override 回调（JTable 怎么读数据）→ setCards/setKeyword（数据怎么进来）
 *              → applyFilter/matches（过滤怎么做）→ getCard/indexOf（视图反查模型）。
 *
 * <p>2026-12 起列改为：名称 / 英文名 / 作品 / 形态 / 来源 / 标签数。
 * 关键字过滤覆盖中英文名、作品、触发词、标签。</p>
 */
public class CardTableModel extends AbstractTableModel {

    private static final long serialVersionUID = 1L;

    // 列定义：下标即 getValueAt 的 columnIndex，顺序与表头一一对应（改列只动这里和 switch）
    private static final String[] COLUMNS = {"名称", "英文名", "作品", "形态", "来源", "标签"};

    // ── 双列表：all 存全量（过滤不丢数据），visible 存当前过滤结果（JTable 只看它）──
    private final List<CharacterCard> all = new ArrayList<>();
    private final List<CharacterCard> visible = new ArrayList<>();
    private String keyword = ""; // 当前过滤关键字（已 trim + 小写；空串 = 不过滤）

    /**
     * 换入一批角色卡（全量替换），并按当前关键字重算可见行。
     * 调用方：MainFrame 初次加载角色库 / 重新扫描后。
     * 失败行为：cards 为 null 会抛 NullPointerException（调用方保证非空）。
     */
    public void setCards(List<CharacterCard> cards) {
        all.clear();
        all.addAll(cards);
        applyFilter(); // 数据变了就重过滤 + 通知视图
    }

    /**
     * 关键字过滤：中文名 / 英文名 / 作品 / 触发词 / 标签 任意包含即可。
     * 调用方：MainFrame 搜索框的文档监听（每敲一个字调一次）。
     * @param keyword 原始输入；null 按空串处理（= 显示全部）
     */
    public void setKeyword(String keyword) {
        // Locale.ROOT：与地区无关的小写化，避免土耳其语等 locale 把 I 转成怪字符
        this.keyword = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        applyFilter();
    }

    /**
     * 重算可见列表并通知 JTable 整体刷新。
     * 只被 setCards/setKeyword 调用；fireTableDataChanged 是 AbstractTableModel 提供的
     * 事件广播——JTable 收到后重新问行数、重画所有格子（MVC 的「模型通知视图」）。
     */
    private void applyFilter() {
        visible.clear();
        for (CharacterCard card : all) {
            if (keyword.isEmpty() || matches(card, keyword)) {
                visible.add(card); // 空关键字放行全部；否则逐卡匹配
            }
        }
        fireTableDataChanged(); // 行数/内容都可能变了，发「整表数据变更」事件最省心
    }

    /**
     * 单卡匹配：任一文本字段包含关键字即命中（字段也都小写化后再比）。
     * 覆盖：中文名/英文名/系列/作品名/触发词/id + 逐个标签。
     */
    private static boolean matches(CharacterCard card, String k) {
        if (card.getName().toLowerCase(Locale.ROOT).contains(k)
            || card.getNameEn().toLowerCase(Locale.ROOT).contains(k)
            || card.getSeries().toLowerCase(Locale.ROOT).contains(k)
            || card.getWorkName().toLowerCase(Locale.ROOT).contains(k)
            || card.getTrigger().toLowerCase(Locale.ROOT).contains(k)
            || card.getId().toLowerCase(Locale.ROOT).contains(k)) {
            return true; // 短路：命中一个就不用再比后面的
        }
        for (String tag : card.getTags()) {
            if (tag != null && tag.toLowerCase(Locale.ROOT).contains(k)) {
                return true; // 标签列表里可能混 null，先判空防 NPE
            }
        }
        return false;
    }

    /**
     * 按视图行号反查角色卡（选中行 → 拿到卡去编排/展示详情）。
     * 调用方：MainFrame 的选择监听、双击详情。
     * @return 越界（无选中/行号失效）返回 null，调用方需判空——不抛异常
     */
    public CharacterCard getCard(int row) {
        if (row < 0 || row >= visible.size()) {
            return null;
        }
        return visible.get(row);
    }

    /**
     * 查某张卡在可见列表里的行号（用于刷新后恢复选中）。
     * 调用方：MainFrame。找不到（被过滤掉了）返回 -1，正是 List.indexOf 的约定。
     */
    public int indexOf(CharacterCard card) {
        return visible.indexOf(card);
    }

    // ── 以下三个（+getColumnName）是 TableModel 的核心回调：JTable 画表前逐个来问 ──

    /** JTable 问「有几行」：答可见列表大小（过滤后行数会变，fireTableDataChanged 后重新问）。 */
    @Override
    public int getRowCount() {
        return visible.size();
    }

    /** JTable 问「有几列」：答列定义数组长度（固定 6 列）。 */
    @Override
    public int getColumnCount() {
        return COLUMNS.length;
    }

    /** JTable 问「第 column 列叫什么」：表头文字直接取自列定义数组。 */
    @Override
    public String getColumnName(int column) {
        return COLUMNS[column];
    }

    /**
     * JTable 问「第 rowIndex 行第 columnIndex 格显示什么」：MVC 的数据出口。
     * 每个格子绘制/排序/复制时都会回调这里；返回 Object，渲染器负责 toString 上色。
     * 行号越界会抛 IndexOutOfBoundsException（正常流程下行号来自 getRowCount，不会越界）。
     */
    @Override
    public Object getValueAt(int rowIndex, int columnIndex) {
        CharacterCard card = visible.get(rowIndex);
        switch (columnIndex) {
            case 0: return card.getName();
            case 1: return card.getNameEn();
            // 作品列：优先作品名，没有就退回系列名，保证这列尽量不空
            case 2: return card.getWorkName().isEmpty() ? card.getSeries() : card.getWorkName();
            case 3: return card.getMorph();
            // 来源列：把内部代号翻译成中文（anima=随项目快照 / local=本地采集 / 其它=自定义）
            case 4: return "anima".equalsIgnoreCase(card.getSource()) ? "快照"
                : ("local".equalsIgnoreCase(card.getSource()) ? "本地采集" : "自定义");
            case 5: return card.getTags().size(); // 标签数列：Integer，渲染器自动转字符串
            default: return ""; // 未知列兜底空串，不抛异常
        }
    }
}