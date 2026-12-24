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
 * 控制台菜单：全部交互入口都在这里。
 *
 * 设计约定：
 *   - 「读取一次输入」统一走 readInt / readLine，非法输入提示后重来，绝不让程序崩掉
 *   - 每个功能一个独立方法，菜单只负责分发（课程要求：每个功能用一个单独的方法实现）
 *   - 角色仓库已有 200+ 张卡，所以先用关键字筛选再选序号（不再一次性把 200 多行打完）
 */
public class ConsoleMenu {

    private final CharacterRepository cards;
    private final PromptComposer composer;
    private final TaskQueue queue;
    private final HistoryStore history;
    private final ImageBackend backend;
    private final Scanner scanner = new Scanner(System.in);

    public ConsoleMenu(CharacterRepository cards, PromptComposer composer,
                       TaskQueue queue, HistoryStore history, ImageBackend backend) {
        this.cards = cards;
        this.composer = composer;
        this.queue = queue;
        this.history = history;
        this.backend = backend;
    }

    public void start() {
        printBanner();
        boolean running = true;
        while (running) {
            printMenu();
            int choice = readInt("请选择功能编号：", 0, 8);
            switch (choice) {
                case 0:
                    printMenu();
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
                    running = false;
                    break;
                default:
                    System.out.println("没有这个选项，请重新输入。");
            }
        }
        System.out.println("再见。输出目录里的图片和 data/history.jsonl 会保留。");
    }

    private void printBanner() {
        System.out.println("==============================================");
        System.out.println("  Anima Lite —— 角色库驱动的出图任务管理器");
        System.out.println("  Anima 快照 " + cards.getLibraryCount() + " 张 + 自定义 " + cards.getCustomCount()
            + " 张 · 后端 " + backend.name());
        Object generatedAt = cards.getLibraryMeta().get("generatedAt");
        if (generatedAt != null) {
            System.out.println("  角色库快照生成时间: " + generatedAt);
        }
        System.out.println("==============================================");
    }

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

