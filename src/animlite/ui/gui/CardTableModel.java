package animlite.ui.gui;

import animlite.model.CharacterCard;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import javax.swing.table.AbstractTableModel;

/**
 * 角色卡表格的数据模型（Swing 的 MVC：视图只负责画，数据全在模型里）。
 *
 * 2026-12 起列改为：名称 / 英文名 / 作品 / 形态 / 来源 / 标签数。
 * 关键字过滤覆盖中英文名、作品、触发词、标签。
 */
public class CardTableModel extends AbstractTableModel {

    private static final long serialVersionUID = 1L;

    private static final String[] COLUMNS = {"名称", "英文名", "作品", "形态", "来源", "标签"};

    private final List<CharacterCard> all = new ArrayList<>();
    private final List<CharacterCard> visible = new ArrayList<>();
    private String keyword = "";

    public void setCards(List<CharacterCard> cards) {
        all.clear();
        all.addAll(cards);
        applyFilter();
    }

    /** 关键字过滤：中文名 / 英文名 / 作品 / 触发词 / 标签 任意包含即可。 */
    public void setKeyword(String keyword) {
        this.keyword = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        applyFilter();
    }

    private void applyFilter() {
        visible.clear();
        for (CharacterCard card : all) {
            if (keyword.isEmpty() || matches(card, keyword)) {
                visible.add(card);
            }
        }
        fireTableDataChanged();
    }

    private static boolean matches(CharacterCard card, String k) {
        if (card.getName().toLowerCase(Locale.ROOT).contains(k)
            || card.getNameEn().toLowerCase(Locale.ROOT).contains(k)
            || card.getSeries().toLowerCase(Locale.ROOT).contains(k)
            || card.getWorkName().toLowerCase(Locale.ROOT).contains(k)
            || card.getTrigger().toLowerCase(Locale.ROOT).contains(k)
            || card.getId().toLowerCase(Locale.ROOT).contains(k)) {
            return true;
        }
        for (String tag : card.getTags()) {
            if (tag != null && tag.toLowerCase(Locale.ROOT).contains(k)) {
                return true;
            }
        }
        return false;
    }

    public CharacterCard getCard(int row) {
        if (row < 0 || row >= visible.size()) {
            return null;
        }
        return visible.get(row);
    }

    public int indexOf(CharacterCard card) {
        return visible.indexOf(card);
    }

    @Override
    public int getRowCount() {
        return visible.size();
    }

    @Override
    public int getColumnCount() {
        return COLUMNS.length;
    }

    @Override
    public String getColumnName(int column) {
        return COLUMNS[column];
    }

    @Override
    public Object getValueAt(int rowIndex, int columnIndex) {
        CharacterCard card = visible.get(rowIndex);
        switch (columnIndex) {
            case 0: return card.getName();
            case 1: return card.getNameEn();
            case 2: return card.getWorkName().isEmpty() ? card.getSeries() : card.getWorkName();
            case 3: return card.getMorph();
            case 4: return "anima".equalsIgnoreCase(card.getSource()) ? "Anima"
                : ("local".equalsIgnoreCase(card.getSource()) ? "本地采集" : "自定义");
            case 5: return card.getTags().size();
            default: return "";
        }
    }
}
