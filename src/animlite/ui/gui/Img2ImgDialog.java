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
 * 图生图设置：选一张底图 + 手选 denoise。
 *
 * 原理（与文生图共用同一套采样链）：底图 → LoadImage → VAEEncode 转成 latent →
 * KSampler 用 denoise &lt; 1 在 latent 上重绘 → VAEDecode。denoise 越小越接近原图；1.0 相当于文生图。
 * 对话框只负责收集选择；复制底图到 ComfyUI/input、切换节点由 MainFrame 做。
 */
public final class Img2ImgDialog extends JDialog {

    private static final long serialVersionUID = 1L;

    /** source 为空且 restore=true 表示“恢复文生图”。 */
    public record Choice(Path source, double denoise, boolean restore) {
    }

    private final FileNameExtensionFilter imageFilter =
        new FileNameExtensionFilter("图片 (*.png, *.jpg, *.jpeg, *.webp, *.bmp)", "png", "jpg", "jpeg", "webp", "bmp");
    private final JTextField fileField = new JTextField(32);
    private final JLabel previewLabel = new JLabel("尚未选择底图", JLabel.CENTER);
    private final JSpinner denoiseSpinner;
    private final JLabel denoiseHint = new JLabel(" ");
    private Path selectedFile;
    private Choice choice;

    private Img2ImgDialog(Window owner, Path projectRoot, double initialDenoise) {
        super(owner, "图生图设置（底图 → latent → 降噪重绘）", ModalityType.APPLICATION_MODAL);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);

        double start = Math.max(0.05, Math.min(1.0, initialDenoise > 0 ? initialDenoise : 0.55));
        SpinnerNumberModel model = new SpinnerNumberModel(start, 0.05, 1.0, 0.05);
        denoiseSpinner = new JSpinner(model);
        denoiseSpinner.setEditor(new JSpinner.NumberEditor(denoiseSpinner, "0.00"));
        denoiseSpinner.setPreferredSize(new Dimension(80, 26));

        JPanel root = new JPanel(new BorderLayout(8, 8));
        root.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));
        JLabel intro = new JLabel("<html>流程：底图 → <b>VAEEncode</b>（转 latent）→ <b>KSampler(denoise &lt; 1)</b> → VAEDecode。"
            + "<br>denoise 越小越接近原图；<b>1.00 等同于文生图</b>。底图会复制到 ComfyUI 的 input 目录。</html>");
        root.add(intro, BorderLayout.NORTH);

        JPanel center = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(4, 4, 4, 4);
        c.fill = GridBagConstraints.HORIZONTAL;
        c.gridx = 0;
        c.gridy = 0;
        c.weightx = 0;
        c.anchor = GridBagConstraints.WEST;
        center.add(new JLabel("底图"), c);
        c.gridx = 1;
        c.weightx = 1;
        center.add(fileField, c);
        fileField.setEditable(false);
        fileField.setToolTipText("点击右侧「选择底图…」；可选项目 out/ 里的已生成图或本机任意图片");
        c.gridx = 2;
        c.weightx = 0;
        JButton chooseButton = new JButton("选择底图…");
        chooseButton.addActionListener(e -> chooseFile(projectRoot));
        center.add(chooseButton, c);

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

        c.gridx = 0;
        c.gridy = 2;
        c.gridwidth = 3;
        c.weightx = 1;
        c.fill = GridBagConstraints.BOTH;
        c.weighty = 1;
        previewLabel.setPreferredSize(new Dimension(360, 300));
        previewLabel.setBorder(BorderFactory.createLineBorder(new Color(0xCCCCCC)));
        previewLabel.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
        previewLabel.setForeground(new Color(0x888888));
        center.add(previewLabel, c);
        root.add(center, BorderLayout.CENTER);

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

        ok.addActionListener(e -> confirm());
        restore.addActionListener(e -> {
            choice = new Choice(null, 0, true);
            dispose();
        });
        cancel.addActionListener(e -> dispose());
        denoiseSpinner.addChangeListener(e -> updateHint());

        updateHint();
        setContentPane(root);
        pack();
        setMinimumSize(new Dimension(620, 520));
        setLocationRelativeTo(owner);
    }

    /** 打开对话框；取消返回 null。 */
    public static Choice open(Window owner, Path projectRoot, double initialDenoise) {
        Img2ImgDialog dialog = new Img2ImgDialog(owner, projectRoot, initialDenoise);
        dialog.setVisible(true);
        return dialog.choice;
    }

    private void updateHint() {
        double d = ((Number) denoiseSpinner.getValue()).doubleValue();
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
        denoiseHint.setForeground(d >= 1.0 ? new Color(0xB25B00) : new Color(0x555555));
    }

    private void chooseFile(Path projectRoot) {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("选择图生图底图");
        chooser.setFileFilter(imageFilter);
        Path out = projectRoot.resolve("out");
        if (Files.isDirectory(out)) {
            chooser.setCurrentDirectory(out.toFile());
        }
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        File file = chooser.getSelectedFile();
        if (file == null) {
            return;
        }
        Path path = file.toPath().toAbsolutePath().normalize();
        try {
            if (!Files.isRegularFile(path)) {
                throw new IllegalArgumentException("文件不存在：" + path);
            }
            BufferedImage image = ImageIO.read(path.toFile());
            if (image == null) {
                throw new IllegalArgumentException("不是可读取的图片：" + path.getFileName());
            }
            selectedFile = path;
            fileField.setText(path.toString());
            fileField.setCaretPosition(0);
            double scale = Math.min(340.0 / image.getWidth(), 280.0 / image.getHeight());
            int w = Math.max(1, (int) Math.round(image.getWidth() * scale));
            int h = Math.max(1, (int) Math.round(image.getHeight() * scale));
            previewLabel.setText("");
            previewLabel.setIcon(new ImageIcon(
                image.getScaledInstance(w, h, java.awt.Image.SCALE_SMOOTH)));
        } catch (Exception e) {
            selectedFile = null;
            fileField.setText("");
            previewLabel.setIcon(null);
            previewLabel.setText("尚未选择底图");
            JOptionPane.showMessageDialog(this, "读取底图失败：" + e.getMessage(), "图生图",
                JOptionPane.ERROR_MESSAGE);
        }
    }

    private void confirm() {
        if (selectedFile == null || !Files.isRegularFile(selectedFile)) {
            JOptionPane.showMessageDialog(this, "请先选择一张底图。", "图生图", JOptionPane.WARNING_MESSAGE);
            return;
        }
        double denoise = ((Number) denoiseSpinner.getValue()).doubleValue();
        choice = new Choice(selectedFile, denoise, false);
        dispose();
    }
}