    private void listCards() {
        String kw = readLine("按关键字筛选（ID/中文名/英文名/作品/标签，回车=全部，0=返回）：");
        if ("0".equals(kw)) {
            return;
        }
        List<CharacterCard> list = cards.search(kw);
        if (list.isEmpty()) {
            System.out.println("没有匹配「" + kw + "」的角色。");
            return;
        }
        int shown = Math.min(30, list.size());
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
            System.out.println("… 共 " + list.size() + " 张，显示前 " + shown + " 张；输入更精确的关键字可以看更多。");
        }
        System.out.println("提示：序号只在本次列表有效；提交/预览时会再次让你筛选并选择。");
    }

    private void previewPrompt() {
        CharacterCard card = pickCard();
        if (card == null) {
            return;
        }
        try {
            System.out.println();
            System.out.println(new RefCard(card).renderText());
            PromptBundle bundle = composer.compose(card, copyOf(card.getDefaults()));
            System.out.println("---- 编排结果 ----");
            System.out.println(bundle);
            System.out.println("提示：场景/光照/动作等创作层请在 GUI 的「创作词」里写，或先「润色…」。");
        } catch (IllegalArgumentException e) {
            System.out.println("参数不合法：" + e.getMessage());
        }
    }

    private void generateOne() {
        CharacterCard card = pickCard();
        if (card == null) {
            return;
        }
        try {
            GenParams params = copyOf(card.getDefaults());
            PromptBundle bundle = composer.compose(card, params);
            System.out.println();
            System.out.println(new RefCard(card).renderText());
            System.out.println("即将提交：");
            System.out.println(bundle);
            if (!confirm("确认提交？(y/N) ")) {
                System.out.println("已取消。");
                return;
            }
            String taskId = queue.submit(bundle, card.getId(), "-");
            System.out.println("已提交，任务号 " + taskId + "（后台线程处理，可用 4 查看进度）");
        } catch (IllegalArgumentException e) {
            System.out.println("参数不合法：" + e.getMessage());
        }
    }

    private void showQueue() {
        List<TaskRecord> list = queue.snapshot();
        System.out.println();
        if (list.isEmpty()) {
            System.out.println("本次运行还没有提交过任务。");
            return;
        }
        System.out.println("运行中/排队中：" + queue.runningCount() + " 个");
        for (TaskRecord record : list) {
            System.out.println("  " + record);
        }
    }

    private void showHistory() {
        List<TaskRecord> all = history.loadAll();
        System.out.println();
        if (all.isEmpty()) {
            System.out.println("历史文件还是空的（" + history.getFile() + "）。");
            return;
        }
        List<TaskRecord> sorted = history.sortedByDurationDesc(all);
        System.out.println("共 " + sorted.size() + " 条记录，按耗时从长到短：");
        for (TaskRecord record : sorted) {
            String cost = record.durationMs() > 0 ? (record.durationMs() / 1000.0) + "s" : "-";
            System.out.printf("  [%-4s] %-6s %-20s %-18s %8s  %s%n",
                record.getState().getLabel(), record.getTaskId(), record.getCardId(),
                record.getCreative(), cost, record.getOutputPath() == null ? "" : record.getOutputPath());
        }
    }

    private void showBackendInfo() {
        System.out.println();
        System.out.println("后端：" + backend.name());
        System.out.println("可用：" + (backend.isAvailable() ? "是" : "否（检查 ComfyUI 是否在 127.0.0.1:8188 运行）"));
        System.out.println("角色库：Anima 快照 " + cards.getLibraryCount() + " 张（只读）+ 自定义 "
            + cards.getCustomCount() + " 张");
        Object version = cards.getLibraryMeta().get("filterVersion");
        if (version != null) {
            System.out.println("快照过滤版本：" + version);
        }
    }

    private void printGuide() {
        System.out.println();
        System.out.println("================ 使用引导 ================");
        System.out.println("1. 菜单 1 浏览/搜索角色库（中文名/英文名/作品/标签 关键字）；");
        System.out.println("2. 菜单 2 预览提示词（角色 refcard → prompt）；");
        System.out.println("3. 菜单 3 选角色后提交任务；4/5 看队列与历史；");
        System.out.println("   场景/光照/动作等创作层在 GUI 的「创作词」里写，不再有场景预设；");
        System.out.println("4. 本地角色数据在 data/library/characters.json（Anima 角色库快照，只读）；");
        System.out.println("   想加角色 → 在 GUI 点「采集新角色（自动整理并入库）…」（联网查 Danbooru）或「手动新增角色…」（不联网），都不需要 Anima 后端。");
        System.out.println("6. 后端为 Mock(离线占位) 时只会生成占位图——这是故意让无显卡环境也能演示；");
        System.out.println("   真实出图需要启动 ComfyUI（默认 127.0.0.1:8188）后用 run.bat 在线运行。");
        System.out.println("7. 采集/快照/refcard 的详细设计见 docs/角色库模块-功能说明与实现思路.md。");
        System.out.println("==========================================");
    }

    // ---------------------------------------------------------------- 输入助手

    private CharacterCard pickCard() {
        List<CharacterCard> list = cards.all();
        if (list.isEmpty()) {
            System.out.println("没有可用的角色卡。");
            return null;
        }
        String keyword = "";
        while (true) {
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
            String line = readLine("输入序号选择 / 输入关键字继续筛选 / 0 返回：");
            if ("0".equals(line)) {
                return null;
            }
            if (line.matches("\\d+")) {
                int index = Integer.parseInt(line);
                if (index >= 1 && index <= list.size()) {
                    return list.get(index - 1);
                }
                System.out.println("序号超出范围，请重新输入。");
            } else {
                keyword = line;
            }
        }
    }

    /** 读整数并做区间校验；非法输入不会抛到上层。 */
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

    /** 读一行；空行直接返回空串（调用方按语义处理）。 */
    private String readLine(String prompt) {
        System.out.print(prompt);
        String line = scanner.hasNextLine() ? scanner.nextLine().trim() : "";
        return line;
    }

    private boolean confirm(String prompt) {
        String line = readLine(prompt);
        return line.equalsIgnoreCase("y") || line.equalsIgnoreCase("yes");
    }

    /** 复制一份默认参数，避免改动角色卡上的原始默认值。 */
    private static GenParams copyOf(GenParams source) {
        return new GenParams(source.getWidth(), source.getHeight(), source.getSteps(), source.getCfg(), source.getSeed());
    }
}
