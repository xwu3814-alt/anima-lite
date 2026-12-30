package animlite.ui.gui;

import animlite.backend.ImageBackend;
import animlite.service.CharacterRepository;
import animlite.service.HistoryStore;
import animlite.service.LocalModelCatalog;
import animlite.service.PromptComposer;
import animlite.service.TaskQueue;
import animlite.util.Log;
import animlite.workflow.WorkflowGraph;

import java.nio.file.Path;

import javax.swing.SwingUtilities;
import javax.swing.UIManager;

/**
 * ═══ 模块 1 · 入口与配置 ═══
 *
 * 【一句话】GUI 启动入口：在 EDT 上装主题、建主窗口并显示；注册退出钩子关闭队列/后端。
 * 【主流程位置】上游：模块1 Main#main 在 --gui 时调 launch(...)，把装配好的部件全注入；
 *              下游：new MainFrame（模块11）。
 * 【课程知识点】Swing 线程纪律（invokeLater 回 EDT）、JVM 关闭钩子（ShutdownHook）。
 * 【建议读法】launch()（唯一方法）。
 *
 * <p>GUI 启动入口。
 *
 * 关键点：界面必须在 EDT 上创建（SwingUtilities.invokeLater），
 * 否则偶发的界面不刷新、卡死都很难查。</p>
 */
public final class GuiApp {

    private GuiApp() {
        // 私有构造：纯静态入口
    }

    /**
     * 启动图形界面。SwingUtilities.invokeLater 把「建窗口」排到 EDT 执行——
     * Swing 组件只能在事件分派线程（EDT）上创建/修改，否则偶发卡死难查。
     * 另注册 JVM 关闭钩子：退出时关队列线程池和后端，避免残留线程。
     */
    public static void launch(Path root, CharacterRepository cards,
                              PromptComposer composer, TaskQueue queue, HistoryStore history,
                              ImageBackend backend, LocalModelCatalog catalog, WorkflowGraph graph) {
        SwingUtilities.invokeLater(() -> {
            Theme.install(); // 装统一主题（模块11 Theme）
            MainFrame frame = new MainFrame(root, cards, composer, queue, history, backend,
                catalog, graph);
            frame.setVisible(true);
        });
        // 关闭钩子：JVM 退出时优雅释放资源（队列线程池 + 后端）
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            queue.close();
            backend.close();
        }, "shutdown"));
    }
}