package animlite.ui.gui;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.filechooser.FileNameExtensionFilter;

/**
 * ═══ 模块 11 · 界面 ═══
 *
 * 【一句话】图生图设置对话框：选一张底图 + 手选 denoise（重绘强度），把选择打包成
 *           Choice 记录返回；也提供「恢复文生图」出口。
 * 【主流程位置】MainFrame「出图模式 → 图生图设置…」调 open()，拿到 Choice 后由
 *              MainFrame 负责复制底图到 ComfyUI/input、切换节点（模块 6/7 的活）。
 *              本类只收集输入，不提交任务、不改工作流——对话框与业务分离的典型例子。
 * 【课程知识点】record 结果载体、模态对话框「阻塞-取值」模式（open 返回字段）、
 *              JFileChooser 文件选择、JSpinner + SpinnerNumberModel 数值微调器、
 *              GridBagLayout 网格约束布局、ChangeListener 实时联动提示。
 * 【建议读法】open()（三行看懂调用协议）→ 构造方法（UI 组装）→ confirm()/restore
 *              监听器（choice 字段的三种赋值路径）→ chooseFile()（选图与缩略图）。
 *
 * <p>原理（与文生图共用同一套采样链）：底图 → LoadImage → VAEEncode 转成 latent →
 * KSampler 用 denoise &lt; 1 在 latent 上重绘 → VAEDecode。denoise 越小越接近原图；1.0 相当于文生图。</p>
 */
public final class Img2ImgDialog extends JDialog {

    private static final long serialVersionUID = 1L; // Swing 组件可序列化，显式版本号避免警告

    /**
     * 用户选择的不可变结果载体（record 自动生成构造/getter/equals）。
     * source 为空且 restore=true 表示“恢复文生图”；取消则整个 Choice 为 null。
     * @param source  底图绝对路径（恢复文生图时为 null）
     * @param denoise 重绘强度 0.05~1.0（恢复时为 0，无意义）
     * @param restore true = 用户点了「恢复文生图」
     */
    public record Choice(Path source, double denoise, boolean restore) {
    }

    // ── UI 部件与状态 ──
    private final FileNameExtensionFilter imageFilter =
        new FileNameExtensionFilter("图片 (*.png, *.jpg, *.jpeg, *.webp, *.bmp)", "png", "jpg", "jpeg", "webp", "bmp"); // 文件选择器只显示图片
    private final JTextField fileField = new JTextField(32);       // 展示已选路径（只读，防手滑改坏）
    private final JLabel previewLabel = new JLabel("尚未选择底图", JLabel.CENTER); // 缩略图容器
    private final JSpinner denoiseSpinner;                          // denoise 微调器（构造里初始化）
    private final JLabel denoiseHint = new JLabel(" ");             // 强度档位中文提示，随 spinner 联动
    private Path selectedFile;   // 当前选中的底图；读图失败会清空
    private Choice choice;       // 最终结果：confirm/restore 赋值，取消保持 null——open() 靠它区分三种出口

    /**
     * 私有构造：完成全部 UI 组装与监听器绑定。外部只走静态 open()。
     * @param owner          父窗口，应用级模态
     * @param projectRoot    项目根目录，用于把文件选择器初始定位到 out/
     * @param initialDenoise 上次用的 denoise（<=0 视为未设置，用默认 0.55）
     */
    private Img2ImgDialog(Window owner, Path projectRoot, double initialDenoise) {
        super(owner, "图生图设置（底图 → latent → 降噪重绘）", ModalityType.APPLICATION_MODAL);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE); // 点 X 等同取消：choice 保持 null

        // ── 第 1 步：denoise 微调器 ──
        // 初值夹到 [0.05, 1.0]：0 会导致完全不动图，没有意义，下限设 0.05。
        double start = Math.max(0.05, Math.min(1.0, initialDenoise > 0 ? initialDenoise : 0.55));
        SpinnerNumberModel model = new SpinnerNumberModel(start, 0.05, 1.0, 0.05); // 当前值/下限/上限/步长
        denoiseSpinner = new JSpinner(model);
        denoiseSpinner.setEditor(new JSpinner.NumberEditor(denoiseSpinner, "0.00")); // 固定两位小数显示
        denoiseSpinner.setPreferredSize(new Dimension(80, 26));

