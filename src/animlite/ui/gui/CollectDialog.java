package animlite.ui.gui;

import animlite.backend.AnimaClient;
import animlite.exception.BackendException;
import animlite.model.CollectTask;
import animlite.service.CharacterRepository;
import animlite.service.CollectService;
import animlite.service.LibrarySync;

import java.awt.BorderLayout;
import java.awt.Frame;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.nio.file.Path;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;

/**
 * 采集新角色对话框（Swing）：只调用 Anima 采集后端的 HTTP API。
 *
 * 流程：填名字/作品 → 发起采集（POST /api/collect）→ 后台轮询任务 → 显示 verify 摘要 →
 *       用户点「确认入库（暂时）」→ POST confirm（finalize=false）→ 用 Node 导出脚本刷新角色库快照 →
 *       通知主窗口 reload 角色库。
 *
 * 注意：Swing 更新都在 EDT；网络/轮询/导出在后台线程；没有在 EDT 里 sleep。
 */
public class CollectDialog extends JDialog {

    private static final long serialVersionUID = 1L;

    private final CharacterRepository cards;
    private final Path root;
    private final Path animaRoot;
    private final Runnable onLibraryChanged;
    private final AnimaClient client;
    private final CollectService service;

    private final JTextField nameField = new JTextField("fern", 18);
    private final JTextField seriesField = new JTextField("sousou_no_frieren", 18);
    private final JTextField jpField = new JTextField("", 18);
    private final JLabel statusLabel = new JLabel("就绪");
    private final JTextArea reportArea = new JTextArea(16, 72);
    private final JButton startButton = new JButton("开始采集");
    private final JButton confirmButton = new JButton("确认入库（暂时）");
    private final JButton closeButton = new JButton("关闭");

    private String taskId;
    private CollectTask currentTask;

    public CollectDialog(Frame owner, CharacterRepository cards, Path root, Path animaRoot,
                         String animaUrl, Runnable onLibraryChanged) {
        super(owner, "采集新角色（调用 Anima 采集后端）", true);
        this.cards = cards;
        this.root = root;
        this.animaRoot = animaRoot;
        this.onLibraryChanged = onLibraryChanged;
        this.client = new AnimaClient(animaUrl);
        this.service = new CollectService(client);

        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setContentPane(buildContent());
        pack();
        setLocationRelativeTo(owner);
        SwingUtilities.invokeLater(this::checkBackend);
    }

