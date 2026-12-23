package animlite.ui.gui;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Window;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;

/**
 * 图片预览：显示本项目 out/ 下的任务产物，或 data/previews 下的角色标准预览。
 * 只接受由程序内部传入的预览路径；任务产物会额外校验真实路径必须在 out/ 下。
 */
public final class ImagePreviewDialog extends JDialog {

    private static final long serialVersionUID = 1L;

    private ImagePreviewDialog(Window owner, BufferedImage image, String pathText, String metaText) {
        super(owner, "图片预览", ModalityType.APPLICATION_MODAL);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);

        JPanel root = new JPanel(new BorderLayout(8, 8));
        root.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));

        JLabel info = new JLabel("<html>" + escape(metaText) + "</html>");
        info.setToolTipText(pathText);
        root.add(info, BorderLayout.NORTH);
        root.add(new ImagePanel(image), BorderLayout.CENTER);

        JPanel bottom = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.RIGHT));
        JButton close = new JButton("关闭");
        close.addActionListener(e -> dispose());
        bottom.add(close);
        root.add(bottom, BorderLayout.SOUTH);

        setContentPane(root);
        setPreferredSize(new Dimension(900, 860));
        pack();
        setMinimumSize(new Dimension(460, 420));
        setLocationRelativeTo(owner);
    }

    /**
     * 校验路径并加载图片；只接受 projectRoot/out 下的真实文件。
     * 任何异常都用中文提示，不把堆栈抛给界面。
     */
    public static void show(Window owner, Path projectRoot, String outputPath) {
        if (outputPath == null || outputPath.isBlank()) {
            JOptionPane.showMessageDialog(owner, "这条任务还没有产物（可能尚未完成或失败了）。",
                "无法预览", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        Path outRoot = projectRoot.toAbsolutePath().normalize().resolve("out");
        Path file = Path.of(outputPath).toAbsolutePath().normalize();
        if (!file.startsWith(outRoot)) {
            JOptionPane.showMessageDialog(owner, "只允许预览本项目 out/ 目录下的任务产物。\n" + file,
                "无法预览", JOptionPane.WARNING_MESSAGE);
            return;
        }
        if (!Files.isRegularFile(file)) {
            JOptionPane.showMessageDialog(owner, "产物文件不存在：\n" + file,
                "无法预览", JOptionPane.WARNING_MESSAGE);
            return;
        }
        BufferedImage image;
        long size;
        try {
            // 防符号链接绕过：真实路径也必须在 out/ 里
            Path realOut = outRoot.toRealPath();
            Path realFile = file.toRealPath();
            if (!realFile.startsWith(realOut)) {
                JOptionPane.showMessageDialog(owner, "产物真实路径不在 out/ 目录内。",
                    "无法预览", JOptionPane.WARNING_MESSAGE);
                return;
            }
            size = Files.size(file);
            image = ImageIO.read(file.toFile());
        } catch (IOException | RuntimeException e) {
            JOptionPane.showMessageDialog(owner, "读取产物图片失败：" + e.getMessage(),
                "无法预览", JOptionPane.ERROR_MESSAGE);
            return;
        }
        if (image == null) {
            JOptionPane.showMessageDialog(owner, "这个文件不是可识别的图片：\n" + file,
                "无法预览", JOptionPane.WARNING_MESSAGE);
            return;
        }
        String meta = file.getFileName() + " · " + image.getWidth() + "×" + image.getHeight()
            + " · " + String.format("%.2f MB", size / 1024.0 / 1024.0);
        new ImagePreviewDialog(owner, image, file.toString(), meta).setVisible(true);
    }

    /** 角色标准预览（data/previews/ 里的缩略图）。调用方负责传入受控路径。 */
    public static void showFile(Window owner, Path imageFile, String caption) {
        if (imageFile == null || !Files.isRegularFile(imageFile)) {
            JOptionPane.showMessageDialog(owner, "这个角色暂无可显示的预览图。",
                "图片预览", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        try {
            BufferedImage image = ImageIO.read(imageFile.toFile());
            if (image == null) {
                JOptionPane.showMessageDialog(owner, "预览文件不是可识别的图片：\n" + imageFile,
                    "图片预览", JOptionPane.WARNING_MESSAGE);
                return;
            }
            long size = Files.size(imageFile);
            String name = caption == null || caption.isBlank() ? imageFile.getFileName().toString() : caption;
            String meta = escape(name) + " · " + image.getWidth() + "×" + image.getHeight()
                + " · " + String.format("%.2f MB", size / 1024.0 / 1024.0);
            new ImagePreviewDialog(owner, image, imageFile.toString(), meta).setVisible(true);
        } catch (IOException | RuntimeException e) {
            JOptionPane.showMessageDialog(owner, "读取预览图片失败：" + e.getMessage(),
                "图片预览", JOptionPane.ERROR_MESSAGE);
        }
    }

    private static String escape(String text) {
        return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** 自适应窗口大小的图片面板（保持比例、居中、不放大超过原图）。 */
    private static final class ImagePanel extends JPanel {
        private static final long serialVersionUID = 1L;
        private final transient BufferedImage image;

        ImagePanel(BufferedImage image) {
            this.image = image;
            setBackground(new Color(0x151515));
            setPreferredSize(new Dimension(760, 700));
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            if (image == null) {
                return;
            }
            int availW = Math.max(1, getWidth() - 16);
            int availH = Math.max(1, getHeight() - 16);
            double scale = Math.min((double) availW / image.getWidth(), (double) availH / image.getHeight());
            int drawW = Math.max(1, (int) Math.round(image.getWidth() * scale));
            int drawH = Math.max(1, (int) Math.round(image.getHeight() * scale));
            int x = (getWidth() - drawW) / 2;
            int y = (getHeight() - drawH) / 2;
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                g2.drawImage(image, x, y, drawW, drawH, null);
            } finally {
                g2.dispose();
            }
        }
    }
}