        // ── 第 2 步：北区流程说明（HTML JLabel 支持换行/加粗）──
        JPanel root = new JPanel(new BorderLayout(8, 8));
        root.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));
        JLabel intro = new JLabel("<html>流程：底图 → <b>VAEEncode</b>（转 latent）→ <b>KSampler(denoise &lt; 1)</b> → VAEDecode。"
            + "<br>denoise 越小越接近原图；<b>1.00 等同于文生图</b>。底图会复制到 ComfyUI 的 input 目录。</html>");
        root.add(intro, BorderLayout.NORTH);

        // ── 第 3 步：中区表单（GridBagLayout：一个 c 约束对象反复改坐标复用）──
        JPanel center = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(4, 4, 4, 4);      // 每格四周留 4px
        c.fill = GridBagConstraints.HORIZONTAL; // 横向撑满格子
        // 第 0 行：底图标签 | 路径框（占满剩余宽度 weightx=1）| 选择按钮
        c.gridx = 0;
        c.gridy = 0;
        c.weightx = 0;
        c.anchor = GridBagConstraints.WEST;
        center.add(new JLabel("底图"), c);
        c.gridx = 1;
        c.weightx = 1;
        center.add(fileField, c);
        fileField.setEditable(false); // 路径只能经「选择底图…」写入，不允许手敲
        fileField.setToolTipText("点击右侧「选择底图…」；可选项目 out/ 里的已生成图或本机任意图片");
        c.gridx = 2;
        c.weightx = 0;
        JButton chooseButton = new JButton("选择底图…");
        chooseButton.addActionListener(e -> chooseFile(projectRoot)); // Lambda 捕获 projectRoot
        center.add(chooseButton, c);

        // 第 1 行：denoise 标签 | 微调器+档位提示（gridwidth=2 横跨两列）
        c.gridx = 0;
        c.gridy = 1;
        c.weightx = 0;
        center.add(new JLabel("降噪 denoise"), c);
        c.gridx = 1;
        c.gridwidth = 2;
        c.weightx = 1;
        JPanel denoisePanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        denoisePanel.add(denoiseSpinner);
        denoisePanel.add(denoiseHint);
        center.add(denoisePanel, c);

        // 第 2 行：底图缩略图预览区（跨 3 列，BOTH+weighty=1 吃掉全部纵向剩余空间）
        c.gridx = 0;
        c.gridy = 2;
        c.gridwidth = 3;
        c.weightx = 1;
        c.fill = GridBagConstraints.BOTH;
        c.weighty = 1;
        previewLabel.setPreferredSize(new Dimension(360, 300));
        previewLabel.setBorder(BorderFactory.createLineBorder(new Color(0xCCCCCC))); // 浅灰线框标出预览区
        previewLabel.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
        previewLabel.setForeground(new Color(0x888888)); // 「尚未选择底图」占位文字用灰色
        center.add(previewLabel, c);
        root.add(center, BorderLayout.CENTER);

        // ── 第 4 步：南区三个出口按钮 + 左侧说明 ──
        JPanel bottom = new JPanel(new BorderLayout(8, 0));
        JButton ok = new JButton("开始图生图");
        JButton restore = new JButton("恢复文生图");
        JButton cancel = new JButton("取消");
        JPanel buttons = new JPanel();
        buttons.add(ok);
        buttons.add(restore);
        buttons.add(cancel);
        bottom.add(buttons, BorderLayout.EAST);
        bottom.add(new JLabel("denoise 由你手选；提交前可随时改。"), BorderLayout.WEST);
        root.add(bottom, BorderLayout.SOUTH);

        // ── 第 5 步：监听器——choice 字段的三条赋值路径 ──
        ok.addActionListener(e -> confirm());          // 确认：校验后写 choice(source, denoise, false)
        restore.addActionListener(e -> {
            choice = new Choice(null, 0, true);        // 恢复文生图：source=null + restore=true
            dispose();
        });
        cancel.addActionListener(e -> dispose());      // 取消：不写 choice，保持 null
        denoiseSpinner.addChangeListener(e -> updateHint()); // 数值一变就刷新档位提示（实时联动）

        updateHint(); // 初始先刷一次提示
        setContentPane(root);
        pack();
        setMinimumSize(new Dimension(620, 520)); // 缩小有下限，保证表单和预览区可用
        setLocationRelativeTo(owner);
    }

    /**
     * 打开对话框并等用户做出选择（模态阻塞-取值模式的完整封装）。
     * 调用方：MainFrame 的「图生图设置…」菜单项。
     * @return 确认 → Choice(source, denoise, false)；恢复文生图 → Choice(null, 0, true)；
     *         取消/点 X → null
     */
    public static Choice open(Window owner, Path projectRoot, double initialDenoise) {
        Img2ImgDialog dialog = new Img2ImgDialog(owner, projectRoot, initialDenoise);
        dialog.setVisible(true); // APPLICATION_MODAL：阻塞在这里，直到某个监听器 dispose
        return dialog.choice;    // 窗口关了才走到这行，此时 choice 已被监听器写好（或仍为 null）
    }

    /** 按当前 denoise 值刷新档位提示文字；spinner 的 ChangeListener 和构造末尾调它。 */
    private void updateHint() {
        double d = ((Number) denoiseSpinner.getValue()).doubleValue(); // getValue 返回 Object，经 Number 转 double
        String hint;
        if (d <= 0.35) {
            hint = "改动很小（接近原图）";
        } else if (d < 0.8) {
            hint = "中等重绘";
        } else if (d < 1.0) {
            hint = "大幅重绘";
        } else {
            hint = "＝文生图";
        }
        denoiseHint.setText(hint);
        denoiseHint.setForeground(d >= 1.0 ? new Color(0xB25B00) : new Color(0x555555)); // 1.0 用橙色警示「等于没用底图」
    }

    /**
     * 「选择底图…」按钮回调：弹文件选择器 → 校验是图片 → 记住路径并显示缩略图。
     * 任何一步失败都清空已选状态并中文弹窗，绝不留下半新半旧的脏状态。
     */
    private void chooseFile(Path projectRoot) {
        // ── 第 1 步：配置并弹出文件选择器 ──
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("选择图生图底图");
        chooser.setFileFilter(imageFilter); // 只列图片扩展名
        Path out = projectRoot.resolve("out");
        if (Files.isDirectory(out)) {
            chooser.setCurrentDirectory(out.toFile()); // 初始定位到 out/：最常见的底图就是刚生成的图
        }
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            return; // 用户点了取消：什么都不动
        }
        File file = chooser.getSelectedFile();
        if (file == null) {
            return;
        }
        Path path = file.toPath().toAbsolutePath().normalize(); // 统一成绝对规范路径再存
        try {
            // ── 第 2 步：校验存在且 ImageIO 能解码 ──
            if (!Files.isRegularFile(path)) {
                throw new IllegalArgumentException("文件不存在：" + path);
            }
            BufferedImage image = ImageIO.read(path.toFile());
            if (image == null) { // 扩展名是图片但内容不是（改了后缀的文件）
                throw new IllegalArgumentException("不是可读取的图片：" + path.getFileName());
            }
            // ── 第 3 步：记路径、填文本框 ──
            selectedFile = path;
            fileField.setText(path.toString());
            fileField.setCaretPosition(0); // 长路径从头显示，别停在末尾只看到文件名
            // ── 第 4 步：等比缩到 340×280 以内做缩略图 ──
            double scale = Math.min(340.0 / image.getWidth(), 280.0 / image.getHeight());
            int w = Math.max(1, (int) Math.round(image.getWidth() * scale));
            int h = Math.max(1, (int) Math.round(image.getHeight() * scale));
            previewLabel.setText(""); // 清掉「尚未选择底图」占位文字，否则会叠在图上
            previewLabel.setIcon(new ImageIcon(
                image.getScaledInstance(w, h, java.awt.Image.SCALE_SMOOTH))); // 平滑缩放，缩略图不锯齿
        } catch (Exception e) {
            // 失败兜底：全部复位到「未选择」，防止旧图配新路径的错位状态
            selectedFile = null;
            fileField.setText("");
            previewLabel.setIcon(null);
            previewLabel.setText("尚未选择底图");
            JOptionPane.showMessageDialog(this, "读取底图失败：" + e.getMessage(), "图生图",
                JOptionPane.ERROR_MESSAGE);
        }
    }

    /**
     * 「开始图生图」按钮回调：没选底图就拦下（弹窗后留在对话框），
     * 选好了就把 路径+denoise 打包进 choice 并关窗，open() 随之返回。
     */
    private void confirm() {
        if (selectedFile == null || !Files.isRegularFile(selectedFile)) { // 二次确认文件还在（选完可能被删）
            JOptionPane.showMessageDialog(this, "请先选择一张底图。", "图生图", JOptionPane.WARNING_MESSAGE);
            return; // 不 dispose：让用户继续选
        }
        double denoise = ((Number) denoiseSpinner.getValue()).doubleValue();
        choice = new Choice(selectedFile, denoise, false);
        dispose(); // 关窗解除 open() 的阻塞
    }
}