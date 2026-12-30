package animlite.ui.gui;

import animlite.backend.ImageBackend;
import animlite.service.CharacterRepository;
import animlite.service.HistoryStore;
import animlite.service.LocalModelCatalog;
import animlite.service.PromptComposer;
import animlite.service.TaskQueue;
import animlite.workflow.WorkflowGraph;

import java.awt.Container;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Path;

import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;

/**
 * ═══ 模块 11 · 界面 ═══
 *
 * 【一句话】离屏渲染一张界面截图（不弹窗、不需要人工点）：把 MainFrame 挪到屏幕外
 *           真实 show 出来，等布局完成后用 printAll 画进 BufferedImage，存成 PNG。
 * 【主流程位置】上游：模块 1 Main 解析到 --snapshot=<png> 时调 capture()，
 *              把装配好的全套依赖原样传进来；本类是 GUI 的「无人值守入口」，
 *              截完 System.exit(0) 结束进程（队列守护线程随之退出）。
 * 【课程知识点】Swing 单线程规则与 EDT（invokeAndWait）、离屏渲染（printAll vs paint）、
 *              BufferedImage + ImageIO 写图、组件树 validate/doLayout 布局流程。
 * 【建议读法】capture() 从上往下三段：造一行真实任务数据 → invokeAndWait 里建窗口并
 *              离屏绘制 → 写 PNG 退出。重点看「为什么放屏幕外还要 setVisible(true)」。
 *
 * <p>用途：报告里的「运行截图」可以直接用它生成，答辩前也能确认布局没被改坏。
 * 做法：把窗口放到屏幕外 (-4000, -4000) 真正 show 出来，等 Swing 完成布局，
 * 再用 printAll 画到 BufferedImage；用户屏幕上不会出现窗口。</p>
 */
public final class Frameshot {

    private Frameshot() {
        // 私有构造：纯静态工具类，不允许被 new。
    }

    /**
     * 截一张完整主界面图并保存为 PNG，然后退出进程。
     * 调用方：仅 Main#main 的 --snapshot 分支；参数就是 Main 装配好的全套依赖。
     * @param outputFile 输出 PNG 路径（父目录不存在会自动创建）
     * @throws Exception 布局/写盘失败原样上抛，Main 直接崩给命令行看（截图失败不该静默）
     */
    public static void capture(Path outputFile, Path root, CharacterRepository cards,
                               PromptComposer composer, TaskQueue queue, HistoryStore history,
                               ImageBackend backend, LocalModelCatalog catalog, WorkflowGraph graph)
        throws Exception {
        // ── 第 1 步：定画布尺寸，先建好离屏图像 ──
        final int width = 1220;
        final int height = 820;
        // TYPE_INT_RGB：每像素一个 int 存 RGB（无透明通道），截图不需要 alpha
        final BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);

        // ── 第 2 步：造一行真实任务数据，让任务表格里不是空的 ──
        // 先生成一个任务并等它结束，让任务队列表格里有一行真实数据
        if (cards.size() > 0) {
            animlite.model.CharacterCard card = cards.all().get(0); // 拿第一张卡当演示角色
            animlite.model.GenParams params = new animlite.model.GenParams(
                card.getDefaults().getWidth(), card.getDefaults().getHeight(),
                card.getDefaults().getSteps(), card.getDefaults().getCfg(), card.getDefaults().getSeed());
            java.util.List<String> creative = java.util.List.of("looking_at_viewer", "warm_lighting", "gentle_smile");
            animlite.service.PromptBundle bundle = composer.compose(card, params, creative); // 模块 4 编排
            queue.submit(bundle, card.getId(), String.join(", ", creative)); // 模块 5 提交（离线时 Mock 出占位图）
            queue.awaitIdle(180); // 阻塞等跑完（最多 180 秒）——这里是命令行线程，不是 EDT，可以放心等
        }

        // ── 第 3 步：上 EDT 建窗口、布局、离屏绘制 ──
        // Swing 单线程规则：所有组件操作必须在事件分发线程（EDT）上做；
        // invokeAndWait 把这段 lambda 排进 EDT 并阻塞等它执行完，保证截图时布局已就绪。
        SwingUtilities.invokeAndWait(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Exception ignored) {
                // 拿不到系统外观就用默认外观，不影响截图
            }
            MainFrame frame = new MainFrame(root, cards, composer, queue, history, backend,
                catalog, graph);
            frame.setSize(width, height);
            frame.setLocation(-4000, -4000); // 挪到屏幕外：真实显示但用户看不见
            frame.setVisible(true); // 必须真 show：只有可见窗口才会走完整布局/字体度量，直接 paint 会缺尺寸
            frame.validate();       // 触发整棵组件树的布局计算
            Container pane = frame.getContentPane();
            pane.doLayout();        // 再显式摆一遍内容面板的子组件，双保险
            pane.validate();
            // ── 离屏渲染核心：把内容面板「打印」到内存图像的画笔上 ──
            Graphics2D g = image.createGraphics(); // 拿到指向 BufferedImage 像素的画笔
            pane.printAll(g); // printAll 递归画自己+全部子组件；比 paint 更适合导出（跳过双缓冲等屏幕优化）
            g.dispose();      // 释放画笔资源（图像像素已写好）
            System.out.println("内容面板尺寸：" + pane.getWidth() + "x" + pane.getHeight()
                + "，子组件数：" + pane.getComponentCount()); // 自检输出：尺寸为 0 说明布局没生效
            frame.dispose(); // 销毁窗口释放原生资源（进程随后就退，这里主要是干净收尾）
        });

        // ── 第 4 步：写盘并退出 ──
        if (outputFile.getParent() != null) {
            java.nio.file.Files.createDirectories(outputFile.getParent()); // 输出目录不存在就建
        }
        ImageIO.write(image, "png", outputFile.toFile()); // 标准 ImageIO 编码 PNG
        System.out.println("界面截图已保存：" + outputFile.toAbsolutePath());
        System.exit(0); // 主动结束：队列工作线程虽是守护线程，但 AWT 线程可能挂着，exit 最干脆
    }
}