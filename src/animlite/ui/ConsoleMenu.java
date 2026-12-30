package animlite.ui;

import animlite.backend.ImageBackend;
import animlite.model.CharacterCard;
import animlite.model.GenParams;
import animlite.model.RefCard;
import animlite.model.TaskRecord;
import animlite.service.CharacterRepository;
import animlite.service.HistoryStore;
import animlite.service.PromptBundle;
import animlite.service.PromptComposer;
import animlite.service.TaskQueue;

import java.util.List;
import java.util.Locale;
import java.util.Scanner;

/**
 * ═══ 模块 11 · 界面 ═══
 *
 * 【一句话】控制台前端：一个 while+switch 的文本主菜单，把浏览角色、预览提示词、
 *           提交任务、看队列/历史、后端状态等功能分发到各自的方法。
 * 【主流程位置】Main#main 不带 --gui 时 new 本类并 start()；与 GUI（MainFrame）是
 *              同一套 service 的两个前端——都调模块 3 角色库、模块 4 编排器、
 *              模块 5 队列/历史、模块 6 后端接口，业务代码零重复。
 * 【课程知识点】菜单循环 + switch 分发、Scanner 标准输入、防御式输入校验
 *              （readInt/readLine 兜底非法输入）、printf 格式化对齐、正则判断数字。
 * 【建议读法】start()（主循环骨架）→ generateOne()（最完整的一条业务链：选卡→编排
 *              →确认→提交）→ pickCard()（筛选+序号的交互设计）→ readInt/readLine
 *              （输入永不崩的兜底写法）。
 *
 * <p>设计约定：
 *   - 「读取一次输入」统一走 readInt / readLine，非法输入提示后重来，绝不让程序崩掉
 *   - 每个功能一个独立方法，菜单只负责分发（课程要求：每个功能用一个单独的方法实现）
 *   - 角色仓库已有 200+ 张卡，所以先用关键字筛选再选序号（不再一次性把 200 多行打完）</p>
 */
public class ConsoleMenu {

    // ── 依赖（构造注入，与 MainFrame 拿到的是同一批对象——两个前端共享同一套服务）──
    private final CharacterRepository cards;   // 模块 3：角色库（快照 + 本地卡）
    private final PromptComposer composer;     // 模块 4：提示词编排
    private final TaskQueue queue;             // 模块 5：任务队列（后台线程出图）
    private final HistoryStore history;        // 模块 5：历史落盘 data/history.jsonl
    private final ImageBackend backend;        // 模块 6：后端接口（只用来查名字/可用性，不直接调 submit）
    private final Scanner scanner = new Scanner(System.in); // 标准输入唯一入口，全类共用一个

    /**
     * 建菜单。调用方：Main#main 装配完成后 new 一次。
     * 五个依赖全部由外部注入，本类自己不 new 任何服务——所以 GUI 和控制台行为一致。
     */
    public ConsoleMenu(CharacterRepository cards, PromptComposer composer,
                       TaskQueue queue, HistoryStore history, ImageBackend backend) {
        this.cards = cards;
        this.composer = composer;
        this.queue = queue;
        this.history = history;
        this.backend = backend;
    }

    /**
     * 主循环：打印横幅 → 反复「显示菜单 → 读编号 → switch 分发」直到选 8 退出。
     * 调用方：Main#main（try-with-resources 里，返回后自动 close 队列和后端）。
     */
    public void start() {
        printBanner();
        boolean running = true;
        while (running) {
            printMenu();
            int choice = readInt("请选择功能编号：", 0, 8); // 区间校验在 readInt 里，这里拿到的必是合法值
            // switch 只做分发，每个功能的具体逻辑在独立方法里（课程要求的结构）。
            switch (choice) {
                case 0:
                    printMenu(); // 0 = 重显菜单（readInt 允许 0，给「只想再看一眼菜单」用）
                    break;
                case 1:
                    listCards();
                    break;
                case 2:
                    previewPrompt();
                    break;
                case 3:
                    generateOne();
                    break;
                case 4:
                    showQueue();
                    break;
                case 5:
                    showHistory();
                    break;
                case 6:
                    showBackendInfo();
                    break;
                case 7:
                    printGuide();
                    break;
                case 8:
                    running = false; // 唯一的退出出口：跳出 while
                    break;
                default:
                    System.out.println("没有这个选项，请重新输入。"); // 理论上到不了（readInt 已限区间），防御性兜底
            }
        }
        System.out.println("再见。输出目录里的图片和 data/history.jsonl 会保留。");
    }

