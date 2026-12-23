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
 * 本地模型扫描结果（只读查看 + 手动刷新）。
 *
 * 数据来自 LocalModelCatalog（扫 disk，不走 /object_info），显示用 displayName（正斜杠）；
 * 提交给 ComfyUI 时要用 entry.getName()（Windows 反斜杠，根相对名）。
 */
public final class ModelCatalogDialog extends JDialog {

    private static final long serialVersionUID = 1L;

    private final LocalModelCatalog catalog;
    private final ModelRefreshService refresh;
    private final JLabel summaryLabel = new JLabel(" ");
    private final JTextArea listArea = new JTextArea(26, 90);
    private final JButton refreshButton = new JButton("立即刷新模型库");
    private final JButton closeButton = new JButton("关闭");
    private final JLabel statusLabel = new JLabel(" ");

    public ModelCatalogDialog(Frame owner, LocalModelCatalog catalog, ModelRefreshService refresh) {
        super(owner, "本地模型库（扫描 ComfyUI/models）", true);
        this.catalog = catalog;
        this.refresh = refresh;
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setContentPane(buildContent());
        fill();
        pack();
        setLocationRelativeTo(owner);
    }

    private JPanel buildContent() {
        JPanel root = new JPanel(new BorderLayout(8, 8));
        root.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));

        JLabel intro = new JLabel("<html>扫描 " + escape(catalog.getComfyRoot() == null ? "" : catalog.getComfyRoot().toString())
            + " 下的 models/。目录指纹 = 路径 + 大小 + 修改时间；后台每 20 秒比一次，变了才通知。</html>");
        root.add(intro, BorderLayout.NORTH);

        JPanel center = new JPanel(new BorderLayout(4, 4));
        center.add(summaryLabel, BorderLayout.NORTH);
        listArea.setEditable(false);
        listArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        listArea.setLineWrap(false);
        center.add(new JScrollPane(listArea), BorderLayout.CENTER);
        root.add(center, BorderLayout.CENTER);

        JPanel bottom = new JPanel(new BorderLayout(6, 0));
        JPanel buttons = new JPanel();
        buttons.add(refreshButton);
        buttons.add(closeButton);
        bottom.add(buttons, BorderLayout.WEST);
        bottom.add(statusLabel, BorderLayout.CENTER);
        root.add(bottom, BorderLayout.SOUTH);

        refreshButton.addActionListener(e -> refreshAsync());
        closeButton.addActionListener(e -> dispose());
        return root;
    }

    private void fill() {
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
        setTitle("本地模型库 · " + total + " 个模型");

        if (!catalog.isAvailable() && catalog.count() == 0) {
            listArea.setText((catalog.getStatus() == null || catalog.getStatus().isBlank()
                ? "模型目录不可用。" : catalog.getStatus())
                + "\n\n请在 data/settings.json 里配置 comfyRoot（含 main.py 和 models/ 的 ComfyUI 根目录），"
                + "或设置环境变量 COMFYUI_ROOT，然后点「立即刷新模型库」。");
            return;
        }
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
        listArea.setCaretPosition(0);
    }

    private void refreshAsync() {
        refreshButton.setEnabled(false);
        statusLabel.setText("正在扫描磁盘…");
        new SwingWorker<ChangeSummary, Void>() {
            @Override
            protected ChangeSummary doInBackground() {
                return refresh == null ? catalog.refresh() : refresh.refreshNow();
            }

            @Override
            protected void done() {
                refreshButton.setEnabled(true);
                try {
                    ChangeSummary summary = get();
                    String msg;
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
                fill();
            }
        }.execute();
    }

    private static String formatTime(long epochMillis) {
        if (epochMillis <= 0) {
            return "-";
        }
        return DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
            .withZone(ZoneId.systemDefault())
            .format(Instant.ofEpochMilli(epochMillis));
    }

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

    private static String escape(String text) {
        return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
