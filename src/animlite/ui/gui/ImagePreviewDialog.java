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
 * ═══ 模块 11 · 界面 ═══
 *
 * 【一句话】图片预览对话框：把任务产物（out/）或角色标准预览（data/previews/）
 *           读成 BufferedImage，在深色面板上等比缩放居中显示。
 * 【主流程位置】MainFrame 双击任务行 /「预览选中产物…」调 show()；点角色缩略图调
 *              showFile()。纯展示组件：只读文件，不调用模块 4/5/6 的业务方法。
 * 【课程知识点】静态工厂 + 私有构造（入口收口）、路径规范化与 toRealPath 防符号链接
 *              绕过、ImageIO 读图、自定义 paintComponent 等比缩放绘制、
 *              JOptionPane 标准提示框、HTML 转义防注入。
 * 【建议读法】show()（校验链最完整，五道关卡逐层拒绝）→ 私有构造（窗口组装）
 *              → ImagePanel#paintComponent（缩放绘制的数学）→ showFile()（简化版入口）。
 */
public final class ImagePreviewDialog extends JDialog {

    private static final long serialVersionUID = 1L; // Swing 组件可序列化，显式版本号避免警告

    /**
     * 私有构造：窗口组装收口在这里，外部只能走 show()/showFile() 两个静态入口，
     * 保证「先校验、后显示」的顺序不被绕过。
     * @param owner    父窗口，模态范围与居中基准
     * @param image    已解码好的图片（调用方保证非 null）
     * @param pathText 完整路径，放 tooltip 里供悬停查看
     * @param metaText 信息条文本（文件名 · 宽×高 · 大小），内部会做 HTML 转义
     */
    private ImagePreviewDialog(Window owner, BufferedImage image, String pathText, String metaText) {
        super(owner, "图片预览", ModalityType.APPLICATION_MODAL); // 应用级模态：挡住本应用所有窗口
        setDefaultCloseOperation(DISPOSE_ON_CLOSE); // 点 X 只释放本窗口，不退出整个程序

        // ── 三区布局：北信息条 / 中图片 / 南关闭按钮 ──
        JPanel root = new JPanel(new BorderLayout(8, 8));
        root.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));

        JLabel info = new JLabel("<html>" + escape(metaText) + "</html>"); // JLabel 支持 HTML；先转义防文件名里的 < > 破坏排版
        info.setToolTipText(pathText); // 完整路径太长不直接显示，悬停可见
        root.add(info, BorderLayout.NORTH);
        root.add(new ImagePanel(image), BorderLayout.CENTER); // 自绘面板，见下方内部类

        JPanel bottom = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.RIGHT)); // 按钮靠右
        JButton close = new JButton("关闭");
        close.addActionListener(e -> dispose()); // Lambda 监听器：释放窗口并解除模态阻塞
        bottom.add(close);
        root.add(bottom, BorderLayout.SOUTH);

        setContentPane(root);
        setPreferredSize(new Dimension(900, 860)); // 首选尺寸偏大：出图常见 1024 级别，尽量原大看
        pack();
        setMinimumSize(new Dimension(460, 420));   // 允许缩小但有下限，防止缩没
        setLocationRelativeTo(owner);
    }

    /**
     * 预览任务产物：校验路径并加载图片；只接受 projectRoot/out 下的真实文件。
     * 调用方：MainFrame 双击任务行 /「任务 → 预览选中产物…」。
     * 任何异常都用中文提示（JOptionPane），不把堆栈抛给界面。
     * @param owner       父窗口
     * @param projectRoot 项目根目录，用来拼 out/ 白名单
     * @param outputPath  任务档案里记的产物路径（可能为 null/空——任务没完成）
     */
    public static void show(Window owner, Path projectRoot, String outputPath) {
        // ── 关卡 1：路径为空 = 任务还没有产物 ──
        if (outputPath == null || outputPath.isBlank()) {
            JOptionPane.showMessageDialog(owner, "这条任务还没有产物（可能尚未完成或失败了）。",
                "无法预览", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        // ── 关卡 2：字面路径必须落在 out/ 里 ──
        // normalize 消掉 ".." 和 "."，toAbsolutePath 补全相对路径，
        // startsWith 按路径段比较（不是字符串前缀），防 ../ 逃逸。
        Path outRoot = projectRoot.toAbsolutePath().normalize().resolve("out");
        Path file = Path.of(outputPath).toAbsolutePath().normalize();
        if (!file.startsWith(outRoot)) {
            JOptionPane.showMessageDialog(owner, "只允许预览本项目 out/ 目录下的任务产物。\n" + file,
                "无法预览", JOptionPane.WARNING_MESSAGE);
            return;
        }
        // ── 关卡 3：必须是存在的常规文件（目录/不存在都拒绝）──
        if (!Files.isRegularFile(file)) {
            JOptionPane.showMessageDialog(owner, "产物文件不存在：\n" + file,
                "无法预览", JOptionPane.WARNING_MESSAGE);
            return;
        }
        BufferedImage image;
        long size;
        try {
            // ── 关卡 4：防符号链接绕过：真实路径也必须在 out/ 里 ──
            // toRealPath 会解析符号链接得到磁盘真身；字面在 out/ 里但链接指向外面的也要拦。
            Path realOut = outRoot.toRealPath();
            Path realFile = file.toRealPath();
            if (!realFile.startsWith(realOut)) {
                JOptionPane.showMessageDialog(owner, "产物真实路径不在 out/ 目录内。",
                    "无法预览", JOptionPane.WARNING_MESSAGE);
                return;
            }
            size = Files.size(file); // 字节数，信息条里换算成 MB
            image = ImageIO.read(file.toFile()); // ImageIO 按文件头识别格式；不认识返回 null 而不抛异常
        } catch (IOException | RuntimeException e) {
            // IO 失败/安全异常统一接住：中文弹窗，绝不让堆栈炸到界面线程
            JOptionPane.showMessageDialog(owner, "读取产物图片失败：" + e.getMessage(),
                "无法预览", JOptionPane.ERROR_MESSAGE);
            return;
        }
        // ── 关卡 5：文件存在但不是图片（ImageIO 返回 null）──
        if (image == null) {
            JOptionPane.showMessageDialog(owner, "这个文件不是可识别的图片：\n" + file,
                "无法预览", JOptionPane.WARNING_MESSAGE);
            return;
        }
        // 全部通过：拼信息条（文件名 · 宽×高 · MB），建窗口并模态显示
        String meta = file.getFileName() + " · " + image.getWidth() + "×" + image.getHeight()
            + " · " + String.format("%.2f MB", size / 1024.0 / 1024.0);
        new ImagePreviewDialog(owner, image, file.toString(), meta).setVisible(true); // 阻塞到用户关闭
    }

    /**
     * 角色标准预览（data/previews/ 里的缩略图）。调用方负责传入受控路径，
     * 所以这里不做 out/ 白名单校验，只查「存在 + 是图片」。
     * 调用方：MainFrame 点击角色预览缩略图。
     * @param imageFile 预览图路径（null 或不存在时弹友好提示）
     * @param caption   信息条标题（一般传角色名；空则退回文件名）
     */
    public static void showFile(Window owner, Path imageFile, String caption) {
        if (imageFile == null || !Files.isRegularFile(imageFile)) {
            JOptionPane.showMessageDialog(owner, "这个角色暂无可显示的预览图。",
                "图片预览", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        try {
            BufferedImage image = ImageIO.read(imageFile.toFile());
            if (image == null) { // 文件在但格式不认识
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

    /** HTML 转义：& < > 三个字符换成实体，防止文件名/角色名里的尖括号被当成标签。 */
    private static String escape(String text) {
        return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /**
     * 自适应窗口大小的图片面板（保持比例、居中、不放大超过原图）。
     * 不用 JLabel+ImageIcon 而是自绘：窗口拉伸时能实时重算缩放，且深色底衬托图片。
     */
    private static final class ImagePanel extends JPanel {
        private static final long serialVersionUID = 1L;
        private final transient BufferedImage image; // transient：BufferedImage 不可序列化，跳过

        ImagePanel(BufferedImage image) {
            this.image = image;
            setBackground(new Color(0x151515)); // 深灰底：看图软件的惯例，突出画面
            setPreferredSize(new Dimension(760, 700));
        }

        /** Swing 每次重绘（含窗口缩放）都会调它：现算缩放比例再画，天然自适应。 */
        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g); // 先让父类画背景，否则深灰底不生效
            if (image == null) {
                return;
            }
            // ── 算缩放：宽高各留 8px 边距，取两个方向比例的较小者 → 完整放下且不拉伸 ──
            int availW = Math.max(1, getWidth() - 16);
            int availH = Math.max(1, getHeight() - 16);
            double scale = Math.min((double) availW / image.getWidth(), (double) availH / image.getHeight());
            int drawW = Math.max(1, (int) Math.round(image.getWidth() * scale));
            int drawH = Math.max(1, (int) Math.round(image.getHeight() * scale));
            // ── 居中：剩余空间对半分 ──
            int x = (getWidth() - drawW) / 2;
            int y = (getHeight() - drawH) / 2;
            // g.create() 复制一份画笔：改渲染参数不污染 Swing 传进来的原始 Graphics
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR); // 双线性插值：缩放不锯齿
                g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY); // 质量优先于速度
                g2.drawImage(image, x, y, drawW, drawH, null); // 按目标矩形缩放绘制
            } finally {
                g2.dispose(); // 复制出来的画笔用完必须释放（系统资源）
            }
        }
    }
}