    /** 开场横幅：项目名 + 角色库规模 + 当前后端，让用户一进来就知道环境状态。start() 调一次。 */
    private void printBanner() {
        System.out.println("==============================================");
        System.out.println("  Anima Lite —— 角色库驱动的出图任务管理器");
        System.out.println("  角色库快照 " + cards.getLibraryCount() + " 张 + 本地卡 " + cards.getCustomCount()
            + " 张 · 后端 " + backend.name());
        Object generatedAt = cards.getLibraryMeta().get("generatedAt"); // 快照元数据可能没有该键，判空再打
        if (generatedAt != null) {
            System.out.println("  角色库快照生成时间: " + generatedAt);
        }
        System.out.println("==============================================");
    }

    /** 打印主菜单选项列表。每轮循环开头和选 0 时调用。 */
    private void printMenu() {
        System.out.println();
        System.out.println("---- 主菜单 ----");
        System.out.println(" 1. 浏览 / 搜索角色库");
        System.out.println(" 2. 预览提示词（refcard → prompt）");
        System.out.println(" 3. 提交出图任务");
        System.out.println(" 4. 查看任务队列");
        System.out.println(" 5. 查看历史记录（按耗时排序）");
        System.out.println(" 6. 后端状态");
        System.out.println(" 7. 使用引导");
        System.out.println(" 8. 退出");
        System.out.println("   注：控制台不设场景预设；场景/光照/动作等创作层在 GUI 的创作词里写。");
    }

    // ---------------------------------------------------------------- 各功能

    /**
     * 功能 1：按关键字浏览角色库（只看不选）。
     * 200+ 张卡不能全打：先筛选、最多列 30 行，超出提示换更精确的关键字。
     */
    private void listCards() {
        String kw = readLine("按关键字筛选（ID/中文名/英文名/作品/标签，回车=全部，0=返回）：");
        if ("0".equals(kw)) {
            return; // 0 = 放弃浏览回主菜单
        }
        List<CharacterCard> list = cards.search(kw); // 模块 3 的多字段模糊搜索；空串=全部
        if (list.isEmpty()) {
            System.out.println("没有匹配「" + kw + "」的角色。");
            return;
        }
        int shown = Math.min(30, list.size()); // 刷屏保护：最多 30 行
        System.out.println();
        // printf 定宽左对齐（%-Ns）拼出表格；中文宽度不齐是控制台已知局限，够用即可
        System.out.printf("%-4s %-16s %-22s %-20s %-8s %s%n",
            "序号", "名称", "英文名", "作品", "形态", "标签数");
        for (int i = 0; i < shown; i++) {
            CharacterCard card = list.get(i);
            System.out.printf("%-4d %-16s %-22s %-20s %-8s %d%n",
                i + 1, card.getName(), card.getNameEn(),
                card.getWorkName().isEmpty() ? card.getSeries() : card.getWorkName(), // 作品名缺失退回系列名
                card.getMorph(), card.getTags().size());
        }
        if (list.size() > shown) {
            System.out.println("… 共 " + list.size() + " 张，显示前 " + shown + " 张；输入更精确的关键字可以看更多。");
        }
        System.out.println("提示：序号只在本次列表有效；提交/预览时会再次让你筛选并选择。");
    }

    /**
     * 功能 2：预览提示词（不提交）。选卡 → 打印 refcard → 调模块 4 编排 → 打印结果。
     * 让用户提交前先看清「身份块 + 默认参数」会拼出什么。
     */
    private void previewPrompt() {
        CharacterCard card = pickCard();
        if (card == null) {
            return; // 用户在选卡环节按 0 返回
        }
        try {
            System.out.println();
            System.out.println(new RefCard(card).renderText()); // 角色参考卡的文本渲染（模块 3）
            // copyOf：复制默认参数再编排，避免后续改动污染角色卡原始默认值
            PromptBundle bundle = composer.compose(card, copyOf(card.getDefaults()));
            System.out.println("---- 编排结果 ----");
            System.out.println(bundle);
            System.out.println("提示：场景/光照/动作等创作层请在 GUI 的「创作词」里写，或先「润色…」。");
        } catch (IllegalArgumentException e) {
            // 编排器的防御式校验（卡/参数不合法）在这里接住：中文提示后回菜单，不崩
            System.out.println("参数不合法：" + e.getMessage());
        }
    }

