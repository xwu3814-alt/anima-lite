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
 * 离屏渲染一张界面截图（不弹窗、不需要人工点）。
 *
 * 用途：报告里的「运行截图」可以直接用它生成，答辩前也能确认布局没被改坏。
 * 做法：把窗口放到屏幕外 (-4000, -4000) 真正 show 出来，等 Swing 完成布局，
 * 再用 printAll 画到 BufferedImage；用户屏幕上不会出现窗口。
 */
public final class Frameshot {

    private Frameshot() {
    }

    public static void capture(Path outputFile, Path root, CharacterRepository cards,
                               PromptComposer composer, TaskQueue queue, HistoryStore history,
                               ImageBackend backend, LocalModelCatalog catalog, WorkflowGraph graph)
        throws Exception {
        final int width = 1220;
        final int height = 820;
        final BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);

        // 先生成一个任务并等它结束，让任务队列表格里有一行真实数据
        if (cards.size() > 0) {
            animlite.model.CharacterCard card = cards.all().get(0);
            animlite.model.GenParams params = new animlite.model.GenParams(
                card.getDefaults().getWidth(), card.getDefaults().getHeight(),
                card.getDefaults().getSteps(), card.getDefaults().getCfg(), card.getDefaults().getSeed());
            java.util.List<String> creative = java.util.List.of("looking_at_viewer", "warm_lighting", "gentle_smile");
            animlite.service.PromptBundle bundle = composer.compose(card, params, creative);
            queue.submit(bundle, card.getId(), String.join(", ", creative));
            queue.awaitIdle(180);
        }

        SwingUtilities.invokeAndWait(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Exception ignored) {
                // 拿不到系统外观就用默认外观，不影响截图
            }
            MainFrame frame = new MainFrame(root, cards, composer, queue, history, backend,
                "http://127.0.0.1:8000", java.nio.file.Paths.get("D:/AI/Anima"), catalog, graph);
            frame.setSize(width, height);
            frame.setLocation(-4000, -4000);
            frame.setVisible(true);
            frame.validate();
            Container pane = frame.getContentPane();
            pane.doLayout();
            pane.validate();
            Graphics2D g = image.createGraphics();
            pane.printAll(g);
            g.dispose();
            System.out.println("内容面板尺寸：" + pane.getWidth() + "x" + pane.getHeight()
                + "，子组件数：" + pane.getComponentCount());
            frame.dispose();
        });

        if (outputFile.getParent() != null) {
            java.nio.file.Files.createDirectories(outputFile.getParent());
        }
        ImageIO.write(image, "png", outputFile.toFile());
        System.out.println("界面截图已保存：" + outputFile.toAbsolutePath());
        System.exit(0);
    }
}
