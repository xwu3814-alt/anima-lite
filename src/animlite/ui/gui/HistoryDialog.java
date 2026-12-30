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

/**
 * ═══ 模块 11 · 界面 ═══
 *
 * 【一句话】出图历史窗口：从 HistoryStore（模块 5）读 data/history.jsonl 的全部记录，
 *           按耗时从长到短排成一张只读表格展示。
 * 【主流程位置】MainFrame 菜单「任务 → 历史记录…」new 本类并 setVisible(true)；
 *              数据来自模块 5 的 HistoryStore#loadAll / sortedByDurationDesc，
 *              本类只做展示，不写文件、不碰队列。
 * 【课程知识点】继承 JDialog 建模态窗口、JTable + DefaultTableModel 表格 MVC、
 *              匿名内部类重写 isCellEditable 做只读表格、二维数组填表。
 * 【建议读法】构造方法从上往下就是完整套路：取数据 → 填二维数组 → 建只读表格
 *              → 北中南三区组装。与 ConsoleMenu#showHistory 是同一份数据的两个前端。
 */
public class HistoryDialog extends JDialog {

    private static final long serialVersionUID = 1L; // Swing 组件可序列化，显式声明版本号避免编译警告

    /**
     * 建好整个历史窗口（构造即完成全部 UI，调用方只需 setVisible(true)）。
     * 调用方：MainFrame 的历史菜单项。
     * @param owner   父窗口（主窗口），模态阻塞范围与居中基准
     * @param history 历史存储服务（模块 5），提供 loadAll 与排序
     */
    public HistoryDialog(Frame owner, HistoryStore history) {
        super(owner, "出图历史", true); // true = 模态：看历史时不能操作主窗口
        // ── 第 1 步：取数据并排序（业务在模块 5，这里只消费结果）──
        List<TaskRecord> records = history.sortedByDurationDesc(history.loadAll());

        // ── 第 2 步：把记录列表转成 JTable 要的二维数组 ──
        String[] columns = {"任务号", "角色", "创作摘要", "状态", "耗时", "产物"};
        Object[][] data = new Object[records.size()][columns.length];
        for (int i = 0; i < records.size(); i++) {
            TaskRecord record = records.get(i);
            data[i][0] = record.getTaskId();
            data[i][1] = record.getCardId();
            data[i][2] = record.getCreative();
            data[i][3] = record.getState().getLabel(); // 枚举转中文标签（成功/失败…）
            data[i][4] = record.durationMs() > 0 ? (record.durationMs() / 1000.0) + "s" : "-"; // 毫秒转秒；没跑完的显示 "-"
            data[i][5] = record.getOutputPath() == null ? "" : record.getOutputPath(); // 失败任务没有产物路径
        }
        // ── 第 3 步：建只读表格 ──
        // DefaultTableModel 默认所有格子可编辑；用匿名内部类重写 isCellEditable
        // 一律返回 false——历史是档案，只能看不能改。
        JTable table = new JTable(new DefaultTableModel(data, columns) {
            private static final long serialVersionUID = 1L;

            @Override
            public boolean isCellEditable(int row, int column) {
                return false; // 任何行列都不可编辑
            }
        });

        // ── 第 4 步：北区统计条 + 南区关闭按钮 ──
        JPanel top = new JPanel(new BorderLayout());
        top.add(new JLabel("共 " + records.size() + " 条记录，文件：" + history.getFile()), BorderLayout.WEST);
        top.setBorder(javax.swing.BorderFactory.createEmptyBorder(8, 10, 8, 10)); // 留白，文字不贴边

        JButton close = new JButton("关闭");
        close.addActionListener(e -> dispose()); // dispose 释放窗口、解除模态阻塞
        JPanel bottom = new JPanel();
        bottom.add(close);

        // ── 第 5 步：中区滚动表格 + 整体组装 ──
        JScrollPane scroll = new JScrollPane(table); // 记录多时靠滚动条；表头自动固定在顶部
        scroll.setPreferredSize(new Dimension(780, 320));

        add(top, BorderLayout.NORTH);    // JDialog 默认就是 BorderLayout，直接 add 即可
        add(scroll, BorderLayout.CENTER);
        add(bottom, BorderLayout.SOUTH);
        pack();                          // 按首选尺寸收紧窗口
        setLocationRelativeTo(owner);    // 相对主窗口居中
    }
}