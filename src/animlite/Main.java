package animlite;

import animlite.backend.ComfyUIBackend;
import animlite.backend.ImageBackend;
import animlite.backend.MockBackend;
import animlite.exception.BackendException;
import animlite.model.CharacterCard;
import animlite.model.GenParams;
import animlite.model.ModelEntry;
import animlite.model.ModelKind;
import animlite.model.TaskRecord;
import animlite.service.AppSettings;
import animlite.service.CharacterRepository;
import animlite.service.HistoryStore;
import animlite.service.LibrarySync;
import animlite.service.LocalModelCatalog;
import animlite.service.PolishResult;
import animlite.service.PromptBundle;
import animlite.service.PromptComposer;
import animlite.service.PromptPolishService;
import animlite.service.TaskQueue;
import animlite.ui.ConsoleMenu;
import animlite.ui.gui.GuiApp;
import animlite.util.Log;
import animlite.workflow.WorkflowException;
import animlite.workflow.WorkflowGraph;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;

/**
 * 程序入口：装配各层依赖，然后进入图形界面 / 控制台 / 自检。
 *
 * 用法：
 *   java -cp build animlite.Main                 控制台菜单（能连 ComfyUI 就真出图，否则离线）
 *   java -cp build animlite.Main --gui           图形界面
 *   java -cp build animlite.Main --models        列出服务器上可用底模与工作流后退出
 *   java -cp build animlite.Main --wf=anima_unet --ckpt=anima_turboV11
 *   java -cp build animlite.Main --online        强制联网
 *   java -cp build animlite.Main --offline       强制离线
 *   java -cp build animlite.Main --selftest      无交互自检
 *   java -cp build animlite.Main --help          打印全部参数
 *   java -cp build animlite.Main --anima=http://127.0.0.1:8000   Anima 采集后端地址
 *   java -cp build animlite.Main --anima-root=D:/AI/Anima         Anima 大项目目录（导出快照用）
 */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) throws Exception {
        List<String> argList = Arrays.asList(args);
        boolean forceOnline = argList.contains("--online");
        boolean forceOffline = argList.contains("--offline");
        boolean selftest = argList.contains("--selftest");
        boolean gui = argList.contains("--gui");
        boolean listModels = argList.contains("--models");
        if (argList.contains("--help") || argList.contains("-h")) {
            printHelp();
            return;
        }

        String modelName = findArg(argList, "--ckpt=");
        String selftestCard = findArg(argList, "--card=");
        Path root = resolveRoot(argList);
        AppSettings appSettings = AppSettings.load(root);
        if (!appSettings.getLoadMessage().isBlank()) {
            Log.warn(appSettings.getLoadMessage());
        }
        // 地址优先级：命令行参数 > data/settings.json > 内置默认值
        String comfyUrl = findArg(argList, "--comfy=");
        if (comfyUrl == null || comfyUrl.isBlank()) {
            comfyUrl = appSettings.getComfyUrl();
        }
        String animaUrl = findArg(argList, "--anima=");
        if (animaUrl == null || animaUrl.isBlank()) {
            animaUrl = appSettings.getAnimaUrl();
        }
        String animaRootArg = findArg(argList, "--anima-root=");
        Path animaRoot;
        if (animaRootArg != null && !animaRootArg.isBlank()) {
            animaRoot = Paths.get(animaRootArg).toAbsolutePath().normalize();
        } else {
            String env = System.getenv("ANIMA_ROOT");
            animaRoot = (env != null && !env.isBlank()) ? Paths.get(env) : Paths.get("D:/AI/Anima");
        }
        if (argList.contains("--sync-library")) {
            LibrarySync.Result sync = LibrarySync.run(root, animaRoot);
            System.out.println(sync.getOutput());
            if (!sync.isOk()) {
                System.exit(1);
            }
            System.out.println("OK: 角色库快照已更新（data/library/characters.json）");
            return;
        }

        Log.info("项目根目录：%s", root);

        // 命令行调一次 LLM 润色后退出（真调 DeepSeek 的冒烟入口；不联网的单元测试见 TestAll）
        String polishArg = findArg(argList, "--polish=");
        if (polishArg != null) {
            runPolishCli(root, polishArg);
            return;
        }

        CharacterRepository cards = new CharacterRepository();
        cards.reload(root);

        // 本地模型扫描：默认读 data/settings.json → comfyRoot；不联网、目录不存在也不崩
        String comfyRoot = appSettings.getComfyRoot();
        LocalModelCatalog catalog = new LocalModelCatalog(
            comfyRoot == null || comfyRoot.isBlank() ? null : Paths.get(comfyRoot));
        WorkflowGraph workflowGraph = loadWorkflowGraph(root);

        Path outputDir = root.resolve("out");
        HistoryStore history = new HistoryStore(root.resolve("data").resolve("history.jsonl"));

        if (listModels) {
            printLocalModels(catalog);
            return;
        }

        ImageBackend backend = createBackend(forceOnline, forceOffline, comfyUrl, catalog,
            workflowGraph, modelName, outputDir);
        Log.info("后端：%s（可用：%s）", backend.name(), backend.isAvailable());

        PromptComposer composer = new PromptComposer();
        TaskQueue queue = new TaskQueue(backend, 2, history);

        String snapshot = findArg(argList, "--snapshot=");
        if (snapshot != null) {
            animlite.ui.gui.Frameshot.capture(Paths.get(snapshot).toAbsolutePath(), root,
                cards, composer, queue, history, backend, catalog, workflowGraph);
            return;
        }

        if (gui) {
            GuiApp.launch(root, cards, composer, queue, history, backend, animaUrl, animaRoot,
                catalog, workflowGraph);
            return;
        }

        try (backend; queue) {
            if (selftest) {
                runSelftest(cards, composer, queue, history, outputDir, selftestCard);
            } else {
                new ConsoleMenu(cards, composer, queue, history, backend).start();
            }
        }
    }

    /**
     * 命令行入口：把草稿交给 PromptPolishService，打印 before/after 与原因。
     * 配置从 data/settings.json → llm 或环境变量 ANIMLITE_LLM_* 读取；key 不进仓库。
     */
    private static void runPolishCli(Path root, String draft) {
        PromptPolishService service = new PromptPolishService(root);
        System.out.println("润色模型：" + service.status());
        PolishResult result = service.polish(draft);
        if (result.isSuccess()) {
            System.out.println("原文：  " + result.getOriginal());
            System.out.println("建议：  " + result.getSuggestion());
            if (!result.getNegativeSuggestion().isBlank()) {
                System.out.println("负面建议：" + result.getNegativeSuggestion());
            }
            if (!result.getNotes().isBlank()) {
                System.out.println("模型说明：" + result.getNotes());
            }
            System.out.println("新增标签：" + result.getAddedTags());
            System.out.println("提示：" + String.join("；", result.getWarnings()));
            System.out.println("（仅打印建议，不写入、不提交、不产生图片）");
        } else {
            System.out.println("[" + result.getStatus() + "] " + result.getMessage());
            System.exit(1);
        }
    }

    /** 列出服务器上的底模与本地工作流，确认环境时用。 */
    private static void printHelp() {
        System.out.println("AnimaLite —— 角色库驱动的出图任务管理器");
        System.out.println();
        System.out.println("用法: run.bat [选项]");
        System.out.println("  --gui                    图形界面（默认控制台菜单）");
        System.out.println("  --offline                强制离线：Mock 后端，只生成占位图");
        System.out.println("  --online                 强制联网：连接 ComfyUI，连不上报错");
        System.out.println("  --comfy=<URL>            ComfyUI 地址（默认 http://127.0.0.1:8188）");
        System.out.println("  --wf=<名字>              （旧参数，已废弃：现在固定用 data/workflow_defs 的节点工作流）");
        System.out.println("  --ckpt=<名字>            底模名（如 anima_turboV11 / anima_baseV10）");
        System.out.println("  --models                 扫描本地模型目录并列出（不请求 ComfyUI）");
        System.out.println("  --selftest               无交互自检（加载 → 编排 → 排队 → 历史）");
        System.out.println("  --card=<角色 id>         自检使用的角色卡");
        System.out.println("  --root=<目录>            项目根目录（默认当前目录）");
        System.out.println("  --anima=<URL>            Anima 采集后端（默认 http://127.0.0.1:8000）");
        System.out.println("  --anima-root=<目录>      Anima 大项目目录（默认 D:\\AI\\Anima，或环境变量 ANIMA_ROOT）");
        System.out.println("  --sync-library           立即从 Anima 导出角色库快照后退出");
        System.out.println("  --snapshot=<png>         离屏渲染界面截图");
        System.out.println("  --polish=<草稿>          调 LLM 润色一次并打印建议（需配置 llm）");
        System.out.println("  --help                   显示本帮助");
        System.out.println();
        System.out.println("角色库快照: data/library/characters.json（由 tools/sync_anima_library.js 导出）");
        System.out.println("提示: 首次使用请先看 README 或 GUI 的「帮助 → 使用引导」。");
    }

    /** 列出本地扫描到的模型（磁盘扫描；不请求 ComfyUI）。 */
    private static void printLocalModels(LocalModelCatalog catalog) {
        System.out.println();
        System.out.println("ComfyUI 根目录：" + (catalog.getComfyRoot() == null ? "（未配置）" : catalog.getComfyRoot()));
        System.out.println("扫描状态：" + catalog.getStatus());
        System.out.println("模型总数：" + catalog.count());
        System.out.println();
        for (ModelKind kind : ModelKind.values()) {
            List<ModelEntry> list = catalog.get(kind);
            System.out.println(kind.getLabel() + "（" + list.size() + "）：");
            int shown = kind == ModelKind.LORA ? Math.min(list.size(), 15) : list.size();
            for (int i = 0; i < shown; i++) {
                System.out.println("  - " + list.get(i).getDisplayName());
            }
            if (shown < list.size()) {
                System.out.println("  … 还有 " + (list.size() - shown) + " 个（共 " + list.size() + " 个）");
            }
            System.out.println();
        }
        if (!catalog.isAvailable()) {
            System.out.println("模型目录不可用：请在 data/settings.json 配置 comfyRoot（含 main.py 和 models/）。");
        }
        System.out.println("模型来源：本地磁盘扫描（LocalModelCatalog）；提交前还会校验模型仍在目录里。");
    }

    private static WorkflowGraph loadWorkflowGraph(Path root) {
        Path file = root.resolve("data").resolve("workflow_defs").resolve("anima_default.json");
        try {
            WorkflowGraph graph = WorkflowGraph.load(file);
            Log.info("节点工作流加载完成：%s（%d 个节点）", graph.getName(), graph.getNodes().size());
            return graph;
        } catch (WorkflowException | RuntimeException e) {
            Log.warn("节点工作流定义加载失败：%s（%s）", e.getMessage(), file);
            return null;
        }
    }

    private static String findArg(List<String> args, String prefix) {
        for (String arg : args) {
            if (arg.startsWith(prefix)) {
                return arg.substring(prefix.length());
            }
        }
        return null;
    }

    private static Path resolveRoot(List<String> args) {
        String explicit = findArg(args, "--root=");
        if (explicit != null) {
            return Paths.get(explicit).toAbsolutePath().normalize();
        }
        return Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
    }

    /**
     * 选后端：
     *   --offline  强制离线（Mock）
     *   --online   强制联网（ComfyUI），连不上就报错
     *   默认       先试 ComfyUI，连不上自动回退离线，保证演示永远能跑
     */
    private static ImageBackend createBackend(boolean forceOnline, boolean forceOffline, String comfyUrl,
                                              LocalModelCatalog catalog, WorkflowGraph graph, String modelName,
                                              Path outputDir) throws BackendException {
        if (forceOffline) {
            return new MockBackend(outputDir);
        }
        if (graph == null) {
            throw new BackendException("节点工作流定义加载失败：检查 data/workflow_defs/anima_default.json");
        }
        if (forceOnline) {
            ComfyUIBackend backend = new ComfyUIBackend(comfyUrl, catalog, graph, outputDir);
            if (modelName != null && !modelName.isBlank()) {
                backend.selectModel(modelName);
            }
            return backend;
        }
        try {
            ComfyUIBackend candidate = new ComfyUIBackend(comfyUrl, catalog, graph, outputDir);
            if (modelName != null && !modelName.isBlank()) {
                candidate.selectModel(modelName);
            }
            if (candidate.isAvailable()) {
                return candidate;
            }
        } catch (BackendException e) {
            Log.warn("ComfyUI 初始化失败：%s", e.getMessage());
        }
        Log.warn("没连上 %s 或本地模型未就绪，自动回退离线模式（想要真实出图请启动 ComfyUI，或加 --online）", comfyUrl);
        return new MockBackend(outputDir);
    }

    /** 无交互自检：加载 -> 编排 -> 排队 -> 等完成 -> 读历史，全程打印。 */
    private static void runSelftest(CharacterRepository cards, PromptComposer composer,
                                    TaskQueue queue, HistoryStore history, Path outputDir, String cardId) {
        System.out.println();
        System.out.println("================= 自检开始 =================");
        if (cards.size() == 0) {
            System.out.println("[FAIL] 没有加载到角色卡，检查 data/cards 目录");
            return;
        }
        CharacterCard card = cardId == null ? cards.all().get(0) : cards.get(cardId);
        if (card == null) {
            card = cards.all().get(0);
        }
        GenParams params = new GenParams(card.getDefaults().getWidth(), card.getDefaults().getHeight(),
            card.getDefaults().getSteps(), card.getDefaults().getCfg(), card.getDefaults().getSeed());

        PromptBundle bundle = composer.compose(card, params);
        System.out.println("[1/4] 提示词编排");
        System.out.println("      " + bundle.toString().replace("\n", "\n      "));

        System.out.println("[2/4] 提交任务");
        String first = queue.submit(bundle, card.getId(), "-");
        System.out.println("      任务号 " + first);

        System.out.println("[3/4] 等待队列跑完（最多 180 秒）");
        boolean idle = queue.awaitIdle(180);
        for (TaskRecord record : queue.snapshot()) {
            System.out.println("      " + record);
        }
        System.out.println("      队列已空闲：" + idle);

        System.out.println("[4/4] 读取历史文件");
        List<TaskRecord> all = history.loadAll();
        System.out.println("      历史记录 " + all.size() + " 条，文件：" + history.getFile());
        for (TaskRecord record : all) {
            System.out.println("      " + record);
        }

        boolean success = queue.snapshot().stream().anyMatch(r -> r.getState() == TaskRecord.State.SUCCESS);
        System.out.println();
        System.out.println(success ? "自检结果：PASS（产物在 " + outputDir + "）" : "自检结果：FAIL");
        System.out.println("================= 自检结束 =================");
    }
}