    /**
     * 功能 3：提交出图任务——控制台版的完整业务链。
     * 选卡 → 编排 → 展示确认 → queue.submit（模块 5）立刻拿任务号返回。
     * 真正的出图在队列工作线程里跑，这里不等待（用功能 4 看进度）。
     */
    private void generateOne() {
        CharacterCard card = pickCard();
        if (card == null) {
            return;
        }
        try {
            GenParams params = copyOf(card.getDefaults()); // 控制台不改参数，直接用卡上默认值的副本
            PromptBundle bundle = composer.compose(card, params); // 模块 4：身份块（控制台不加创作词）
            System.out.println();
            System.out.println(new RefCard(card).renderText());
            System.out.println("即将提交：");
            System.out.println(bundle);
            // 提交前人工确认：默认 N（直接回车=取消），防误触
            if (!confirm("确认提交？(y/N) ")) {
                System.out.println("已取消。");
                return;
            }
            // 模块 5 入口：安全校验→建档→丢线程池，立刻返回任务号；创作摘要记 "-"（控制台无创作词）
            String taskId = queue.submit(bundle, card.getId(), "-");
            System.out.println("已提交，任务号 " + taskId + "（后台线程处理，可用 4 查看进度）");
        } catch (IllegalArgumentException e) {
            // 两种来源都在这接住：编排参数不合法 / SafetyGuard 拦截（submit 抛出）
            System.out.println("参数不合法：" + e.getMessage());
        }
    }

    /** 功能 4：查看本次运行的任务队列（内存态）。读模块 5 的 snapshot，不碰历史文件。 */
    private void showQueue() {
        List<TaskRecord> list = queue.snapshot(); // 按提交顺序的只读快照
        System.out.println();
        if (list.isEmpty()) {
            System.out.println("本次运行还没有提交过任务。");
            return;
        }
        System.out.println("运行中/排队中：" + queue.runningCount() + " 个");
        for (TaskRecord record : list) {
            System.out.println("  " + record); // TaskRecord.toString 已拼好状态/耗时/产物
        }
    }

    /**
     * 功能 5：查看历史记录（跨运行的落盘档案）。读模块 5 的 HistoryStore，
     * 按耗时从长到短排——与 GUI 的 HistoryDialog 是同一份数据的两个前端。
     */
    private void showHistory() {
        List<TaskRecord> all = history.loadAll(); // 逐行解析 data/history.jsonl
        System.out.println();
        if (all.isEmpty()) {
            System.out.println("历史文件还是空的（" + history.getFile() + "）。");
            return;
        }
        List<TaskRecord> sorted = history.sortedByDurationDesc(all); // 排序逻辑在服务层，前端只管打印
        System.out.println("共 " + sorted.size() + " 条记录，按耗时从长到短：");
        for (TaskRecord record : sorted) {
            String cost = record.durationMs() > 0 ? (record.durationMs() / 1000.0) + "s" : "-"; // 未完成显示 "-"
            System.out.printf("  [%-4s] %-6s %-20s %-18s %8s  %s%n",
                record.getState().getLabel(), record.getTaskId(), record.getCardId(),
                record.getCreative(), cost, record.getOutputPath() == null ? "" : record.getOutputPath());
        }
    }

    /** 功能 6：后端与角色库状态一览。只读查询（name/isAvailable），不发起出图请求。 */
    private void showBackendInfo() {
        System.out.println();
        System.out.println("后端：" + backend.name());
        System.out.println("可用：" + (backend.isAvailable() ? "是" : "否（检查 ComfyUI 是否在 127.0.0.1:8188 运行）"));
        System.out.println("角色库：快照 " + cards.getLibraryCount() + " 张（只读）+ 本地 / 自定义 "
            + cards.getCustomCount() + " 张");
        Object version = cards.getLibraryMeta().get("filterVersion"); // 元数据键可能不存在，判空
        if (version != null) {
            System.out.println("快照过滤版本：" + version);
        }
    }

    /** 功能 7：控制台版使用引导（对应 GUI 的 GuideDialog，内容按文本菜单改写）。 */
    private void printGuide() {
        System.out.println();
        System.out.println("================ 使用引导 ================");
        System.out.println("1. 菜单 1 浏览/搜索角色库（中文名/英文名/作品/标签 关键字）；");
        System.out.println("2. 菜单 2 预览提示词（角色 refcard → prompt）；");
        System.out.println("3. 菜单 3 选角色后提交任务；4/5 看队列与历史；");
        System.out.println("   场景/光照/动作等创作层在 GUI 的「创作词」里写，不再有场景预设；");
        System.out.println("4. 角色库快照在 data/library/characters.json（只读，随项目提供）；");
        System.out.println("   想加角色 → 在 GUI 点「采集新角色（自动整理并入库）…」（联网查 Danbooru）或「手动新增角色…」（不联网）。");
        System.out.println("5. 后端为 Mock(离线占位) 时只会生成占位图——这是故意让无显卡环境也能演示；");
        System.out.println("   真实出图需要启动 ComfyUI（默认 127.0.0.1:8188）后用 run.bat 在线运行。");
        System.out.println("6. 采集/快照/refcard 的详细设计见 docs/角色库模块-功能说明与实现思路.md。");
        System.out.println("==========================================");
    }

