package animlite.ui.gui;

import animlite.service.PolishResult;
import animlite.service.PromptPolishService;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.util.function.Consumer;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingWorker;

/**
 * ═══ 模块 9 · 词库与润色 ═══
 *
 * 【一句话】LLM 润色的交互界面：草稿 → 后台线程调服务 → 展示建议/diff/说明 →
 *           用户点「采用建议并返回」才把建议写回主窗口创作词；全程不自动提交、不改身份。
 * 【主流程位置】上游：MainFrame（模块 11）的「润色」菜单/按钮 new 本对话框，传入当前创作词
 *              作初始草稿和 onAccept 回调；下游：PromptPolishService#polish（HTTP 调 LLM），
 *              结果 PolishResult 在此渲染，采用后经回调写回 MainFrame 的创作词输入框。
 * 【课程知识点】Swing 线程纪律（网络在 SwingWorker.doInBackground 工作线程，UI 更新只在
 *              done()/EDT）、模态对话框、Consumer 回调、busy 标志防重入、HTML JLabel 转义。
 * 【建议读法】startPolish()（后台线程怎么起、按钮怎么锁）→ showResult()（三种状态怎么渲染）
 *              → acceptSuggestion()（唯一的写回出口）→ buildContent()（界面骨架）。
 *
 * <p>提示词润色对话框（LLM）。</p>
 *
 * <p>流程：草稿 → [开始润色]（后台线程调 PromptPolishService）→ 看建议 → [采用建议并返回] / [放弃]。
 * 采用后只回调主窗口去改「创作词」，不自动提交出图；角色身份块来自 refcard，从来没进模型。
 * Swing 线程模型：网络在 SwingWorker.doInBackground，UI 更新只在 done()（EDT）里做。</p>
 */
public class PromptPolishDialog extends JDialog {

    private static final long serialVersionUID = 1L;

    // ── 依赖（构造时注入）──
    private final PromptPolishService service;   // 润色服务：polish() 是唯一业务调用
    private final Consumer<String> onAccept;     // 「采用」回调：主窗口拿建议文本写回创作词框

    // ── 界面组件 ──
    private final JTextArea draftArea = new JTextArea(5, 62);    // 创作草稿（可编辑）
    private final JTextArea resultArea = new JTextArea(5, 62);   // 润色建议（只读，采用才生效）
    private final JTextArea notesArea = new JTextArea(2, 62);    // 模型说明 + 固定提醒（只读）
    private final JLabel modelStatusLabel = new JLabel(" ");     // 顶部：当前润色模型/配置状态
    private final JLabel diffLabel = new JLabel(" ");            // 新增/替换标签 diff（HTML 渲染）
    private final JLabel statusLabel = new JLabel(" ");          // 底部状态行：进度/成功/失败原因
    private final JButton polishButton = new JButton("开始润色");
    private final JButton acceptButton = new JButton("采用建议并返回");
    private final JButton clearButton = new JButton("清空草稿");
    private final JButton closeButton = new JButton("放弃并关闭");

    private PolishResult current;   // 最近一次结果；「采用」只认它且必须 isSuccess
    private boolean busy;           // 润色进行中标志：防重复点击（只在 EDT 读写，无需 volatile）

    /**
     * 建对话框。调用方：MainFrame 打开润色时 new 一次。
     * APPLICATION_MODAL 模态；initialDraft 带入当前创作词；onAccept 为 null 给空实现兜底。
     * 初始「采用」禁用——必须先成功润色一次才允许写回。
     */
    public PromptPolishDialog(Window owner, PromptPolishService service, String initialDraft,
                              Consumer<String> onAccept) {
        super(owner, "提示词润色（LLM）", ModalityType.APPLICATION_MODAL);
        this.service = service;
        this.onAccept = onAccept == null ? s -> { } : onAccept;

        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setContentPane(buildContent());
        if (initialDraft != null) {
            draftArea.setText(initialDraft);
            draftArea.setCaretPosition(draftArea.getText().length()); // 光标置末尾，接着写
        }
        refreshModelStatus();
        setAcceptEnabled(false);
        pack();
        setMinimumSize(getSize());       // pack 后的尺寸作下限，防止缩到看不清
        setLocationRelativeTo(owner);
        draftArea.requestFocusInWindow();
    }

