package animlite.service;

import animlite.exception.CardParseException;
import animlite.model.CharacterCard;
import animlite.model.GenParams;
import animlite.util.Json;
import animlite.util.Log;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * ═══ 模块 3 · 数据模型与角色库 ═══
 *
 * 【一句话】角色卡仓库：把「角色库快照 + 本地角色卡」两层 JSON 数据装进一个保序的内存 Map，
 *           提供按 id 查、全量列、关键字搜索；坏卡跳过不崩，id 重复保留先加载的。
 * 【主流程位置】上游：模块 1 Main#main 装配时 reload(root)、模块 11 MainFrame#reloadAll 菜单重载；
 *              下游：模块 4 PromptComposer#compose 用的 CharacterCard 从这里取，
 *              模块 11 MainFrame / ConsoleMenu 的列表 / 搜索 / 详情读 all() / search() / get()。
 * 【课程知识点】LinkedHashMap（O(1) 查询 + 保持加载顺序）、Files.list 流式扫目录（try-with-resources 关流）、
 *              受检异常 CardParseException 的「跳过坏卡」容错、防御式只读视图、Locale.ROOT 大小写归一。
 * 【建议读法】reload()（两层加载主线）→ loadLibrary() / loadFolder()（两种来源的容错差异）
 *              → fromJson()（一张卡怎么从 JSON 长出来，核心）→ search() / matches()（搜索）。
 *
 * <p>2026-12 起的数据来源有两层：
 *   1. data/library/characters.json —— 随项目提供的 base 形态角色库快照（只读）；
 *   2. data/cards/*.json           —— Java 本地采集（source=local）与历史自定义卡（source=custom）。
 * 两个来源合在一个 LinkedHashMap 里，快照先加载；id 重复时保留先加载的那张。
 * 存储选型是「内存集合（LinkedHashMap）」（课程要求三选一之一），
 * 好处是查询 O(1) 且保持文件加载顺序；坏处是重启即丢，所以原始数据始终以文件为准。</p>
 */
public class CharacterRepository {

    // ── 内存主存储：id → 角色卡。LinkedHashMap = 哈希查询 O(1) + 链表保插入顺序（快照在前、本地卡按文件名序在后）──
    private final Map<String, CharacterCard> cards = new LinkedHashMap<>();
    private int skipped;       // 本次加载跳过的坏卡 / 重复卡计数（界面 / 控制台展示用）
    private int libraryCount;  // 其中来自快照的张数（本地卡数 = size - libraryCount）
    private Map<String, Object> libraryMeta = Map.of(); // 快照 meta（generatedAt / filterVersion…）；无快照时空 Map

    /**
     * 兼容旧入口：清空后只加载一个 cards 目录（data/cards）——不再带角色库快照。
     * 正常启动请用 {@link #reload(Path)}。当前主流程无调用方（Main#main 走 reload），保留供旧代码 / 测试使用。
     */
    public void loadAll(Path dir) {
        // ── 重置全部状态：重载不是追加，先清空再装 ──
        cards.clear();
        skipped = 0;
        libraryCount = 0;
        libraryMeta = Map.of();
        loadFolder(dir);
        Log.info("角色卡加载完成：成功 %d 张，跳过 %d 张", cards.size(), skipped);
    }

    /**
     * 完整重载：先读角色库快照（若存在），再读本地角色卡目录（data/cards）。
     * 调用方：模块 1 Main#main（启动装配）、模块 11 MainFrame#reloadAll（「重新加载角色库」菜单）。
     * 快照缺失只告警不崩（退化成只加载本地卡）；加载顺序决定 id 冲突时谁留下（快照优先）。
     */
    public void reload(Path root) {
        // ── 第 1 步：重置状态（同 loadAll，重载 = 清空重建）──
        cards.clear();
        skipped = 0;
        libraryCount = 0;
        libraryMeta = Map.of();

        // ── 第 2 步：先装快照（只读数据源，排前面）──
        Path libraryFile = root.resolve("data").resolve("library").resolve("characters.json");
        if (Files.isRegularFile(libraryFile)) {
            loadLibrary(libraryFile);
        } else {
            Log.warn("没有找到角色库快照：%s", libraryFile);
            Log.warn("请确认 data/library/characters.json 在项目里；现在只能加载 data/cards 下的角色卡。");
        }
        // ── 第 3 步：再装本地卡目录（采集卡 / 自定义卡；与快照同 id 的会被跳过）──
        loadFolder(root.resolve("data").resolve("cards"));
        Log.info("角色库加载完成：快照 %d 张 + 本地卡 %d 张，跳过 %d 张",
            libraryCount, cards.size() - libraryCount, skipped);
    }

