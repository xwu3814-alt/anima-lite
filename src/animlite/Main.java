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
 * ═══ 模块 1 · 程序入口与装配 ═══
 *
 * 【一句话】整个程序的起点：解析命令行 → 读配置 → 把各层依赖装配好 → 按参数进入
 *           图形界面 / 控制台 / 自检 / 截图等入口。
 * 【主流程位置】它是「总装车间」：创建角色库（模块 3）、编排器（模块 4）、队列（模块 5）、
 *              后端（模块 6）、节点图（模块 7），再把它们注入界面（模块 11）。
 *              其它类只面向接口，不知道具体实现——依赖关系只在本类里 wiring。
 * 【课程知识点】依赖装配（手动 DI）、接口多态（createBackend 返回 ImageBackend）、
 *              命令行参数解析、try-with-resources 自动关闭。
 * 【建议读法】main()（装配主线，从上往下）→ createBackend()（后端选择/回退，多态落点）
 *              → runSelftest()（无交互自检，看主流程怎么串）。
 *
 * <p>模块小引：一个程序总得有个地方把「零件」拼成「整机」。本类就是那个地方：它不写业务，
 * 只负责 new 出各层对象、决定用哪个后端、把对象传给界面。读懂 main() 就知道整个项目
 * 有哪些部件、谁依赖谁。输入是命令行参数 + data/settings.json，输出是一个跑起来的界面
 * （或一次自检/截图/润色冒烟）。</p>
 *
 * <p>用法：
 *   java -cp build animlite.Main                 控制台菜单（能连 ComfyUI 就真出图，否则离线）
 *   java -cp build animlite.Main --gui           图形界面
 *   java -cp build animlite.Main --models        列出服务器上可用底模与工作流后退出
 *   java -cp build animlite.Main --wf=anima_unet --ckpt=anima_turboV11
 *   java -cp build animlite.Main --online        强制联网
 *   java -cp build animlite.Main --offline       强制离线
 *   java -cp build animlite.Main --selftest      无交互自检
 *   java -cp build animlite.Main --help          打印全部参数
 *
 * 依赖关系只在 Main 里装配：Main 创建实现类（ComfyUIBackend / MockBackend）并注入
 * 上层服务（PromptComposer、TaskQueue、MainFrame），其它类只面向接口。</p>
 */
public final class Main {

    private Main() {
        // 私有构造：本类只有静态方法，不允许被 new（工具类惯例）。
    }

