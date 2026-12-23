package animlite.ui.gui;

import animlite.model.TaskRecord;
import animlite.service.TaskQueue;

import java.util.List;

import javax.swing.table.AbstractTableModel;

/** 任务队列表格：直接读 TaskQueue 的快照，定时器刷新即可，不需要额外同步。 */
public class TaskTableModel extends AbstractTableModel {

    private static final long serialVersionUID = 1L;

    private static final String[] COLUMNS = {"任务号", "角色", "创作摘要", "状态", "尝试", "耗时", "产物"};

    private final transient TaskQueue queue;

    public TaskTableModel(TaskQueue queue) {
        this.queue = queue;
    }

    @Override
    public int getRowCount() {
        return queue.snapshot().size();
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
        List<TaskRecord> list = queue.snapshot();
        TaskRecord record = list.get(rowIndex);
        switch (columnIndex) {
            case 0: return record.getTaskId();
            case 1: return record.getCardId();
            case 2: return record.getCreative();
            case 3: return record.getState().getLabel();
            case 4: return record.getAttempt();
            case 5: return record.durationMs() > 0 ? (record.durationMs() / 1000.0) + "s" : "-";
            case 6: return record.getOutputPath() == null ? "" : record.getOutputPath();
            default: return "";
        }
    }
}