    /**
     * 读取角色库快照：schema=animlite.library.v1。单条损坏只跳过该条。
     * 只被 reload() 调用。容错分两层：单条记录 catch CardParseException | RuntimeException（坏一条跳一条）；
     * 整个文件 catch IOException / RuntimeException（读不了 / 解析不了只记错误日志，不影响后续本地卡加载）。
     */
    private void loadLibrary(Path file) {
        try {
            // ── 第 1 步：整文件读成文本再解析（UTF-8；Json 是模块 2 手写解析器）──
            String text = Files.readString(file, StandardCharsets.UTF_8);
            Map<String, Object> root = Json.asObject(Json.parse(text));
            // ── 第 2 步：取 meta（可选；不是对象就忽略，保持空 Map）──
            Object metaRaw = root.get("meta");
            if (metaRaw instanceof Map<?, ?>) {
                libraryMeta = Json.asObject(metaRaw);
            }
            // ── 第 3 步：characters 必须是数组，缺了按整文件损坏处理 ──
            Object listRaw = root.get("characters");
            if (!(listRaw instanceof List<?>)) {
                throw new IllegalArgumentException("快照缺少 characters 数组");
            }
            // ── 第 4 步：逐条构造角色卡；坏条 / 重复条跳过计数，好条进 Map ──
            for (Object item : Json.asArray(listRaw)) {
                try {
                    CharacterCard card = fromJson(Json.asObject(item));
                    if (cards.containsKey(card.getId())) {
                        Log.warn("角色卡 id 重复，已跳过：%s", card.getId()); // 保留先加载的（快照内部重复也照此处理）
                        skipped++;
                        continue;
                    }
                    cards.put(card.getId(), card);
                    libraryCount++; // 只有快照来源才计入 libraryCount
                } catch (CardParseException | RuntimeException e) {
                    skipped++; // 单条坏不致命：跳过继续下一条（多异常 catch 合并两类失败）
                    Log.warn("跳过损坏的角色库记录：%s", e.getMessage());
                }
            }
            Log.info("角色库快照：%d 张（%s）", libraryCount,
                String.valueOf(libraryMeta.getOrDefault("filterVersion", "?")));
        } catch (IOException e) {
            Log.error("读取角色库快照失败：%s", e.getMessage()); // 文件级失败：只记日志，reload 继续装本地卡
        } catch (RuntimeException e) {
            Log.error("解析角色库快照失败：%s", e.getMessage());
        }
    }

    /**
     * 加载一个目录下所有 .json（本地采集卡 / 自定义卡）；单个文件坏掉只跳过并告警，不影响其它卡片。
     * 调用方：reload()（data/cards）、loadAll()（兼容入口）。
     * 文件按文件名排序后加载 → 本地卡顺序稳定；与快照同 id 的卡被跳过（快照优先）。
     * 容错：逐文件同时 catch CardParseException 与 RuntimeException——fromJson 里的数值解析等
     * 也可能抛其它运行时异常（如 params 数字字符串非法时 Json 助手抛的 NumberFormatException）；
     * 与 loadLibrary 一样「坏一个跳一个」，不让单张坏卡打断整个启动。
     */
    private void loadFolder(Path dir) {
        if (!Files.isDirectory(dir)) {
            Log.warn("角色卡目录不存在：%s", dir); // 目录缺失不崩：首次运行可能还没有 data/cards
            return;
        }
        try {
            // ── 第 1 步：扫目录收 .json 文件并排序（Files.list 返回 Stream，必须关流，try-with-resources 兜底）──
            List<Path> files = new ArrayList<>();
            try (var stream = Files.list(dir)) {
                stream.filter(p -> p.toString().endsWith(".json")).sorted().forEach(files::add); // 过滤 + 排序 + 收集
            }
            // ── 第 2 步：逐文件加载；坏卡跳过计数，重复 id 保留先加载的 ──
            for (Path file : files) {
                try {
                    CharacterCard card = loadOne(file);
                    if (cards.containsKey(card.getId())) {
                        Log.warn("角色卡 id 重复，已跳过：%s", card.getId()); // 快照先装，同 id 本地卡让位
                        skipped++;
                        continue;
                    }
                    cards.put(card.getId(), card);
                } catch (CardParseException | RuntimeException e) {
                    skipped++; // 单文件坏不致命：跳过继续下一个（含数值解析等运行时异常）
                    Log.warn("跳过损坏的角色卡 %s：%s", file.getFileName(), e.getMessage());
                }
            }
        } catch (IOException e) {
            Log.error("扫描角色卡目录失败：%s", e.getMessage()); // 目录级 IO 失败只记日志
        }
    }