    private JPanel buildContent() {
        JPanel rootPanel = new JPanel(new BorderLayout(8, 8));
        rootPanel.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));

        JPanel form = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(3, 4, 3, 4);
        c.anchor = GridBagConstraints.WEST;
        c.gridy = 0;
        c.gridx = 0;
        form.add(new JLabel("角色名（中/英）"), c);
        c.gridx = 1;
        form.add(nameField, c);
        c.gridx = 2;
        form.add(new JLabel("作品 slug"), c);
        c.gridx = 3;
        form.add(seriesField, c);
        c.gridx = 4;
        form.add(new JLabel("日文名（可选）"), c);
        c.gridx = 5;
        form.add(jpField, c);
        c.gridx = 0;
        c.gridy = 1;
        c.gridwidth = 6;
        JLabel hint = new JLabel("说明：Java 只发起采集 / 轮询 / 确认；采集、验证、落库都在 Anima 后端（: " + client.getBaseUrl() + "）。");
        hint.setForeground(new java.awt.Color(0x555555));
        form.add(hint, c);

        statusLabel.setBorder(BorderFactory.createEmptyBorder(6, 2, 0, 2));
        statusLabel.setText("就绪（正在检查 Anima 后端…）");

        reportArea.setEditable(false);
        reportArea.setLineWrap(true);
        reportArea.setWrapStyleWord(true);
        reportArea.setText("还没有采集任务。\n\n填好角色名 / 作品后点「开始采集」。\n"
            + "需要 Anima 大项目的 backend 在运行（默认 http://127.0.0.1:8000）。\n"
            + "已在库的角色会直接返回 already_in_library，不会重复创建任务。\n");
        JScrollPane reportScroll = new JScrollPane(reportArea);
        reportScroll.setBorder(BorderFactory.createTitledBorder("采集任务 / verify 摘要"));

        JPanel buttons = new JPanel();
        confirmButton.setEnabled(false);
        buttons.add(startButton);
        buttons.add(confirmButton);
        buttons.add(closeButton);

        JPanel top = new JPanel(new BorderLayout());
        top.add(form, BorderLayout.NORTH);
        top.add(statusLabel, BorderLayout.SOUTH);

        rootPanel.add(top, BorderLayout.NORTH);
        rootPanel.add(reportScroll, BorderLayout.CENTER);
        rootPanel.add(buttons, BorderLayout.SOUTH);

        startButton.addActionListener(e -> startCollect());
        confirmButton.addActionListener(e -> confirmIntake());
        closeButton.addActionListener(e -> dispose());
        return rootPanel;
    }

    private void checkBackend() {
        new Thread(() -> {
            boolean ok = client.isAvailable();
            SwingUtilities.invokeLater(() -> {
                if (ok) {
                    statusLabel.setText("Anima 后端在线：" + client.getBaseUrl());
                } else {
                    statusLabel.setText("Anima 后端离线：" + client.getBaseUrl() + "（可浏览本地快照；采集需先启动 Anima backend）");
                }
            });
        }, "anima-collect-ping").start();
    }

    private void startCollect() {
        String name = nameField.getText().trim();
        if (name.isEmpty()) {
            JOptionPane.showMessageDialog(this, "角色名不能为空", "提示", JOptionPane.WARNING_MESSAGE);
            return;
        }
        startButton.setEnabled(false);
        confirmButton.setEnabled(false);
        statusLabel.setText("正在向 Anima 请求创建采集任务…");
        String series = seriesField.getText().trim();
        String jp = jpField.getText().trim();

        new Thread(() -> {
            try {
                AnimaClient.StartResult result = client.startCollect(name, series, jp);
                SwingUtilities.invokeLater(() -> handleStart(result));
            } catch (BackendException e) {
                SwingUtilities.invokeLater(() -> {
                    statusLabel.setText("发起采集失败");
                    appendReport("\n发起采集失败：\n" + e.getMessage() + "\n");
                    startButton.setEnabled(true);
                });
            }
        }, "anima-collect-start").start();
    }

    private void handleStart(AnimaClient.StartResult result) {
        if (result.isAlreadyInLibrary()) {
            statusLabel.setText("角色已在库（未创建新任务）");
            appendReport("\n" + (result.getNote().isBlank()
                ? "角色已在库，无需重复采集。" : result.getNote())
                + "\n角色：" + result.getCharacter() + "　作品：" + result.getSeries()
                + "\n请关闭本窗口，在角色库里搜索并打开它的 refcard。\n");
            startButton.setEnabled(true);
            return;
        }
        if (result.getTaskId() == null || result.getTaskId().isBlank()) {
            statusLabel.setText("后端没有返回 task_id");
            appendReport("\n后端响应异常：status=" + result.getStatus() + "\n");
            startButton.setEnabled(true);
            return;
        }
        taskId = result.getTaskId();
        statusLabel.setText("采集任务已创建：" + taskId + "（后台轮询中…）");
        appendReport("\n任务已创建：task_id = " + taskId
            + "\n角色：" + result.getCharacter() + "　作品：" + result.getSeries()
            + "\n正在轮询 /api/collect/tasks/{id}（每 3 秒；通常 1–3 分钟出草稿）…\n");
        service.watch(taskId, new CollectService.Listener() {
            @Override
            public void onTask(CollectTask task) {
                SwingUtilities.invokeLater(() -> renderTask(task));
            }

            @Override
            public void onError(String message) {
                SwingUtilities.invokeLater(() -> {
                    statusLabel.setText("轮询失败/超时：" + message);
                    appendReport("\n轮询失败：" + message + "\n");
                    startButton.setEnabled(true);
                });
            }
        });
    }

    private void renderTask(CollectTask task) {
        currentTask = task;
        statusLabel.setText(task.getStatusLabel() + " · " + task.getTaskId());
        StringBuilder sb = new StringBuilder();
        sb.append("任务：").append(task.getTaskId()).append('\n');
        sb.append("角色：").append(task.getCharacter()).append("　作品：").append(task.getSeries()).append('\n');
        sb.append("状态：").append(task.getStatus()).append("（").append(task.getStatusLabel()).append("）\n");
        if (!task.getProgressText().isBlank()) {
            sb.append("四源进度：").append(task.getProgressText()).append('\n');
        }
        if (!task.getError().isBlank()) {
            sb.append("错误：").append(task.getError()).append('\n');
        }
        sb.append("验证摘要：confirmed=").append(task.getConfirmed())
            .append("　tentative=").append(task.getTentative())
            .append("　blank=").append(task.getBlank())
            .append("　conflicts=").append(task.getConflicts()).append('\n');
        if (!task.getTentativeItems().isEmpty()) {
            sb.append("待定项：").append(String.join(", ", task.getTentativeItems())).append('\n');
        }
        if (!task.getConflictItems().isEmpty()) {
            sb.append("冲突项：").append(String.join(", ", task.getConflictItems())).append('\n');
        }
        if (!task.getDraftFiles().isEmpty()) {
            sb.append("草稿文件：").append(String.join(", ", task.getDraftFiles())).append('\n');
        }
        sb.append('\n');
        if (task.isAwaitingConfirmation()) {
            sb.append("→ 草稿已就绪。确认摘要后，可点「确认入库（暂时）」；\n");
            sb.append("   入库后仍是 deployed_tentative（可回改），不是正式定稿。\n");
        } else if (task.isDeployedTentative()) {
            sb.append("→ 已暂时入库，可到角色库里搜索并使用它的 refcard。\n");
        } else if ("failed".equals(task.getStatus())) {
            sb.append("→ 任务失败。请回 Anima 采集页或联系 Anima 侧处理。\n");
        }
        reportArea.setText(sb.toString());
        reportArea.setCaretPosition(0);
        confirmButton.setEnabled(task.isAwaitingConfirmation());
        if (task.isTerminal()) {
            startButton.setEnabled(true);
        }
    }

    private void confirmIntake() {
        if (taskId == null) {
            return;
        }
        confirmButton.setEnabled(false);
        statusLabel.setText("正在确认入库（暂时）…");
        new Thread(() -> {
            try {
                String resultStatus = client.confirm(taskId, "AnimaLite GUI：暂时入库（finalize=false）");
                LibrarySync.Result sync = LibrarySync.run(root, animaRoot);
                SwingUtilities.invokeLater(() -> {
                    statusLabel.setText(sync.isOk()
                        ? "已入库（暂时）：" + resultStatus + " · 角色库快照已刷新"
                        : "已入库（暂时）：" + resultStatus + " · 但快照刷新失败");
                    appendReport("\n—— 确认结果 ——\nstatus = " + resultStatus
                        + "\n快照导出：" + (sync.isOk() ? "成功" : "失败") + "\n"
                        + sync.getOutput() + "\n");
                    if (sync.isOk() && onLibraryChanged != null) {
                        onLibraryChanged.run();
                    } else if (!sync.isOk()) {
                        appendReport("\n请手动运行 sync_library.bat（或 tools/sync_anima_library.js）后重新加载角色库。\n");
                    }
                    startButton.setEnabled(true);
                    service.stop();
                });
            } catch (BackendException e) {
                SwingUtilities.invokeLater(() -> {
                    statusLabel.setText("确认入库失败");
                    appendReport("\n确认入库失败：\n" + e.getMessage() + "\n");
                    confirmButton.setEnabled(currentTask != null && currentTask.isAwaitingConfirmation());
                });
            }
        }, "anima-collect-confirm").start();
    }

    private void appendReport(String text) {
        reportArea.append(text);
        reportArea.setCaretPosition(reportArea.getDocument().getLength());
    }

    @Override
    public void dispose() {
        service.close();
        super.dispose();
    }
}