    // ---------------------------------------------------------------- 输入助手

    /**
     * 交互式选卡：关键字筛选与序号选择混在同一个输入框里——
     * 纯数字当序号（在当前筛选结果里选），其它文本当新关键字（重新筛选），0 返回。
     * 调用方：previewPrompt / generateOne。返回 null 表示用户放弃。
     */
    private CharacterCard pickCard() {
        List<CharacterCard> list = cards.all();
        if (list.isEmpty()) {
            System.out.println("没有可用的角色卡。");
            return null;
        }
        String keyword = ""; // 初始空关键字 = 全量列表
        while (true) {
            // ── 每轮先按当前关键字刷新并列出（最多 20 行，比浏览功能更紧凑）──
            list = cards.search(keyword);
            if (list.isEmpty()) {
                System.out.println("没有匹配「" + keyword + "」的角色。");
            } else {
                int shown = Math.min(20, list.size());
                System.out.println();
                System.out.printf("%-4s %-16s %-22s %-20s %-8s %s%n",
                    "序号", "名称", "英文名", "作品", "形态", "标签数");
                for (int i = 0; i < shown; i++) {
                    CharacterCard card = list.get(i);
                    System.out.printf("%-4d %-16s %-22s %-20s %-8s %d%n",
                        i + 1, card.getName(), card.getNameEn(),
                        card.getWorkName().isEmpty() ? card.getSeries() : card.getWorkName(),
                        card.getMorph(), card.getTags().size());
                }
                if (list.size() > shown) {
                    System.out.println("… 共 " + list.size() + " 张，只显示前 " + shown + " 张；输入关键字继续筛选。");
                }
            }
            // ── 读一次输入并分流：0 返回 / 数字选卡 / 其它当关键字 ──
            String line = readLine("输入序号选择 / 输入关键字继续筛选 / 0 返回：");
            if ("0".equals(line)) {
                return null;
            }
            if (line.matches("\\d+")) { // 正则：整行全是数字才当序号（"3a" 会被当关键字）
                int index = Integer.parseInt(line);
                if (index >= 1 && index <= list.size()) {
                    return list.get(index - 1); // 序号从 1 起，列表下标从 0 起
                }
                System.out.println("序号超出范围，请重新输入。");
            } else {
                keyword = line; // 换关键字，下一轮 while 重新筛选
            }
        }
    }

    /**
     * 读整数并做区间校验；非法输入不会抛到上层。
     * 非数字（NumberFormatException）和越界都提示后重读，直到拿到合法值——
     * 这是「菜单永不因输入崩掉」的关键兜底。
     */
    private int readInt(String prompt, int min, int max) {
        while (true) {
            String line = readLine(prompt);
            try {
                int value = Integer.parseInt(line);
                if (value < min || value > max) {
                    System.out.println("  请输入 " + min + " 到 " + max + " 之间的数字。");
                    continue;
                }
                return value;
            } catch (NumberFormatException e) {
                System.out.println("  「" + line + "」不是数字，请重新输入。");
            }
        }
    }

    /**
     * 读一行；空行直接返回空串（调用方按语义处理）。
     * hasNextLine 判流结束（如输入被重定向且读完）：返回空串而不是抛 NoSuchElementException。
     */
    private String readLine(String prompt) {
        System.out.print(prompt); // print 不换行：光标停在提示语后等输入
        String line = scanner.hasNextLine() ? scanner.nextLine().trim() : "";
        return line;
    }

    /** y/N 确认：只有 y/yes（忽略大小写）算同意，其它一切输入（含直接回车）都算取消。 */
    private boolean confirm(String prompt) {
        String line = readLine(prompt);
        return line.equalsIgnoreCase("y") || line.equalsIgnoreCase("yes");
    }

    /** 复制一份默认参数，避免改动角色卡上的原始默认值（GenParams 可变，必须防御性拷贝）。 */
    private static GenParams copyOf(GenParams source) {
        return new GenParams(source.getWidth(), source.getHeight(), source.getSteps(), source.getCfg(), source.getSeed());
    }
}
