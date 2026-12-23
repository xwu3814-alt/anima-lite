package animlite.ui.gui;

import animlite.model.TaskRecord;
import animlite.service.HistoryStore;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Frame;
import java.util.List;

import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.table.DefaultTableModel;

/** 历史记录窗口：读 history.jsonl，按耗时从长到短展示。 */
public class HistoryDialog extends JDialog {

    private static final long serialVersionUID = 1L;

    public HistoryDialog(Frame owner, HistoryStore history) {
        super(owner, "出图历史", true);
        List<TaskRecord> records = history.sortedByDurationDesc(history.loadAll());

        String[] columns = {"任务号", "角色", "创作摘要", "状态", "耗时", "产物"};
        Object[][] data = new Object[records.size()][columns.length];
        for (int i = 0; i < records.size(); i++) {
            TaskRecord record = records.get(i);
            data[i][0] = record.getTaskId();
            data[i][1] = record.getCardId();
            data[i][2] = record.getCreative();
            data[i][3] = record.getState().getLabel();
            data[i][4] = record.durationMs() > 0 ? (record.durationMs() / 1000.0) + "s" : "-";
            data[i][5] = record.getOutputPath() == null ? "" : record.getOutputPath();
        }
        JTable table = new JTable(new DefaultTableModel(data, columns) {
            private static final long serialVersionUID = 1L;

            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        });

        JPanel top = new JPanel(new BorderLayout());
        top.add(new JLabel("共 " + records.size() + " 条记录，文件：" + history.getFile()), BorderLayout.WEST);
        top.setBorder(javax.swing.BorderFactory.createEmptyBorder(8, 10, 8, 10));

        JButton close = new JButton("关闭");
        close.addActionListener(e -> dispose());
        JPanel bottom = new JPanel();
        bottom.add(close);

        JScrollPane scroll = new JScrollPane(table);
        scroll.setPreferredSize(new Dimension(780, 320));

        add(top, BorderLayout.NORTH);
        add(scroll, BorderLayout.CENTER);
        add(bottom, BorderLayout.SOUTH);
        pack();
        setLocationRelativeTo(owner);
    }
}