    /**
     * 程序入口：装配各层依赖，然后按命令行参数分流到不同入口。
     * 主线：解析参数 → 读配置 → 装角色库/模型目录/节点图 → 选后端 → 建编排器和队列
     *       → 进 GUI / 控制台 / 自检 / 截图。
     */
    public static void main(String[] args) throws Exception {
        // ── 第 1 步：解析命令行开关 ──
        List<String> argList = Arrays.asList(args);
        boolean forceOnline = argList.contains("--online");    // 强制联网：连不上就报错
        boolean forceOffline = argList.contains("--offline");  // 强制离线：只用 Mock 占位图
        boolean selftest = argList.contains("--selftest");     // 无交互自检
        boolean gui = argList.contains("--gui");               // 图形界面
        boolean listModels = argList.contains("--models");     // 只列模型就退出
        if (argList.contains("--help") || argList.contains("-h")) {
            printHelp();
            return; // --help 打印完直接结束，不做任何装配
        }

        // ── 第 2 步：读配置、定根目录 ──
        String modelName = findArg(argList, "--ckpt=");   // 底模名（可空，空则后端自选）
        String selftestCard = findArg(argList, "--card="); // 自检指定用哪张角色卡（可空）
        Path root = resolveRoot(argList);                  // 项目根目录：--root= 优先，否则当前目录
        AppSettings appSettings = AppSettings.load(root);  // 读 data/settings.json（ComfyUI 地址/目录、llm 配置）
        if (!appSettings.getLoadMessage().isBlank()) {
            Log.warn(appSettings.getLoadMessage()); // 配置缺失/损坏时给中文提示，但不崩
        }
        // 地址优先级：命令行参数 > data/settings.json > 内置默认值
        String comfyUrl = findArg(argList, "--comfy=");
        if (comfyUrl == null || comfyUrl.isBlank()) {
            comfyUrl = appSettings.getComfyUrl();
        }
        Log.info("项目根目录：%s", root);

        // ── 第 3 步：特殊冒烟入口——命令行调一次 LLM 润色后退出 ──
        // （真调 DeepSeek 的冒烟入口；不联网的单元测试见 TestAll）
        String polishArg = findArg(argList, "--polish=");
        if (polishArg != null) {
            runPolishCli(root, polishArg);
            return;
        }

        // ── 第 4 步：装配数据层 ──
        CharacterRepository cards = new CharacterRepository();
        cards.reload(root); // 把 data/library/characters.json + data/cards/*.json 装进内存（模块 3）

        // 本地模型扫描：默认读 data/settings.json → comfyRoot；不联网、目录不存在也不崩
        String comfyRoot = appSettings.getComfyRoot();
        LocalModelCatalog catalog = new LocalModelCatalog(
            comfyRoot == null || comfyRoot.isBlank() ? null : Paths.get(comfyRoot));
        WorkflowGraph workflowGraph = loadWorkflowGraph(root); // 读默认节点图（模块 7），失败返回 null

        Path outputDir = root.resolve("out"); // 产物输出目录
        HistoryStore history = new HistoryStore(root.resolve("data").resolve("history.jsonl")); // 历史文件（模块 5）

        // ── 第 5 步：--models 只列本地模型就退出 ──
        if (listModels) {
            printLocalModels(catalog);
            return;
        }

        // ── 第 6 步：选后端（多态落点）──
        // 返回类型是接口 ImageBackend：后面所有代码都不关心是 ComfyUI 还是 Mock。
        ImageBackend backend = createBackend(forceOnline, forceOffline, comfyUrl, catalog,
            workflowGraph, modelName, outputDir);
        Log.info("后端：%s（可用：%s）", backend.name(), backend.isAvailable());

        // ── 第 7 步：装配业务层 ──
        PromptComposer composer = new PromptComposer();          // 提示词编排器（模块 4）
        TaskQueue queue = new TaskQueue(backend, 2, history);    // 任务队列：2 个工作线程（模块 5）

        // ── 第 8 步：按参数分流到各入口 ──
        String snapshot = findArg(argList, "--snapshot=");
        if (snapshot != null) {
            // 离屏渲染界面截图（不弹窗口，用于文档配图/自动验证）
            animlite.ui.gui.Frameshot.capture(Paths.get(snapshot).toAbsolutePath(), root,
                cards, composer, queue, history, backend, catalog, workflowGraph);
            return;
        }

        if (gui) {
            // 图形界面：把所有装配好的部件注入 MainFrame（模块 11）
            GuiApp.launch(root, cards, composer, queue, history, backend, catalog, workflowGraph);
            return;
        }

        // 控制台 / 自检：try-with-resources 保证退出时自动 close 后端和队列（释放线程池）。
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
     * 只打印建议，不写入、不提交、不产生图片（润色的「采用」在 GUI 里才发生）。
     */
    private static void runPolishCli(Path root, String draft) {
        PromptPolishService service = new PromptPolishService(root);
        System.out.println("润色模型：" + service.status());
        PolishResult result = service.polish(draft);
        if (result.isSuccess()) {
            // 成功：逐项打印原文/建议/负面建议/说明/新增标签/提示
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
            // 失败（未配置/被拒/网络错）：打印状态和原因，非 0 退出码方便脚本判断
            System.out.println("[" + result.getStatus() + "] " + result.getMessage());
            System.exit(1);
        }
    }

    /** 打印命令行帮助（--help / -h 时调用）。 */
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
        System.out.println("  --snapshot=<png>         离屏渲染界面截图");
        System.out.println("  --polish=<草稿>          调 LLM 润色一次并打印建议（需配置 llm）");
        System.out.println("  --help                   显示本帮助");
        System.out.println();
        System.out.println("角色库快照: data/library/characters.json（随项目提供，运行时不联网、不依赖其它项目）");
        System.out.println("提示: 首次使用请先看 README 或 GUI 的「帮助 → 使用引导」。");
    }

