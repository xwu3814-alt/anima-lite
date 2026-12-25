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
 * 提示词润色对话框（LLM）。
 *
 * 流程：草稿 → [开始润色]（后台线程调 PromptPolishService）→ 看建议 → [采用建议并返回] / [放弃]。
 * 采用后只回调主窗口去改「创作词」，不自动提交出图；角色身份块来自 refcard，从来没进模型。
 * Swing 线程模型：网络在 SwingWorker.doInBackground，UI 更新只在 done()（EDT）里做。
 */
public class PromptPolishDialog extends JDialog {

    private static final long serialVersionUID = 1L;

    private final PromptPolishService service;
    private final Consumer<String> onAccept;

    private final JTextArea draftArea = new JTextArea(5, 62);
    private final JTextArea resultArea = new JTextArea(5, 62);
    private final JTextArea notesArea = new JTextArea(2, 62);
    private final JLabel modelStatusLabel = new JLabel(" ");
    private final JLabel diffLabel = new JLabel(" ");
    private final JLabel statusLabel = new JLabel(" ");
    private final JButton polishButton = new JButton("开始润色");
    private final JButton acceptButton = new JButton("采用建议并返回");
    private final JButton clearButton = new JButton("清空草稿");
    private final JButton closeButton = new JButton("放弃并关闭");

    private PolishResult current;
    private boolean busy;

    public PromptPolishDialog(Window owner, PromptPolishService service, String initialDraft,
                              Consumer<String> onAccept) {
        super(owner, "提示词润色（LLM）", ModalityType.APPLICATION_MODAL);
        this.service = service;
        this.onAccept = onAccept == null ? s -> { } : onAccept;

        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setContentPane(buildContent());
        if (initialDraft != null) {
            draftArea.setText(initialDraft);
            draftArea.setCaretPosition(draftArea.getText().length());
        }
        refreshModelStatus();
        setAcceptEnabled(false);
        pack();
        setMinimumSize(getSize());
        setLocationRelativeTo(owner);
        draftArea.requestFocusInWindow();
    }

    private JPanel buildContent() {
        JPanel root = new JPanel(new BorderLayout(8, 8));
        root.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));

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
        c.gridwidth = 2;

        modelStatusLabel.setFont(modelStatusLabel.getFont().deriveFont(Font.PLAIN, 12f));
        form.add(modelStatusLabel, c);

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

        c.gridy++;
        c.fill = GridBagConstraints.BOTH;
        resultArea.setEditable(false);
        resultArea.setLineWrap(true);
        resultArea.setWrapStyleWord(true);
        resultArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
        JScrollPane resultScroll = new JScrollPane(resultArea);
        resultScroll.setBorder(BorderFactory.createTitledBorder("润色建议（只读；点「采用」才会写回创作词）"));
        form.add(resultScroll, c);

        c.gridy++;
        c.fill = GridBagConstraints.HORIZONTAL;
        diffLabel.setForeground(new Color(0x555555));
        form.add(diffLabel, c);

        c.gridy++;
        c.fill = GridBagConstraints.BOTH;
        notesArea.setEditable(false);
        notesArea.setLineWrap(true);
        notesArea.setWrapStyleWord(true);
        JScrollPane notesScroll = new JScrollPane(notesArea);
        notesScroll.setBorder(BorderFactory.createTitledBorder("模型说明 / 提示"));
        form.add(notesScroll, c);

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
        closeButton.addActionListener(e -> dispose());
        return root;
    }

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
        if (busy) {
            return;
        }
        String draft = draftArea.getText() == null ? "" : draftArea.getText().trim();
        if (draft.isEmpty()) {
            setStatus("草稿为空：先写一点动作、表情或场景，再点润色。", new Color(0xB25B00));
            return;
        }
        busy = true;
        current = null;
        polishButton.setEnabled(false);
        clearButton.setEnabled(false);
        setAcceptEnabled(false);
        resultArea.setText("");
        notesArea.setText("");
        diffLabel.setText(" ");
        setStatus("正在调用 " + service.getConfig().getModel() + " 润色…（后台线程，界面不会卡住）", new Color(0x555555));

        SwingWorker<PolishResult, Void> worker = new SwingWorker<>() {
            @Override
            protected PolishResult doInBackground() {
                return service.polish(draft);
            }

            @Override
            protected void done() {
                busy = false;
                polishButton.setEnabled(true);
                clearButton.setEnabled(true);
                PolishResult result;
                try {
                    result = get();
                } catch (Exception ex) {
                    result = PolishResult.error(draft, "润色任务异常：" + ex.getMessage());
                }
                showResult(result);
            }
        };
        worker.execute();
    }

    /**
     * 展示一次润色结果：成功 → 建议文本 + 模型说明 + 新增/移除标签 diff + 启用「采用」；
     * 被拦截 / 失败 → 只显示原因，不启用「采用」。
     */
    private void showResult(PolishResult result) {
        current = result;
        if (result == null) {
            setStatus("没有收到结果。", new Color(0xB00020));
            setAcceptEnabled(false);
            return;
        }
        if (result.isSuccess()) {
            resultArea.setText(result.getSuggestion());
            resultArea.setCaretPosition(0);
            StringBuilder notes = new StringBuilder();
            if (!result.getNotes().isBlank()) {
                notes.append("模型说明：").append(result.getNotes()).append("\n\n");
            }
            for (String warning : result.getWarnings()) {
                notes.append("· ").append(warning).append('\n');
            }
            notesArea.setText(notes.toString().trim());
            notesArea.setCaretPosition(0);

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
            diffLabel.setText("<html>" + escapeHtml(diff.toString()).replace("\n", "<br>") + "</html>");
            setStatus("润色完成（模型 " + result.getModel() + "）。核对无误后点「采用建议并返回」。", new Color(0x2F6B3A));
            setAcceptEnabled(true);
        } else if (result.isRejected()) {
            notesArea.setText("");
            diffLabel.setText(" ");
            setStatus("已拦截：" + result.getMessage(), new Color(0xB00020));
            setAcceptEnabled(false);
        } else {
            notesArea.setText("");
            diffLabel.setText(" ");
            setStatus("润色失败：" + result.getMessage(), new Color(0xB00020));
            setAcceptEnabled(false);
        }
    }

    /** 只有用户点「采用建议并返回」才把建议交给主窗口写回「创作词」；只写文本框，不提交。 */
    private void acceptSuggestion() {
        if (current == null || !current.isSuccess()) {
            return;
        }
        onAccept.accept(current.getSuggestion());
        dispose();
    }

    private void setAcceptEnabled(boolean enabled) {
        acceptButton.setEnabled(enabled);
    }

    private void setStatus(String text, Color color) {
        statusLabel.setText(text);
        statusLabel.setForeground(color);
    }

    private static String escapeHtml(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
