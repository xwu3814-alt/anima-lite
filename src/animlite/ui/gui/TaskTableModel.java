package animlite.ui.gui;

import animlite.model.TaskRecord;
import animlite.service.TaskQueue;

import java.util.List;

import javax.swing.table.AbstractTableModel;

/**
 * ═══ 模块 11 · 界面 ═══
 *
 * 【一句话】任务队列表格的数据模型：不自己存数据，每次被 JTable 问到时现读 TaskQueue
 *           的快照——「无状态转发」式 MVC 模型，定时器刷新即可，不需要额外同步。
 * 【主流程位置】上游：MainFrame 构造时 new 本模型并塞给 JTable，400ms 定时器
 *              fireTableDataChanged 触发重画；数据源是 TaskQueue#snapshot（模块 5），
 *              工作线程改任务状态、界面线程读快照，靠队列内部的并发容器保证安全。
 * 【课程知识点】表格 MVC（AbstractTableModel）、模型与数据源解耦（转发而非复制）、
 *              transient 序列化语义、状态枚举 → 中文标签的展示转换。
 * 【建议读法】先看 getValueAt（7 列各显示什么）→ getRowCount（行数从哪来）
 *              → 对照 TaskQueue#snapshot 理解「为什么不用自己维护列表」。
 */
public class TaskTableModel extends AbstractTableModel {

    private static final long serialVersionUID = 1L;

    // 列定义：下标即 getValueAt 的 columnIndex；第 4 列「状态」会被 Theme.ZebraRenderer 语义着色
    private static final String[] COLUMNS = {"任务号", "角色", "创作摘要", "状态", "尝试", "耗时", "产物"};

    // transient：队列持线程池不可序列化，模型若被序列化就跳过它（Swing 组件链可能被序列化）
    private final transient TaskQueue queue;

    /**
     * 绑定任务队列。调用方：MainFrame 建任务表时 new 一次，全程共用。
     * 之后所有读取都转发给这个队列，模型自身不存任何任务数据。
     */
    public TaskTableModel(TaskQueue queue) {
        this.queue = queue;
    }

    /** JTable 问「有几行」：现取队列快照数一数（提交新任务后行数自然增长）。 */
    @Override
    public int getRowCount() {
        return queue.snapshot().size();
    }

    /** JTable 问「有几列」：固定 7 列。 */
    @Override
    public int getColumnCount() {
        return COLUMNS.length;
    }

    /** JTable 问列名：表头文字取自列定义数组。 */
    @Override
    public String getColumnName(int column) {
        return COLUMNS[column];
    }

    /**
     * JTable 问「这一格显示什么」：现读快照取档案，按列翻译字段。
     * 每次回调都重新 snapshot()：拿到的是当下最新状态（运行中→成功无需模型做任何事）。
     * 行号越界抛 IndexOutOfBoundsException（正常流程行号来自 getRowCount，不会越界）。
     */
    @Override
    public Object getValueAt(int rowIndex, int columnIndex) {
        List<TaskRecord> list = queue.snapshot();
        TaskRecord record = list.get(rowIndex);
        switch (columnIndex) {
            case 0: return record.getTaskId();      // T001 这类定长任务号
            case 1: return record.getCardId();      // 角色卡 id（追溯这张图是谁的）
            case 2: return record.getCreative();    // 创作词摘要（仅展示）
            case 3: return record.getState().getLabel(); // 状态枚举 → 中文标签（排队/运行中/成功/失败）
            case 4: return record.getAttempt();     // 第几次尝试（重试可见）
            // 耗时：毫秒转秒带一位小数；还没开始/没结束（<=0）显示占位「-」
            case 5: return record.durationMs() > 0 ? (record.durationMs() / 1000.0) + "s" : "-";
            case 6: return record.getOutputPath() == null ? "" : record.getOutputPath(); // 产物路径，未出图为空
            default: return ""; // 未知列兜底空串
        }
    }
}