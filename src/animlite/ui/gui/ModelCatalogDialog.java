package animlite.ui.gui;

import animlite.model.ModelEntry;
import animlite.model.ModelKind;
import animlite.service.ChangeSummary;
import animlite.service.LocalModelCatalog;
import animlite.service.ModelRefreshService;

import java.awt.BorderLayout;
import java.awt.Frame;
import java.awt.Font;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingWorker;

/**
 * ═══ 模块 10 · 本地模型扫描 · 模型库对话框 ═══
 *
 * 【一句话】「本地模型库」对话框：只读展示本地扫描结果（各类别数量/名字/大小/修改时间），
 *           带「立即刷新模型库」按钮——用 SwingWorker 后台扫磁盘，界面不卡。
 * 【主流程位置】上游：模块 11 MainFrame#buildMenu 的「模型 → 本地模型库（扫描结果 / 刷新）…」
 *              菜单项 new 并显示它（模态）；
 *              下游：读本模块 LocalModelCatalog 的快照（get/count/lastScanTime/getStatus）渲染，
 *              按钮走本模块 ModelRefreshService#refreshNow（refresh 为 null 时退回 catalog.refresh()）。
 * 【课程知识点】JDialog 模态对话框、BorderLayout 嵌套布局、SwingWorker 两段式线程模型
 *              （doInBackground 后台线程 / done 回 EDT）、lambda 监听器、DateTimeFormatter 时间格式化、HTML 转义。
 * 【建议读法】构造方法（装配流程）→ buildContent()（布局 + 按钮监听）→ fill()（快照怎么渲染成文本）
 *              → refreshAsync()（手动刷新的线程模型）→ formatTime / sizeText / escape（展示小工具）。
 *
 * 数据来自 LocalModelCatalog（扫 disk，不走 /object_info），显示用 displayName（正斜杠）；
 * 提交给 ComfyUI 时要用 entry.getName()（Windows 反斜杠，根相对名）。
 */
public final class ModelCatalogDialog extends JDialog {

    private static final long serialVersionUID = 1L;

    private final LocalModelCatalog catalog;   // 数据来源：共享的本地模型快照
    private final ModelRefreshService refresh; // 刷新服务（可为 null：按钮退回直接调 catalog.refresh()）
    private final JLabel summaryLabel = new JLabel(" ");      // 顶部摘要行：总数/各类别数量/上次扫描时间
    private final JTextArea listArea = new JTextArea(26, 90); // 等宽只读列表：按类别分组展示
    private final JButton refreshButton = new JButton("立即刷新模型库"); // 手动刷新按钮
    private final JButton closeButton = new JButton("关闭");  // 关闭按钮（dispose 本对话框）
    private final JLabel statusLabel = new JLabel(" ");       // 底部状态行：扫描进度/结果

    /**
     * 装配对话框。调用方：模块 11 MainFrame#buildMenu 的「模型 → 本地模型库…」菜单项。
     * modal=true：打开期间阻塞主窗口交互；DISPOSE_ON_CLOSE：关闭只释放本对话框，不退出程序。
     * 流程：存依赖 → 建布局 → fill() 立即渲染当前快照 → pack 自适应尺寸 + 相对父窗口居中。
     *
     * @param owner   父窗口（主窗口）
     * @param catalog 本地模型目录（与后端/主窗口共享同一实例）
     * @param refresh 刷新服务；为 null 时刷新按钮退回 catalog.refresh()
     */
    public ModelCatalogDialog(Frame owner, LocalModelCatalog catalog, ModelRefreshService refresh) {
        super(owner, "本地模型库（扫描 ComfyUI/models）", true); // 第三个参数 true = 模态
        this.catalog = catalog;
        this.refresh = refresh;
        setDefaultCloseOperation(DISPOSE_ON_CLOSE); // 只释放本对话框，不退出整个程序
        setContentPane(buildContent()); // 布局 + 按钮监听
        fill(); // 打开即渲染当前快照，不用等用户点刷新
        pack(); // 按内容自适应尺寸
        setLocationRelativeTo(owner); // 相对父窗口居中
    }

