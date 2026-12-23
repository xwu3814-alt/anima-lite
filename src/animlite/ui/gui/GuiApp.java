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
 * GUI 启动入口。
 *
 * 关键点：界面必须在 EDT 上创建（SwingUtilities.invokeLater），
 * 否则偶发的界面不刷新、卡死都很难查。
 */
public final class GuiApp {

    private GuiApp() {
    }

    public static void launch(Path root, CharacterRepository cards,
                              PromptComposer composer, TaskQueue queue, HistoryStore history,
                              ImageBackend backend, String animaUrl, Path animaRoot,
                              LocalModelCatalog catalog, WorkflowGraph graph) {
        SwingUtilities.invokeLater(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Exception e) {
                Log.warn("系统外观加载失败，使用默认外观：%s", e.getMessage());
            }
            MainFrame frame = new MainFrame(root, cards, composer, queue, history, backend,
                animaUrl, animaRoot, catalog, graph);
            frame.setVisible(true);
        });
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            queue.close();
            backend.close();
        }, "shutdown"));
    }
}