    /**
     * 读单个角色卡文件：读取 → 解析 → 构造，三步各自把底层异常包成 CardParseException（异常链保留 cause）。
     * 只被 loadFolder() 调用；失败由调用方跳过该文件。
     */
    private CharacterCard loadOne(Path file) throws CardParseException {
        // ── 第 1 步：读文本；IO 失败包成业务异常 ──
        String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new CardParseException("读取失败：" + file.getFileName(), e);
        }
        // ── 第 2 步：解析 JSON；格式错误（RuntimeException）包成业务异常 ──
        Map<String, Object> root;
        try {
            root = Json.asObject(Json.parse(text));
        } catch (RuntimeException e) {
            throw new CardParseException("JSON 格式错误：" + e.getMessage(), e);
        }
        // ── 第 3 步：字段 → 对象（缺 id 等业务校验失败也抛 CardParseException）──
        return fromJson(root);
    }

    /**
     * 旧卡 JSON 与角色库快照记录都走这里（快照缺 series/character 时从 work/nameEn 回退）。
     * 调用方：loadOne()（本地卡）、loadLibrary()（快照记录）——两种来源共用一套构造逻辑。
     * 失败行为：缺 id 抛 CardParseException；其余字段缺省给兜底值，宽容加载。
     */
    private CharacterCard fromJson(Map<String, Object> root) throws CardParseException {
        // ── 第 1 步：id 是硬要求（主键），缺了这张卡就没法要 ──
        String id = Json.string(root, "id");
        if (id == null || id.isBlank()) {
            throw new CardParseException("缺少 id 字段", null);
        }
        // ── 第 2 步：旧卡三字段 + 快照回退链（series←work、character←nameEn、morph←default、name←id）──
        String series = Json.string(root, "series", "");
        if (series.isBlank()) {
            series = Json.string(root, "work", ""); // 快照用 work 字段：回退兼容
        }
        String character = Json.string(root, "character", "");
        if (character.isBlank()) {
            character = Json.string(root, "nameEn", ""); // 快照用 nameEn 字段：回退兼容
        }
        String morph = Json.string(root, "morph", "default");
        CharacterCard card = new CharacterCard(id, Json.string(root, "name", id), series, character, morph);
        // ── 第 3 步：快照扩展字段逐个填（setter 内部做 null/trim 归一）──
        card.setNameEn(Json.string(root, "nameEn", ""));
        card.setWorkName(Json.string(root, "workName", ""));
        card.setTrigger(Json.string(root, "trigger", ""));
        card.setSubject(Json.string(root, "subject", ""));
        card.setSource(Json.string(root, "source", "custom"));
        card.setStatus(Json.string(root, "status", ""));

        // ── 第 4 步：分类标签（tagsByCategory 对象 → 逐类逐条 addCategoryTag；不是对象就忽略）──
        Object tagsByCategory = root.get("tagsByCategory");
        if (tagsByCategory instanceof Map<?, ?>) {
            for (Map.Entry<String, Object> e : Json.asObject(tagsByCategory).entrySet()) {
                for (String tag : Json.asStringList(e.getValue())) {
                    card.addCategoryTag(e.getKey(), tag);
                }
            }
        }
        // ── 第 5 步：扁平正向标签（身份块的真正来源）──
        for (String tag : Json.asStringList(root.get("tags"))) {
            card.addTag(tag);
        }
        // 个别快照/手工卡可能只有分类没有扁平 tags：从分类补一份，保证 toPromptBlock 不丢标签
        if (card.getTags().isEmpty()) {
            for (List<String> list : card.getTagsByCategory().values()) {
                for (String tag : list) {
                    card.addTag(tag);
                }
            }
        }
        // subject 里的 1girl/solo 如果在 flat tags 里缺失，也补进去（身份块主体段不丢）
        for (String part : card.getSubject().split(",")) {
            String t = part.trim();
            if (!t.isEmpty() && !card.getTags().contains(t)) {
                card.addTag(t);
            }
        }
        // ── 第 6 步：look 名字 / 负面词（都是字符串数组，缺省空列表）──
        for (String look : Json.asStringList(root.get("looks"))) {
            card.addLook(look);
        }
        for (String tag : Json.asStringList(root.get("negative"))) {
            card.addNegative(tag);
        }
        // 可选：loras: [{"name":"...", "strength":0.8}]
        // ── 第 7 步：LoRA 数组（对象数组；无名条目跳过，强度缺省 1.0）──
        if (root.get("loras") instanceof List<?>) {
            for (Object item : Json.asArray(root.get("loras"))) {
                if (item instanceof Map<?, ?>) {
                    Map<String, Object> lora = Json.asObject(item);
                    String loraName = Json.string(lora, "name");
                    if (loraName != null && !loraName.isBlank()) {
                        card.addLora(new animlite.model.LoraSpec(loraName, Json.decimal(lora, "strength", 1.0)));
                    }
                }
            }
        }
        // ── 第 8 步：默认参数覆写（params 对象可选；逐字段「有就用、没有保留卡默认」）──
        if (root.get("params") instanceof Map) {
            Map<String, Object> params = Json.asObject(root.get("params"));
            GenParams defaults = card.getDefaults(); // 拿卡内可变参数对象直接往里写
            defaults.setWidth(Json.integer(params, "width", defaults.getWidth()));
            defaults.setHeight(Json.integer(params, "height", defaults.getHeight()));
            defaults.setSteps(Json.integer(params, "steps", defaults.getSteps()));
            defaults.setCfg(Json.decimal(params, "cfg", defaults.getCfg()));
            defaults.setSeed(Json.longValue(params, "seed", defaults.getSeed()));
        }
        return card;
    }

    /**
     * 按 id 查一张卡（LinkedHashMap O(1)）；不存在返回 null，调用方自行兜底。
     * 调用方：模块 1 Main#runSelftest（--card= 指定卡）、模块 11 MainFrame（采集后定位 / 取新卡）、
     * LocalCollectDialog（落库前查同 id 旧卡）。
     */
    public CharacterCard get(String id) {
        return cards.get(id);
    }

    /**
     * 按加载顺序返回全部卡的只读快照（先快照后本地卡）。
     * 新建 ArrayList 副本再包只读壳：内部 Map 后续重载不影响已发出的列表。
     * 调用方：模块 11 MainFrame#reloadAll（填角色表格）、ConsoleMenu（列表）、模块 1 Main#runSelftest（兜底选第一张）。
     */
    public List<CharacterCard> all() {
        return Collections.unmodifiableList(new ArrayList<>(cards.values()));
    }

    /**
     * 关键字过滤：ID / 中文名 / 英文名 / 作品 / trigger / 标签 任一包含即可（不区分大小写）。
     * 调用方：模块 11 ConsoleMenu（角色搜索 / 列表过滤）。
     * 空关键字（null / 空白）= 全部；匹配细节见 matches()。返回新列表，调用方可自由改。
     */
    public List<CharacterCard> search(String keyword) {
        // Locale.ROOT 归一大小写：避免土耳其语等区域设置把 I/i 转错（国际化陷阱）
        String k = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        if (k.isEmpty()) {
            return all(); // 空搜索 = 全量（走只读快照）
        }
        List<CharacterCard> out = new ArrayList<>();
        for (CharacterCard card : cards.values()) { // 按加载顺序遍历，结果也保序
            if (matches(card, k)) {
                out.add(card);
            }
        }
        return out;
    }

    /**
     * 单卡匹配判定：七个文本字段（id / name / nameEn / character / series / workName / trigger）
     * 任一包含关键字即命中；都不中再逐条查扁平标签。短路求值：前面命中就不查后面。
     * 只被 search() 调用；入参 k 已是小写干净关键字。
     */
    private static boolean matches(CharacterCard card, String k) {
        if (card.getId().toLowerCase(Locale.ROOT).contains(k)
            || card.getName().toLowerCase(Locale.ROOT).contains(k)
            || card.getNameEn().toLowerCase(Locale.ROOT).contains(k)
            || card.getCharacter().toLowerCase(Locale.ROOT).contains(k)
            || card.getSeries().toLowerCase(Locale.ROOT).contains(k)
            || card.getWorkName().toLowerCase(Locale.ROOT).contains(k)
            || card.getTrigger().toLowerCase(Locale.ROOT).contains(k)) {
            return true;
        }
        for (String tag : card.getTags()) { // 标签逐条查（null 容忍）
            if (tag != null && tag.toLowerCase(Locale.ROOT).contains(k)) {
                return true;
            }
        }
        return false;
    }

    /** 统计 getter 一组（size / getSkipped / getLibraryCount / getCustomCount）：供界面标题 / 状态栏 / 控制台横幅展示加载结果。 */
    public int size() {
        return cards.size();
    }

    public int getSkipped() {
        return skipped;
    }

    public int getLibraryCount() {
        return libraryCount;
    }

    /** 本地 / 自定义卡数 = 总数 - 快照数（两种来源合在一个 Map，靠 libraryCount 拆分）。 */
    public int getCustomCount() {
        return cards.size() - libraryCount;
    }

    /**
     * 角色库快照文件里的 meta（generatedAt / exportedCount / filterVersion ...）；没有快照时为空 Map。
     * 调用方：模块 11 ConsoleMenu / MainFrame 展示快照版本与生成时间。返回内部引用（展示只读用）。
     */
    public Map<String, Object> getLibraryMeta() {
        return libraryMeta;
    }
}