    /**
     * 列出本地扫描到的模型（磁盘扫描；不请求 ComfyUI）。
     * LoRA 太多时只显示前 15 个，其余给个总数，避免刷屏。
     */
    private static void printLocalModels(LocalModelCatalog catalog) {
        System.out.println();
        System.out.println("ComfyUI 根目录：" + (catalog.getComfyRoot() == null ? "（未配置）" : catalog.getComfyRoot()));
        System.out.println("扫描状态：" + catalog.getStatus());
        System.out.println("模型总数：" + catalog.count());
        System.out.println();
        // 按模型类别（UNET/CLIP/VAE/LORA/UPSCALE）逐类列出
        for (ModelKind kind : ModelKind.values()) {
            List<ModelEntry> list = catalog.get(kind);
            System.out.println(kind.getLabel() + "（" + list.size() + "）：");
            int shown = kind == ModelKind.LORA ? Math.min(list.size(), 15) : list.size(); // LoRA 限 15 条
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

    /**
     * 读默认节点工作流定义 data/workflow_defs/anima_default.json（模块 7）。
     * 加载失败不抛异常而是返回 null + 告警：离线演示仍能跑（Mock 不需要节点图）。
     */
    private static WorkflowGraph loadWorkflowGraph(Path root) {
        Path file = root.resolve("data").resolve("workflow_defs").resolve("anima_default.json");
        try {
            WorkflowGraph graph = WorkflowGraph.load(file);
            Log.info("节点工作流加载完成：%s（%d 个节点）", graph.getName(), graph.getNodes().size());
            return graph;
        } catch (WorkflowException | RuntimeException e) {
            Log.warn("节点工作流定义加载失败：%s（%s）", e.getMessage(), file);
            return null; // 返回 null，createBackend 里联网分支会据此报错，离线分支不受影响
        }
    }

    /** 在参数列表里找形如 "--xxx=值" 的参数，返回等号后的值；找不到返回 null。 */
    private static String findArg(List<String> args, String prefix) {
        for (String arg : args) {
            if (arg.startsWith(prefix)) {
                return arg.substring(prefix.length()); // 截掉前缀，留下值
            }
        }
        return null;
    }

    /** 定项目根目录：--root= 显式指定优先，否则用当前工作目录；都转成绝对规范路径。 */
    private static Path resolveRoot(List<String> args) {
        String explicit = findArg(args, "--root=");
        if (explicit != null) {
            return Paths.get(explicit).toAbsolutePath().normalize();
        }
        return Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
    }

    /**
     * 选后端（多态落点，答辩必讲）：
     *   --offline  强制离线（Mock）
     *   --online   强制联网（ComfyUI），连不上就报错
     *   默认       先试 ComfyUI，连不上自动回退离线，保证演示永远能跑
     * 返回值只有接口类型 ImageBackend：调用方不知道也不需要知道具体实现。
     * 想加新后端，只需再写一个实现类并在这里选它，业务代码一行不改。
     */
    private static ImageBackend createBackend(boolean forceOnline, boolean forceOffline, String comfyUrl,
                                              LocalModelCatalog catalog, WorkflowGraph graph, String modelName,
                                              Path outputDir) throws BackendException {
        // 分支①：强制离线 → 直接 Mock，不碰网络
        if (forceOffline) {
            return new MockBackend(outputDir);
        }
        // 联网必须有节点图；没有就报中文错误（而不是等提交时才炸）
        if (graph == null) {
            throw new BackendException("节点工作流定义加载失败：检查 data/workflow_defs/anima_default.json");
        }
        // 分支②：强制联网 → 只建 ComfyUI，连不上让异常抛出去
        if (forceOnline) {
            ComfyUIBackend backend = new ComfyUIBackend(comfyUrl, catalog, graph, outputDir);
            if (modelName != null && !modelName.isBlank()) {
                backend.selectModel(modelName); // 命令行指定了底模就选它
            }
            return backend;
        }
        // 分支③：默认 → 先试 ComfyUI，可用就用；不可用/初始化失败就回退 Mock
        try {
            ComfyUIBackend candidate = new ComfyUIBackend(comfyUrl, catalog, graph, outputDir);
            if (modelName != null && !modelName.isBlank()) {
                candidate.selectModel(modelName);
            }
            if (candidate.isAvailable()) { // 探测 /system_stats，连得上才算可用
                return candidate;
            }
        } catch (BackendException e) {
            Log.warn("ComfyUI 初始化失败：%s", e.getMessage());
        }
        // 走到这说明 ComfyUI 没连上或模型没就绪：回退离线，保证演示不中断
        Log.warn("没连上 %s 或本地模型未就绪，自动回退离线模式（想要真实出图请启动 ComfyUI，或加 --online）", comfyUrl);
        return new MockBackend(outputDir);
    }

    /**
     * 无交互自检：加载 -> 编排 -> 排队 -> 等完成 -> 读历史，全程打印。
     * 用于「机房没显卡也能验证整条链路」：离线 Mock 会生成占位图，流程照走。
     * 最后按「有没有任务 SUCCESS」判 PASS/FAIL。
     */
    private static void runSelftest(CharacterRepository cards, PromptComposer composer,
                                    TaskQueue queue, HistoryStore history, Path outputDir, String cardId) {
        System.out.println();
        System.out.println("================= 自检开始 =================");
        // ── 前置：得有角色卡，否则没法编排 ──
        if (cards.size() == 0) {
            System.out.println("[FAIL] 没有加载到角色卡，检查 data/cards 目录");
            return;
        }
        // 选卡：--card= 指定优先；指定了但找不到就退回第一张
        CharacterCard card = cardId == null ? cards.all().get(0) : cards.get(cardId);
        if (card == null) {
            card = cards.all().get(0);
        }
        // 用角色卡自带的默认参数（宽高/步数/CFG/seed）
        GenParams params = new GenParams(card.getDefaults().getWidth(), card.getDefaults().getHeight(),
            card.getDefaults().getSteps(), card.getDefaults().getCfg(), card.getDefaults().getSeed());

        // ── [1/4] 编排：身份块 + 参数 → PromptBundle ──
        PromptBundle bundle = composer.compose(card, params);
        System.out.println("[1/4] 提示词编排");
        System.out.println("      " + bundle.toString().replace("\n", "\n      "));

        // ── [2/4] 提交：进队列，立刻拿任务号 ──
        System.out.println("[2/4] 提交任务");
        String first = queue.submit(bundle, card.getId(), "-");
        System.out.println("      任务号 " + first);

        // ── [3/4] 等队列跑完（最多 180 秒），打印每个任务的最终状态 ──
        System.out.println("[3/4] 等待队列跑完（最多 180 秒）");
        boolean idle = queue.awaitIdle(180);
        for (TaskRecord record : queue.snapshot()) {
            System.out.println("      " + record);
        }
        System.out.println("      队列已空闲：" + idle);

        // ── [4/4] 读历史文件，确认落盘成功 ──
        System.out.println("[4/4] 读取历史文件");
        List<TaskRecord> all = history.loadAll();
        System.out.println("      历史记录 " + all.size() + " 条，文件：" + history.getFile());
        for (TaskRecord record : all) {
            System.out.println("      " + record);
        }

        // ── 判定：只要有一个任务 SUCCESS 就算 PASS ──
        boolean success = queue.snapshot().stream().anyMatch(r -> r.getState() == TaskRecord.State.SUCCESS);
        System.out.println();
        System.out.println(success ? "自检结果：PASS（产物在 " + outputDir + "）" : "自检结果：FAIL");
        System.out.println("================= 自检结束 =================");
    }
}