    /**
     * 搭建对话框内容：顶部说明 / 中部摘要 + 列表 / 底部按钮 + 状态，并绑定按钮监听。
     * 只被构造方法调用一次。
     */
    private JPanel buildContent() {
        // ── 第 1 步：外层 BorderLayout + 四周留白 ──
        JPanel root = new JPanel(new BorderLayout(8, 8));
        root.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));

        // ── 第 2 步：顶部说明（<html> 标签；路径要 escape()，防止 & < > 破坏标记）──
        JLabel intro = new JLabel("<html>扫描 " + escape(catalog.getComfyRoot() == null ? "" : catalog.getComfyRoot().toString())
            + " 下的 models/。目录指纹 = 路径 + 大小 + 修改时间；后台每 20 秒比一次，变了才通知。</html>");
        root.add(intro, BorderLayout.NORTH);

        // ── 第 3 步：中部 = 摘要行 + 等宽只读列表（套滚动 pane）──
        JPanel center = new JPanel(new BorderLayout(4, 4));
        center.add(summaryLabel, BorderLayout.NORTH);
        listArea.setEditable(false); // 只读展示，不允许编辑
        listArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12)); // 等宽字体：名字/大小/时间列对齐
        listArea.setLineWrap(false); // 长路径不折行，靠滚动 pane 横向滚动
        center.add(new JScrollPane(listArea), BorderLayout.CENTER);
        root.add(center, BorderLayout.CENTER);

        // ── 第 4 步：底部 = 按钮组（左）+ 状态行（中）──
        JPanel bottom = new JPanel(new BorderLayout(6, 0));
        JPanel buttons = new JPanel();
        buttons.add(refreshButton);
        buttons.add(closeButton);
        bottom.add(buttons, BorderLayout.WEST);
        bottom.add(statusLabel, BorderLayout.CENTER);
        root.add(bottom, BorderLayout.SOUTH);

        // ── 第 5 步：绑监听——刷新走后台扫描，关闭释放对话框 ──
        refreshButton.addActionListener(e -> refreshAsync());
        closeButton.addActionListener(e -> dispose());
        return root;
    }

    /**
     * 读当前快照渲染成文本：摘要行（总数/各类别数量/上次扫描时间）+ 按类别列表（名字/大小/mtime）。
     * 调用方：构造方法（打开时首显）与 refreshAsync 的 done()（扫描完成后重渲染）；都在 EDT 上跑。
     * 目录不可用且列表为空时，改为显示配置指引（settings.json / 环境变量）。
     */
    private void fill() {
        // ── 第 1 步：摘要行——总数 + 各类别数量 + 上次扫描时间；不可用时追加中文状态 ──
        int total = catalog.count();
        StringBuilder summary = new StringBuilder();
        summary.append("共 ").append(total).append(" 个模型  ·  ");
        for (ModelKind kind : ModelKind.values()) {
            summary.append(kind.getLabel()).append(" ").append(catalog.get(kind).size()).append("  ·  ");
        }
        summary.append("上次扫描 ").append(formatTime(catalog.lastScanTime()));
        if (!catalog.isAvailable()) {
            summary.append("  ｜  ").append(catalog.getStatus());
        }
        summaryLabel.setText(summary.toString());
        setTitle("本地模型库 · " + total + " 个模型"); // 标题栏也带总数

        // ── 第 2 步：不可用且空列表——不渲染列表，显示配置指引 ──
        if (!catalog.isAvailable() && catalog.count() == 0) {
            listArea.setText((catalog.getStatus() == null || catalog.getStatus().isBlank()
                ? "模型目录不可用。" : catalog.getStatus())
                + "\n\n请在 data/settings.json 里配置 comfyRoot（含 main.py 和 models/ 的 ComfyUI 根目录），"
                + "或设置环境变量 COMFYUI_ROOT，然后点「立即刷新模型库」。");
            return;
        }
        // ── 第 3 步：按类别渲染——displayName（正斜杠）+ 人类可读大小 + 修改时间 ──
        StringBuilder sb = new StringBuilder();
        for (ModelKind kind : ModelKind.values()) {
            var list = catalog.get(kind);
            sb.append("== ").append(kind.getLabel()).append("（").append(list.size()).append("）==\n");
            if (list.isEmpty()) {
                sb.append("  （空）\n");
            }
            for (ModelEntry entry : list) {
                sb.append("  ").append(entry.getDisplayName())
                    .append("   ").append(sizeText(entry.getSize()))
                    .append("   ").append(formatTime(entry.getMtime()))
                    .append('\n');
            }
            sb.append('\n');
        }
        listArea.setText(sb.toString());
        listArea.setCaretPosition(0); // setText 后光标默认在末尾，拨回开头让视图从头显示
    }

    /**
     * 「立即刷新模型库」按钮回调：禁用按钮 → SwingWorker 后台扫磁盘 → done() 回 EDT
     * 恢复按钮、把结果写进状态行并 fill() 重渲染。扫描可能耗时数秒，绝不能放在 EDT 上做。
     */
    private void refreshAsync() {
        refreshButton.setEnabled(false); // 扫描期间防重复点击
        statusLabel.setText("正在扫描磁盘…");
        new SwingWorker<ChangeSummary, Void>() {
            @Override
            protected ChangeSummary doInBackground() {
                // 后台线程：优先走刷新服务（串行锁 + 监听器通知）；refresh 为 null 时退回直接扫目录
                return refresh == null ? catalog.refresh() : refresh.refreshNow();
            }

            @Override
            protected void done() {
                // SwingWorker 保证 done() 在 EDT 执行：这里可以安全改 Swing 组件
                refreshButton.setEnabled(true);
                try {
                    ChangeSummary summary = get(); // 取后台结果；可能抛 ExecutionException/InterruptedException
                    String msg;
                    // 四种分支：null / 失败 / 无变化 / 有变化，各给一句中文状态
                    if (summary == null) {
                        msg = "刷新完成";
                    } else if (summary.isFailed()) {
                        msg = "扫描失败（保留上一次快照）：" + summary.getError();
                    } else if (!summary.hasChanges()) {
                        msg = "扫描完成：没有变化";
                    } else {
                        msg = "已更新：新增 " + summary.getAddedCount() + "，删除 " + summary.getRemovedCount()
                            + "，修改 " + summary.getChangedCount();
                    }
                    statusLabel.setText(msg);
                } catch (Exception ex) {
                    statusLabel.setText("刷新失败：" + ex.getMessage());
                }
                fill(); // 用最新快照重渲染摘要与列表
            }
        }.execute(); // 提交执行（SwingWorker 内部调度后台线程）
    }

    /** epoch 毫秒 → 本地时区的 yyyy-MM-dd HH:mm:ss；<=0（从未扫描）显示 "-"。 */
    private static String formatTime(long epochMillis) {
        if (epochMillis <= 0) {
            return "-";
        }
        return DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
            .withZone(ZoneId.systemDefault())
            .format(Instant.ofEpochMilli(epochMillis));
    }

    /** 字节数 → 人类可读的 B/KB/MB/GB（1024 进制）；模型文件动辄 GB 级，保留两位小数。 */
    private static String sizeText(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024) {
            return String.format("%.1f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024) {
            return String.format("%.1f MB", mb);
        }
        return String.format("%.2f GB", mb / 1024.0);
    }

    /** HTML 转义（& < >）：路径要放进 <html> 标签，不转义会破坏标记；null 返回空串。 */
    private static String escape(String text) {
        return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