    /**
     * 组装界面：顶部说明（身份边界/不自动提交）→ GridBag 表单
     * （模型状态 / 草稿区 / 按钮排 / 建议区 / diff / 说明区 / 状态行）。只被构造器调用。
     */
    private JPanel buildContent() {
        JPanel root = new JPanel(new BorderLayout(8, 8));
        root.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));

        // HTML JLabel：把本模块的两条铁律（只润色创作层、不自动提交）写在用户眼前
        JLabel intro = new JLabel("<html>把简短的创作草稿（中文或英文）扩写成英文 Danbooru 风格标签建议。"
            + "<br>只润色「创作词」这一层：动作 / 表情 / 构图 / 光照 / 场景；<b>角色身份块来自 refcard，不会也不允许被改写</b>。"
            + "<br>采用前请核对建议，不会自动提交出图。</html>");
        root.add(intro, BorderLayout.NORTH);

        JPanel form = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(3, 4, 3, 4);
        c.gridx = 0;
        c.gridy = 0;
        c.weightx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.gridwidth = 2; // 跨两列：整行组件用

        modelStatusLabel.setFont(modelStatusLabel.getFont().deriveFont(Font.PLAIN, 12f)); // 小一号字
        form.add(modelStatusLabel, c);

        // ── 草稿行：左标签 + 右多行输入（等宽字体便于看标签串）──
        c.gridy++;
        c.gridwidth = 1;
        c.weightx = 0;
        c.anchor = GridBagConstraints.WEST;
        form.add(new JLabel("创作草稿"), c);
        c.gridx = 1;
        c.weightx = 1;
        c.fill = GridBagConstraints.BOTH;

        draftArea.setLineWrap(true);
        draftArea.setWrapStyleWord(true);
        draftArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
        JScrollPane draftScroll = new JScrollPane(draftArea);
        draftScroll.setBorder(BorderFactory.createTitledBorder("例如：看向观众，暖光，轻轻微笑"));
        form.add(draftScroll, c);

        // ── 按钮排：开始润色 / 采用 / 清空 / 放弃 ──
        c.gridy++;
        c.gridx = 0;
        c.gridwidth = 2;
        c.weightx = 1;
        c.fill = GridBagConstraints.NONE;
        c.anchor = GridBagConstraints.WEST;
        JPanel buttons = new JPanel();
        buttons.add(polishButton);
        buttons.add(acceptButton);
        buttons.add(clearButton);
        buttons.add(closeButton);
        form.add(buttons, c);

        // ── 建议区：只读——用户不能在这里改建议，要改就改草稿重新润色 ──
        c.gridy++;
        c.fill = GridBagConstraints.BOTH;
        resultArea.setEditable(false);
        resultArea.setLineWrap(true);
        resultArea.setWrapStyleWord(true);
        resultArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
        JScrollPane resultScroll = new JScrollPane(resultArea);
        resultScroll.setBorder(BorderFactory.createTitledBorder("润色建议（只读；点「采用」才会写回创作词）"));
        form.add(resultScroll, c);

        // ── diff 行：新增/替换标签统计（灰色小字）──
        c.gridy++;
        c.fill = GridBagConstraints.HORIZONTAL;
        diffLabel.setForeground(new Color(0x555555));
        form.add(diffLabel, c);

        // ── 说明区：模型 notes + 固定 warnings（只读）──
        c.gridy++;
        c.fill = GridBagConstraints.BOTH;
        notesArea.setEditable(false);
        notesArea.setLineWrap(true);
        notesArea.setWrapStyleWord(true);
        JScrollPane notesScroll = new JScrollPane(notesArea);
        notesScroll.setBorder(BorderFactory.createTitledBorder("模型说明 / 提示"));
        form.add(notesScroll, c);

        // ── 状态行：进度/结果/错误原因，颜色区分 ──
        c.gridy++;
        c.fill = GridBagConstraints.HORIZONTAL;
        statusLabel.setBorder(BorderFactory.createEmptyBorder(4, 0, 0, 0));
        form.add(statusLabel, c);
        root.add(form, BorderLayout.CENTER);

        polishButton.addActionListener(e -> startPolish());
        acceptButton.addActionListener(e -> acceptSuggestion());
        clearButton.addActionListener(e -> {
            draftArea.setText("");
            draftArea.requestFocusInWindow();
        });
        closeButton.addActionListener(e -> dispose()); // 放弃：直接关，什么都不写回
        return root;
    }

    /** 刷新顶部模型状态：已配置绿字「准备就绪」，未配置橙字并给出配置指引（key 不进 git）。 */
    private void refreshModelStatus() {
        modelStatusLabel.setText("润色模型：" + service.status());
        if (!service.isAvailable()) {
            modelStatusLabel.setForeground(new Color(0xB25B00));
            setStatus("未配置 LLM：编辑 data/settings.json 的 llm，或设置 ANIMLITE_LLM_* 环境变量后重启。"
                + "仓库里只有 settings.example.json，key 不进 git。", new Color(0xB25B00));
        } else {
            modelStatusLabel.setForeground(new Color(0x2F6B3A));
            setStatus("准备就绪。第一次调用可能需要几秒到几十秒。", new Color(0x555555));
        }
    }

    /**
     * 开始润色：SwingWorker.doInBackground 调 PromptPolishService（网络，不在 EDT），
     * done() 回到 EDT 再把结果交给 showResult。期间禁用按钮、清空上次结果。
     */
    private void startPolish() {
        // ── 前置检查（EDT）：busy 防重入；空草稿就地提示，不起线程 ──
        if (busy) {
            return;
        }
        String draft = draftArea.getText() == null ? "" : draftArea.getText().trim();
        if (draft.isEmpty()) {
            setStatus("草稿为空：先写一点动作、表情或场景，再点润色。", new Color(0xB25B00));
            return;
        }
        // ── 进入忙碌态：锁按钮、清旧结果，避免用户拿上一次的建议误点「采用」──
        busy = true;
        current = null;
        polishButton.setEnabled(false);
        clearButton.setEnabled(false);
        setAcceptEnabled(false);
        resultArea.setText("");
        notesArea.setText("");
        diffLabel.setText(" ");
        setStatus("正在调用 " + service.getConfig().getModel() + " 润色…（后台线程，界面不会卡住）", new Color(0x555555));

        // SwingWorker<结果类型, 中间发布类型>：本例不需要进度条，中间类型给 Void
        SwingWorker<PolishResult, Void> worker = new SwingWorker<>() {
            @Override
            protected PolishResult doInBackground() {
                // 工作线程：同步 HTTP 可能阻塞几十秒，但不在 EDT，窗口照常响应
                return service.polish(draft);
            }

            @Override
            protected void done() {
                // done() 由 Swing 保证在 EDT 回调：这里才能安全碰按钮/文本域
                busy = false;
                polishButton.setEnabled(true);
                clearButton.setEnabled(true);
                PolishResult result;
                try {
                    result = get(); // get() 取 doInBackground 的返回值（此刻已完成，不阻塞）
                } catch (Exception ex) {
                    // doInBackground 抛异常会被包进 ExecutionException：兜底成 ERROR 结果
                    result = PolishResult.error(draft, "润色任务异常：" + ex.getMessage());
                }
                showResult(result);
            }
        };
        worker.execute(); // 提交到 SwingWorker 线程池，立刻返回（EDT 不被占用）
    }

    /**
     * 展示一次润色结果：成功 → 建议文本 + 模型说明 + 新增/移除标签 diff + 启用「采用」；
     * 被拦截 / 失败 → 只显示原因，不启用「采用」。
     */
    private void showResult(PolishResult result) {
        current = result; // 记下本次结果：「采用」只认它
        if (result == null) {
            setStatus("没有收到结果。", new Color(0xB00020));
            setAcceptEnabled(false);
            return;
        }
        if (result.isSuccess()) {
            // ── 成功分支：建议 + 说明 + diff 全量展示，解锁「采用」──
            resultArea.setText(result.getSuggestion());
            resultArea.setCaretPosition(0);
            StringBuilder notes = new StringBuilder();
            if (!result.getNotes().isBlank()) {
                notes.append("模型说明：").append(result.getNotes()).append("\n\n");
            }
            for (String warning : result.getWarnings()) {
                notes.append("· ").append(warning).append('\n'); // 身份边界/不自动提交两条固定提醒
            }
            notesArea.setText(notes.toString().trim());
            notesArea.setCaretPosition(0);

            // diff 摘要：新增 N 个（列出来）｜替换掉 M 个原标签（列出来）
            StringBuilder diff = new StringBuilder("新增 " + result.getAddedTags().size() + " 个标签");
            if (!result.getAddedTags().isEmpty()) {
                diff.append("：").append(String.join(", ", result.getAddedTags()));
            }
            if (!result.getRemovedTags().isEmpty()) {
                diff.append(" ｜ 替换掉 ").append(result.getRemovedTags().size()).append(" 个原标签：")
                    .append(String.join(", ", result.getRemovedTags()));
            }
            if (!result.getNegativeSuggestion().isBlank()) {
                diff.append("\n负面建议（本版不自动写入）：").append(result.getNegativeSuggestion());
            }
            // JLabel 走 HTML 渲染：先转义防标签注入，再把换行换成 <br>
            diffLabel.setText("<html>" + escapeHtml(diff.toString()).replace("\n", "<br>") + "</html>");
            setStatus("润色完成（模型 " + result.getModel() + "）。核对无误后点「采用建议并返回」。", new Color(0x2F6B3A));
            setAcceptEnabled(true);
        } else if (result.isRejected()) {
            // ── 拦截分支：红字原因，清说明/diff，「采用」保持禁用 ──
            notesArea.setText("");
            diffLabel.setText(" ");
            setStatus("已拦截：" + result.getMessage(), new Color(0xB00020));
            setAcceptEnabled(false);
        } else {
            // ── 失败分支（ERROR）：同样只给原因，不给可采用的内容 ──
            notesArea.setText("");
            diffLabel.setText(" ");
            setStatus("润色失败：" + result.getMessage(), new Color(0xB00020));
            setAcceptEnabled(false);
        }
    }

    /** 只有用户点「采用建议并返回」才把建议交给主窗口写回「创作词」；只写文本框，不提交。 */
    private void acceptSuggestion() {
        // 双保险：没有结果或结果非 OK 一律不写回（按钮禁用之外再挡一层）
        if (current == null || !current.isSuccess()) {
            return;
        }
        onAccept.accept(current.getSuggestion()); // 回调进 MainFrame：覆盖创作词输入框文本
        dispose();                                // 写完即关，回到主窗口继续预览/提交决策
    }

    /** 「采用」按钮启停的唯一入口（初始化/忙碌/结果展示都经它，语义集中）。 */
    private void setAcceptEnabled(boolean enabled) {
        acceptButton.setEnabled(enabled);
    }

    /** 底部状态行：文案 + 颜色一起设（绿=成功、橙=警示、红=失败、灰=进行中）。 */
    private void setStatus(String text, Color color) {
        statusLabel.setText(text);
        statusLabel.setForeground(color);
    }

    /** HTML 转义三件套：& < >（顺序必须先 &，否则二次转义）；diff 文本进 JLabel 前必过它。 */
    private static String escapeHtml(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}