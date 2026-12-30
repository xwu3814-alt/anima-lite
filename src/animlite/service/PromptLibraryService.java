package animlite.service;

import animlite.model.PromptCategory;
import animlite.model.PromptTerm;
import animlite.util.Json;
import animlite.util.Log;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * ═══ 模块 9 · 词库与润色 ═══
 *
 * 【一句话】本地提示词库的「管家」：负责 seed→library→.bak 三级文件的加载与自动恢复、
 *           备份+临时文件+原子替换的安全写入，以及按中文名/别名/tag/描述的内存检索。
 * 【主流程位置】上游：MainFrame（模块 11）的词库菜单入口——搜索框、分类筛选、收藏开关、
 *              增删改对话框都调本类的 search/add/update/delete/toggleFavorite；
 *              下游：用户选中的词条作为创作词/负面补充词交给 PromptComposer（模块 4）编排。
 * 【课程知识点】NIO Files 原子写（ATOMIC_MOVE）、LinkedHashMap 保序索引、正则校验、
 *              synchronized 方法级同步、不可变快照 List.copyOf、防御式编程与失败回滚。
 * 【建议读法】构造器 → loadInitial()（seed→library→.bak 恢复链，本模块核心）
 *              → commit()/rotateBackup()/writeAtomically()（安全写入三件套）
 *              → search()/matches()（中文检索）→ add/update/delete（业务入口）。
 *
 * <p>模块小引：出图要写标签，但英文 tag 难记——本模块把一份带中文名/别名/解释的本地词库
 * 管起来，让用户用中文搜到词、一键加进提示词。数据是三份 JSON：随项目分发的种子
 * seed.json（904 条内置词）、用户可改的工作副本 library.json、每次保存前自动留底的
 * library.json.bak。输入是用户的搜索词/编辑动作，输出是不可变的词条快照列表 + 落盘文件；
 * 任何一步写盘失败都抛中文异常且内存保持原样，绝不把词库写坏。</p>
 *
 * <p>存储（按《提示词库-本地存储与中文使用设计》细化稿）：
 * <pre>
 *   &lt;root&gt;/data/prompt_library/library.json     唯一的本地工作文件（用户可改）
 *   &lt;root&gt;/data/prompt_library/library.json.bak 每次保存前的自动备份
 *   &lt;root&gt;/data/prompt_library/seed.json        随项目提供的内置种子
 * </pre>
 *
 * 加载规则：library.json 缺失 → 从 seed.json 初始化；损坏 → 先试 .bak，再不行从 seed 重建。
 * 写入规则：每次 add/update/delete/收藏前把旧 library.json 复制为 .bak，再写 library.json.tmp，
 * 最后 ATOMIC_MOVE 替换；任一步失败都抛 {@link PromptLibraryException}，内存与旧文件保持原样。
 *
 * 线程：所有公开方法 synchronized，返回的列表均为不可变快照；Swing 在 EDT 同步调用即可。</p>
 */
public class PromptLibraryService {

    /** 当前文件格式版本。 */
    public static final String SCHEMA = "animlite.promptlib.v1";

    // ── 目录与文件名常量：三份文件同放在 data/prompt_library/ 下 ──
    private static final String DIR_NAME = "prompt_library";
    private static final String LIBRARY_NAME = "library.json";      // 工作副本（唯一读写目标）
    private static final String BACKUP_NAME = "library.json.bak";   // 上一次保存前的旧版备份
    private static final String SEED_NAME = "seed.json";            // 内置种子（只读，永不改写）

    /** 标签格式：小写英文 / 数字，可带一个括号后缀；seed.json 里的 tag 都满足这个格式。 */
    private static final Pattern TAG_PATTERN =
            Pattern.compile("[a-z0-9][a-z0-9_-]*(?:\\([a-z0-9_-]+\\))?");
    private static final Set<String> VALID_SOURCES = Set.of("builtin", "user", "wiki"); // 来源白名单
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ISO_OFFSET_DATE_TIME; // ISO 带时区时间

    // ── 四个路径（构造时定死，之后不变）──
    private final Path dataDir;
    private final Path libraryFile;
    private final Path backupFile;
    private final Path seedFile;

    // ── 内存状态：全部只在 synchronized 方法里读写；terms 用 LinkedHashMap 保住库内顺序 ──
    private LinkedHashMap<String, PromptTerm> terms = new LinkedHashMap<>(); // tag → 词条（主键索引）
    private List<PromptCategory> categories = List.of();                     // 分类表（已按 order 排好序）
    private int version = 1;                                                 // 文件版本号，每次成功保存 +1
    private String loadMessage = "";                                         // 加载时的恢复说明（正常为空串）

    /**
     * 构造即加载：定好四个文件路径后立刻走 loadInitial() 恢复链。
     * 调用方：MainFrame 装配词库面板时 new 一次；PromptLibrarySelfTest 反复 new 验证持久化。
     *
     * @param root 项目根目录（文件位于 root/data/prompt_library/）
     * @throws PromptLibraryException root 为 null，或三份文件全部不可用时
     */
    public PromptLibraryService(Path root) {
        if (root == null) {
            throw new PromptLibraryException("提示词库根目录不能为空");
        }
        // 转绝对规范路径：避免相对路径在不同工作目录下指向不同文件
        Path normalizedRoot = root.toAbsolutePath().normalize();
        this.dataDir = normalizedRoot.resolve("data").resolve(DIR_NAME);
        this.libraryFile = dataDir.resolve(LIBRARY_NAME);
        this.backupFile = dataDir.resolve(BACKUP_NAME);
        this.seedFile = dataDir.resolve(SEED_NAME);
        loadInitial(); // 构造完成时内存里一定有一份可用词库（否则已抛异常）
    }

    // ================================================================ 读取 / 检索

    /**
     * 中文/英文检索：界面搜索框每次输入变化都调它（模块 11 词库面板）。
     * keyword 为空 = 全部；匹配 zh、aliases、tag、description（忽略大小写）。
     * categoryId 为 null/空 = 全部分类；onlyFavorite = 只看收藏。
     *
     * @return 命中词条的不可变快照（按库内顺序）；无命中返回空列表，不返回 null
     */
    public synchronized List<PromptTerm> search(String keyword, String categoryId, boolean onlyFavorite) {
        // 关键词统一 trim + 转小写：后面 matches 里各字段也转小写，实现忽略大小写的子串匹配
        String kw = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        String cat = categoryId == null ? "" : categoryId.trim();
        List<PromptTerm> out = new ArrayList<>();
        // 线性扫全库（几百条量级足够快）：三个过滤条件依次短路，最后才做字符串匹配
        for (PromptTerm term : terms.values()) {
            if (onlyFavorite && !term.isFavorite()) {
                continue; // 只看收藏：非收藏直接跳过
            }
            if (!cat.isEmpty() && !term.getCategory().equals(cat)) {
                continue; // 分类筛选：id 精确相等（分类不做模糊匹配）
            }
            if (kw.isEmpty() || matches(term, kw)) {
                out.add(term);
            }
        }
        return List.copyOf(out); // 不可变快照：界面拿到后随便遍历，改不了库内部
    }

    /**
     * 单词条的多字段子串匹配（search 的内部工具）：tag → 中文名 → 描述 → 逐个 alias。
     * 任一字段包含关键词即命中；刻意不查 example 字段（示例只是参考句，见自测第 2 组）。
     */
    private static boolean matches(PromptTerm term, String lowerKeyword) {
        if (term.getTag().toLowerCase(Locale.ROOT).contains(lowerKeyword)) {
            return true;
        }
        if (term.getZh().toLowerCase(Locale.ROOT).contains(lowerKeyword)) {
            return true; // 中文名匹配：用户打「紫色」就能找到 purple_hair
        }
        if (term.getDescription().toLowerCase(Locale.ROOT).contains(lowerKeyword)) {
            return true; // 描述匹配：解释文本里的词也能搜到（如「及膝」→ white_dress）
        }
        for (String alias : term.getAliases()) {
            if (alias.toLowerCase(Locale.ROOT).contains(lowerKeyword)) {
                return true; // 别名匹配：俗称/口语叫法（如「紫毛」）
            }
        }
        return false;
    }

    // ── 一组只读访问器：全部返回快照或基本值，界面刷新时高频调用 ──

    /** 全部词条（按库内顺序的不可变快照）。 */
    public synchronized List<PromptTerm> all() {
        return List.copyOf(terms.values());
    }

    /** 分类（按 order 排序；不可变）。 */
    public synchronized List<PromptCategory> categories() {
        return categories; // parseLibrary 里已 List.copyOf，本身就是不可变的
    }

    /** 按 tag 取词条（会自动规范化大小写/空格）；不存在返回 null。 */
    public synchronized PromptTerm get(String tag) {
        String key = normalizeTag(tag); // 「  Purple Hair 」也能查到 purple_hair
        return key.isEmpty() ? null : terms.get(key);
    }

    /** 是否已有该 tag（整体设计 §4 的 contains 便捷方法）。 */
    public synchronized boolean contains(String tag) {
        String key = normalizeTag(tag);
        return !key.isEmpty() && terms.containsKey(key);
    }

    /** 词条总数（界面标题栏显示「共 N 条」用）。 */
    public synchronized int count() {
        return terms.size();
    }

    /** 加载时发生的自动恢复说明；正常加载为空串。可直接显示给用户。 */
    public synchronized String getLoadMessage() {
        return loadMessage == null ? "" : loadMessage;
    }

    /** library.json 的实际路径（便于界面显示/排查）。 */
    public Path getLibraryFile() {
        return libraryFile; // final 字段，无需同步
    }

    // ================================================================ 增删改 / 收藏

    /**
     * 新增词条并立即保存（界面「新增词条」对话框确认后调用）。
     * tag 会规范化；source 缺省为 user；createdAt/updatedAt 自动填。
     * 流程：校验 → 在副本上加词 → commit 落盘成功后才换内存。
     *
     * @return 实际写入的词条（tag 已规范化、来源/时间已填）
     * @throws PromptLibraryException 校验失败、重复 tag 或保存失败（内存不变）
     */
    public synchronized PromptTerm add(PromptTerm term) {
        // ── 第 1 步：入参与主键校验 ──
        if (term == null) {
            throw new PromptLibraryException("新增失败：词条不能为空");
        }
        String tag = normalizeTag(term.getTag());
        requireValidTag(tag); // 格式不合法直接抛中文异常
        if (terms.containsKey(tag)) {
            // 规范化后再查重：「 Purple Hair 」和 purple_hair 算同一个主键
            throw new PromptLibraryException(
                    "新增失败：tag 已存在（已有此词条）：「" + tag + "」，请直接编辑它，或换一个 tag");
        }
        // ── 第 2 步：补齐自动字段并做内容校验 ──
        String now = nowIso();
        String source = normalizeSource(term.getSource(), "user"); // 用户新增默认来源 user
        PromptTerm next = buildValidated(term, tag, source, now, now, "新增");
        // ── 第 3 步：先在副本上改，落盘成功才动真内存（失败即天然回滚）──
        LinkedHashMap<String, PromptTerm> nextTerms = new LinkedHashMap<>(terms);
        nextTerms.put(tag, next); // 新词追加在末尾，保持既有顺序
        commit(nextTerms, version + 1, now);
        return next;
    }

    /**
     * 修改词条并立即保存（界面「编辑词条」对话框）；允许改 tag（主键）。
     * createdAt 保留，updatedAt=now。
     * 内置词（source=builtin）编辑后 source 仍为 builtin；其它情况 source 缺省沿用旧值。
     *
     * @throws PromptLibraryException 旧词条不存在、新 tag 重复、校验失败或保存失败
     */
    public synchronized PromptTerm update(String oldTag, PromptTerm term) {
        // ── 第 1 步：定位旧词条 ──
        if (term == null) {
            throw new PromptLibraryException("修改失败：修改后的词条不能为空");
        }
        String oldKey = normalizeTag(oldTag);
        PromptTerm old = oldKey.isEmpty() ? null : terms.get(oldKey);
        if (old == null) {
            throw new PromptLibraryException("修改失败：要修改的词条不存在：" + oldTag);
        }
        // ── 第 2 步：新主键校验（改名不能撞上别的词条）──
        String newTag = normalizeTag(term.getTag());
        requireValidTag(newTag);
        if (!newTag.equals(oldKey) && terms.containsKey(newTag)) {
            throw new PromptLibraryException(
                    "修改失败：新的 tag「" + newTag + "」已存在，不能改成它（可考虑合并词条）");
        }
        // ── 第 3 步：来源与时间的继承规则 ──
        String now = nowIso();
        String source;
        if ("builtin".equals(old.getSource())) {
            source = "builtin"; // 编辑内置词不改变来源
        } else {
            source = normalizeSource(term.getSource(),
                    old.getSource().isEmpty() ? "user" : old.getSource()); // 没填就沿用旧来源
        }
        String createdAt = old.getCreatedAt().isEmpty() ? now : old.getCreatedAt(); // 创建时间只补不改
        PromptTerm next = buildValidated(term, newTag, source, createdAt, now, "修改");

        // ── 第 4 步：重建整张表——逐条搬运，遇到旧主键换成新词条 ──
        // 不用 remove+put：那样改名后的词会跑到表尾；逐条重建能保住它在库里的原位置。
        LinkedHashMap<String, PromptTerm> nextTerms = new LinkedHashMap<>();
        for (Map.Entry<String, PromptTerm> entry : terms.entrySet()) {
            if (entry.getKey().equals(oldKey)) {
                nextTerms.put(newTag, next); // 原位替换（key 可能变了，位置不变）
            } else {
                nextTerms.put(entry.getKey(), entry.getValue());
            }
        }
        commit(nextTerms, version + 1, now);
        return next;
    }

    /**
     * 按 tag 删除并立即保存（界面「删除」按钮）。
     *
     * @return 词条存在并已删除返回 true；不存在返回 false（不写盘）
     */
    public synchronized boolean delete(String tag) {
        String key = normalizeTag(tag);
        if (key.isEmpty() || !terms.containsKey(key)) {
            return false; // 删不存在的词不算错误，静默返回 false，也不产生备份
        }
        LinkedHashMap<String, PromptTerm> nextTerms = new LinkedHashMap<>(terms);
        nextTerms.remove(key);
        commit(nextTerms, version + 1, nowIso());
        return true;
    }

    /** 切换收藏并立即保存（界面星标按钮）：取反当前状态后转调 setFavorite。 */
    public synchronized PromptTerm toggleFavorite(String tag) {
        String key = normalizeTag(tag);
        PromptTerm current = key.isEmpty() ? null : terms.get(key);
        if (current == null) {
            throw new PromptLibraryException("设置收藏失败：词条不存在：" + tag);
        }
        return setFavorite(key, !current.isFavorite());
    }

    /**
     * 显式设置收藏并立即保存（状态未变化时直接返回，不写盘）。
     * PromptTerm 是不可变对象：改收藏 = 用旧字段 + 新 favorite 造一个新词条替换。
     */
    public synchronized PromptTerm setFavorite(String tag, boolean favorite) {
        String key = normalizeTag(tag);
        PromptTerm current = key.isEmpty() ? null : terms.get(key);
        if (current == null) {
            throw new PromptLibraryException("设置收藏失败：词条不存在：" + tag);
        }
        if (current.isFavorite() == favorite) {
            return current; // 状态没变就不落盘：省一次备份+写文件
        }
        String now = nowIso();
        // 除 favorite 和 updatedAt 外全部照抄旧值（不可变对象没有 setter）
        PromptTerm updated = new PromptTerm(current.getTag(), current.getZh(), current.getAliases(),
                current.getCategory(), current.getDescription(), current.getExample(),
                current.getSource(), favorite, current.getCreatedAt(), now);
        LinkedHashMap<String, PromptTerm> nextTerms = new LinkedHashMap<>(terms);
        nextTerms.put(key, updated); // 同 key put = 原位替换，顺序不变
        commit(nextTerms, version + 1, now);
        return updated;
    }

    // ================================================================ 备份恢复

    /**
     * 恢复上次备份（library.json.bak）：界面「恢复备份」菜单项调用。
     * 先完整校验备份，再原子写回 library.json 并重载内存。
     * 备份不存在或损坏时抛 PromptLibraryException，当前内存与 library.json 均不变。
     * 注意：恢复本身不改写 .bak（所以恢复后仍可再次用同一份备份做还原）。
     */
    public synchronized void restoreBackup() {
        // ── 第 1 步：备份必须存在 ──
        if (!Files.isRegularFile(backupFile)) {
            throw new PromptLibraryException("恢复备份失败：备份文件 library.json.bak 不存在");
        }
        // ── 第 2 步：先把备份完整解析校验一遍——坏备份绝不允许覆盖好词库 ──
        LibraryData backup;
        try {
            backup = parseLibrary(readText(backupFile));
        } catch (Exception e) {
            throw new PromptLibraryException(
                    "恢复备份失败：备份文件 library.json.bak 已损坏，无法读取（" + describe(e) + "）", e);
        }
        // ── 第 3 步：原子写回工作文件；写失败则内存和磁盘都保持原样 ──
        try {
            writeAtomically(libraryFile, render(backup));
        } catch (IOException e) {
            throw new PromptLibraryException(
                    "恢复备份失败：无法写回 library.json（" + describe(e) + "），原词库保持不变", e);
        }
        // ── 第 4 步：落盘成功后才切换内存，并留下可展示的恢复说明 ──
        apply(backup);
        loadMessage = "已从上次备份恢复（共 " + backup.terms.size() + " 条）";
        Log.info("提示词库：%s", loadMessage);
    }

    // ================================================================ 加载 / 恢复逻辑

    /**
     * 启动加载的三级恢复链（本模块最核心的方法，只在构造器里调）：
     *   ① library.json 完好 → 直接用；
     *   ② library.json 损坏 → 试 .bak，成功则写回修复；
     *   ③ 都不行（或文件缺失）→ 从 seed.json 初始化/重建。
     * 三条路全断才抛 PromptLibraryException；每条恢复路都把经过写进 loadMessage 供界面提示。
     */
    private void loadInitial() {
        loadMessage = "";
        String mainError = null; // 记住主文件的错误原因，后面拼提示用；null 也代表「文件缺失」
        // ── 路线①：工作文件存在且能完整解析 → 正常加载，直接返回 ──
        if (Files.isRegularFile(libraryFile)) {
            try {
                apply(parseLibrary(readText(libraryFile)));
                return;
            } catch (RuntimeException | IOException e) {
                mainError = describe(e); // 解析/校验/IO 任一失败都算「损坏」，落到下面的恢复路线
                Log.warn("提示词库：library.json 无法读取，尝试上次备份（%s）", mainError);
            }
        }

        // ── 路线②：只有 library.json 存在但损坏时才尝试 .bak；文件缺失按设计直接用 seed 初始化 ──
        // （缺失说明从没保存过，.bak 也不可能有意义；mainError != null 正是「存在但坏了」的标记）
        if (mainError != null && Files.isRegularFile(backupFile)) {
            try {
                LibraryData fromBackup = parseLibrary(readText(backupFile));
                String writeError = writeRecovered(fromBackup); // 顺手把修复结果写回 library.json
                apply(fromBackup);
                loadMessage = "library.json 已损坏，已从上次备份 library.json.bak 恢复（共 "
                        + fromBackup.terms.size() + " 条）" + writeErrorSuffix(writeError);
                Log.warn("提示词库：%s", loadMessage);
                return;
            } catch (RuntimeException | IOException backupError) {
                mainError = mainError + "；备份也不可用：" + describe(backupError); // 两级错误都留给最终提示
                Log.warn("提示词库：备份恢复失败（%s）", describe(backupError));
            }
        }

        // ── 路线③：兜底从种子初始化/重建（首次运行、或主文件+备份全坏）──
        try {
            if (!Files.isRegularFile(seedFile)) {
                throw new IOException("找不到内置种子文件 " + seedFile); // 连种子都没了才算彻底失败
            }
            LibraryData fromSeed = parseLibrary(readText(seedFile));
            String writeError = writeRecovered(fromSeed);
            apply(fromSeed);
            if (mainError == null) {
                // 首次运行：文件本来就不存在，属于正常初始化，用 info 级别
                loadMessage = "词库文件不存在，已从内置种子初始化（共 " + fromSeed.terms.size() + " 条）"
                        + writeErrorSuffix(writeError);
                Log.info("提示词库：%s", loadMessage);
            } else {
                // 损坏重建：用户数据可能丢了，提示里带「请检查」引起注意
                loadMessage = "library.json 与备份均不可用，已从内置种子重建（共 "
                        + fromSeed.terms.size() + " 条），请检查" + writeErrorSuffix(writeError);
                Log.warn("提示词库：%s（原错误：%s）", loadMessage, mainError);
            }
        } catch (RuntimeException | IOException seedError) {
            // 三级全断：抛中文异常终止构造，错误链里带上每一级的原因
            throw new PromptLibraryException("提示词库加载失败：library.json"
                    + (mainError == null ? " 不存在" : " 已损坏（" + mainError + "）")
                    + "，备份不可用，内置种子 seed.json 也无法读取：" + describe(seedError), seedError);
        }
    }

    /** 写回失败时给 loadMessage 追加的后缀；写回成功（null）返回空串。 */
    private static String writeErrorSuffix(String writeError) {
        return writeError == null ? "" : "（但写回 library.json 失败：" + writeError + "）";
    }

    /**
     * 用恢复出的数据写回 library.json（不轮换 .bak，避免把损坏文件盖到好备份上）。
     * 写回失败不抛异常而是返回错误文本：内存恢复已成功，磁盘修复尽力而为，
     * 失败情况由调用方拼进 loadMessage 告知用户。
     */
    private String writeRecovered(LibraryData data) {
        try {
            writeAtomically(libraryFile, render(data));
            return null; // null = 写回成功
        } catch (IOException e) {
            String error = describe(e);
            Log.warn("提示词库：恢复后写回 library.json 失败（%s）", error);
            return error;
        }
    }

    /** 把一份解析好的数据整体换进内存（拷贝一份 map，外部引用改不到库内部）。 */
    private void apply(LibraryData data) {
        this.terms = new LinkedHashMap<>(data.terms);
        this.categories = data.categories;
        this.version = data.version;
    }

    /**
     * 读取并严格校验一份词库 JSON；任何结构问题都抛 IllegalArgumentException。
     * 调用方：loadInitial（三个文件都经它）、restoreBackup（先验备份）。
     * 「严格」= schema/分类/词条逐字段检查，宁可判损坏走恢复，也不让脏数据进内存。
     */
    private static LibraryData parseLibrary(String jsonText) {
        // ── 第 1 步：文本预处理与 JSON 解析 ──
        if (jsonText == null) {
            throw new IllegalArgumentException("文件内容为空");
        }
        String text = jsonText;
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1); // 容忍 Windows 记事本的 UTF-8 BOM
        }
        Object parsed;
        try {
            parsed = Json.parse(text);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("JSON 解析失败：" + describe(e), e);
        }
        if (!(parsed instanceof Map<?, ?>)) {
            throw new IllegalArgumentException("顶层不是 JSON 对象");
        }
        // ── 第 2 步：schema 指纹校验——不是本格式的文件一律拒收 ──
        Map<String, Object> doc = Json.asObject(parsed);
        String schema = Json.string(doc, "schema", "");
        if (!SCHEMA.equals(schema)) {
            throw new IllegalArgumentException("schema 不是 " + SCHEMA + "（实际：" + schema + "）");
        }

        // ── 第 3 步：meta 元信息（宽容处理：缺了给默认值，不算损坏）──
        int fileVersion = 1;
        String updatedAt = "";
        Object metaObj = doc.get("meta");
        if (metaObj instanceof Map<?, ?>) {
            Map<String, Object> meta = Json.asObject(metaObj);
            fileVersion = Math.max(1, Json.integer(meta, "version", 1)); // 版本号至少为 1
            updatedAt = Json.string(meta, "updatedAt", "");
        }

        // ── 第 4 步：分类表校验（id 必填且不重复；先建 catMap 供词条引用检查）──
        Object catsObj = doc.get("categories");
        if (!(catsObj instanceof List<?>)) {
            throw new IllegalArgumentException("缺少 categories 数组");
        }
        LinkedHashMap<String, PromptCategory> catMap = new LinkedHashMap<>();
        int catIndex = 0;
        for (Object item : (List<?>) catsObj) {
            catIndex++; // 报错时能说清「第几项」，方便用户手工修文件
            if (!(item instanceof Map<?, ?>)) {
                throw new IllegalArgumentException("categories 第 " + catIndex + " 项不是对象");
            }
            Map<String, Object> m = Json.asObject(item);
            String id = trim(Json.string(m, "id"));
            if (id.isEmpty()) {
                throw new IllegalArgumentException("categories 第 " + catIndex + " 项缺少 id");
            }
            if (catMap.containsKey(id)) {
                throw new IllegalArgumentException("分类 id 重复：" + id);
            }
            String name = trim(Json.string(m, "name", id)); // 中文名缺省用 id 顶上
            int order = Json.integer(m, "order", catIndex); // 排序号缺省用出现序号
            catMap.put(id, new PromptCategory(id, name, order));
        }
        if (catMap.isEmpty()) {
            throw new IllegalArgumentException("categories 不能为空");
        }

        // ── 第 5 步：词条逐条校验（tag 格式/查重、分类引用、类型检查）──
        Object termsObj = doc.get("terms");
        if (!(termsObj instanceof List<?>)) {
            throw new IllegalArgumentException("缺少 terms 数组");
        }
        LinkedHashMap<String, PromptTerm> loaded = new LinkedHashMap<>();
        int termIndex = 0;
        for (Object item : (List<?>) termsObj) {
            termIndex++;
            if (!(item instanceof Map<?, ?>)) {
                throw new IllegalArgumentException("terms 第 " + termIndex + " 项不是对象");
            }
            Map<String, Object> m = Json.asObject(item);
            String rawTag = trim(Json.string(m, "tag"));
            String tag = normalizeTag(rawTag); // 文件里的 tag 也走同一套规范化
            if (!isValidTag(tag)) {
                throw new IllegalArgumentException("terms 第 " + termIndex + " 项的 tag 不合法：" + rawTag);
            }
            if (loaded.containsKey(tag)) {
                throw new IllegalArgumentException("terms 中出现重复 tag：" + tag); // 主键唯一
            }
            String category = trim(Json.string(m, "category"));
            if (!catMap.containsKey(category)) {
                throw new IllegalArgumentException("词条 " + tag + " 的分类不存在：" + category); // 引用完整性
            }
            Object aliasesObj = m.get("aliases");
            if (aliasesObj != null && !(aliasesObj instanceof List<?>)) {
                throw new IllegalArgumentException("词条 " + tag + " 的 aliases 不是数组");
            }
            List<String> aliases = Json.asStringList(aliasesObj);
            String source = trim(Json.string(m, "source"));
            if (source.isEmpty()) {
                source = "builtin"; // 老文件没写来源的按内置词处理
            }
            if (!VALID_SOURCES.contains(source)) {
                throw new IllegalArgumentException("词条 " + tag + " 的 source 不合法：" + source);
            }
            Object favoriteObj = m.get("favorite");
            if (favoriteObj != null && !(favoriteObj instanceof Boolean)) {
                throw new IllegalArgumentException("词条 " + tag + " 的 favorite 不是布尔值");
            }
            boolean favorite = Boolean.TRUE.equals(favoriteObj); // null 安全地当 false
            PromptTerm term = new PromptTerm(tag,
                    Json.string(m, "zh", ""),
                    aliases,
                    category,
                    Json.string(m, "description", ""),
                    Json.string(m, "example", ""),
                    source,
                    favorite,
                    Json.string(m, "createdAt", ""),
                    Json.string(m, "updatedAt", ""));
            loaded.put(tag, term); // LinkedHashMap：文件里的词条顺序原样保留
        }

        // ── 第 6 步：分类排序后打包成不可变快照 ──
        List<PromptCategory> cats = new ArrayList<>(catMap.values());
        cats.sort(Comparator.comparingInt(PromptCategory::getOrder)
                .thenComparing(PromptCategory::getId)); // order 相同再按 id，保证顺序稳定
        return new LibraryData(loaded, List.copyOf(cats), fileVersion, updatedAt);
    }

    // ================================================================ 校验 / 写入

    /**
     * 把用户输入的词条整理成「可入库」的干净词条（add/update 共用）：
     * 分类必须存在、tag/中文名/示例/别名过安全校验、别名去空去重。
     * operation 只用于拼错误消息前缀（「新增失败：…」/「修改失败：…」）。
     */
    private PromptTerm buildValidated(PromptTerm input, String tag, String source,
                                      String createdAt, String updatedAt, String operation) {
        // ── 分类校验：必填且必须在分类表里 ──
        String category = trim(input.getCategory());
        if (category.isEmpty()) {
            throw new PromptLibraryException(operation + "失败：分类不能为空，请选择一个分类");
        }
        if (!hasCategory(category)) {
            throw new PromptLibraryException(operation + "失败：分类不存在：" + category);
        }
        checkSafety("tag", tag); // tag 也要过安全黑名单（防有人把违禁词当 tag 塞进来）

        // ── 文本字段：trim 后逐个过安全校验 ──
        String zh = trim(input.getZh());
        String description = trim(input.getDescription());
        String example = trim(input.getExample());
        checkSafety("中文名 zh", zh);
        // description 是解释文本，不参与提示词校验；否则内置词条改不动。
        checkSafety("示例 example", example);

        // ── 别名清洗：去空白、按小写去重（保序）、逐个过安全校验 ──
        List<String> aliases = new ArrayList<>();
        Set<String> seenAliases = new LinkedHashSet<>(); // 只用来记「见过没」，不进结果
        for (String rawAlias : input.getAliases()) {
            String alias = trim(rawAlias);
            if (alias.isEmpty()) {
                continue; // 空别名直接丢
            }
            String aliasKey = alias.toLowerCase(Locale.ROOT);
            if (!seenAliases.add(aliasKey)) {
                continue; // add 返回 false = 已见过（忽略大小写的重复），跳过
            }
            checkSafety("别名「" + alias + "」", alias);
            aliases.add(alias); // 存原始写法，去重才用小写键
        }

        return new PromptTerm(tag, zh, aliases, category, description, example,
                source, input.isFavorite(), createdAt, updatedAt);
    }

    /** 分类 id 是否在分类表里（分类只有十个左右，线性查即可）。 */
    private boolean hasCategory(String categoryId) {
        for (PromptCategory category : categories) {
            if (category.getId().equals(categoryId)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 校验 tag 是否已符合规范（调用前先 normalizeTag）。必填、字符与结尾括号规则。
     * 不合法抛中文异常，消息里带正确示例引导用户改。
     */
    private static void requireValidTag(String tag) {
        if (tag == null || tag.isEmpty()) {
            throw new PromptLibraryException("tag 不能为空（例如 purple_hair）");
        }
        if (!isValidTag(tag)) {
            throw new PromptLibraryException("tag 格式不合法：\"" + tag
                    + "\"；只能用小写英文字母、数字、下划线、连字符，以及结尾的括号（如 purple_hair、half-closed_eyes）");
        }
    }

    /** 单段文本过 SafetyGuard 黑名单；命中抛中文异常（空文本放行）。 */
    private static void checkSafety(String fieldLabel, String text) {
        if (text == null || text.isBlank()) {
            return; // 可选字段没填就不查
        }
        SafetyGuard.Result result = SafetyGuard.check(text);
        if (result.isBlocked()) {
            throw new PromptLibraryException("文本校验未通过：" + fieldLabel + " " + result.getMessage());
        }
    }

    /** 来源规范化：trim+小写；空则用 fallback；不在白名单抛中文异常。 */
    private static String normalizeSource(String source, String fallback) {
        String s = trim(source).toLowerCase(Locale.ROOT);
        if (s.isEmpty()) {
            return fallback;
        }
        if (!VALID_SOURCES.contains(s)) {
            throw new PromptLibraryException("source 只能是 builtin、user 或 wiki，当前为：" + source);
        }
        return s;
    }

    /**
     * 保存新快照（所有写操作的唯一落盘出口）：
     * 旧 library.json → .bak，新内容 → library.json.tmp → ATOMIC_MOVE 替换。
     * 只有落盘成功才替换内存状态；失败抛中文异常，内存保持调用前状态——
     * 因为调用方都是「先改副本、commit 成功后才换真内存」，这里抛异常即等于回滚。
     */
    private void commit(Map<String, PromptTerm> nextTerms, int nextVersion, String now) {
        LibraryData next = new LibraryData(new LinkedHashMap<>(nextTerms), categories, nextVersion, now);
        try {
            Files.createDirectories(dataDir); // 目录可能被用户删了，写前确保存在
            rotateBackup();                   // 先留底：旧版进 .bak（此刻磁盘上还是旧词库）
            writeAtomically(libraryFile, render(next)); // 再原子换新
        } catch (IOException e) {
            throw new PromptLibraryException(
                    "保存提示词库失败：" + describe(e) + "（本次修改已回滚，原词库未被破坏）", e);
        }
        // 走到这说明磁盘已是新版：内存这才跟上（顺序绝不能反）
        this.terms = new LinkedHashMap<>(nextTerms);
        this.version = nextVersion;
    }

    /**
     * 备份轮换：把当前 library.json 复制成 .bak（commit 的第一步）。
     * 同样走「临时文件 + 原子替换」：备份自身也不能写出半截文件。
     * 首次保存时 library.json 还不存在则跳过（没有旧版可备）。
     */
    private void rotateBackup() throws IOException {
        if (!Files.isRegularFile(libraryFile)) {
            return; // 第一次保存：没有旧文件，无需备份
        }
        Path backupTmp = backupFile.resolveSibling(BACKUP_NAME + ".tmp"); // library.json.bak.tmp
        try {
            // 先整份复制到临时名：复制阶段出错时 .bak 仍是上一份好备份
            Files.copy(libraryFile, backupTmp, StandardCopyOption.REPLACE_EXISTING);
            try {
                // 原子替换：.bak 要么是旧备份要么是完整新备份，不存在中间态
                Files.move(backupTmp, backupFile,
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(backupTmp, backupFile, StandardCopyOption.REPLACE_EXISTING); // 文件系统不支持原子移动时退化为普通替换
            }
        } finally {
            try {
                Files.deleteIfExists(backupTmp); // move 成功后 tmp 已不存在，这里删的是失败残留
            } catch (IOException ignored) {
                // 清理临时文件失败不影响主流程；下次保存会覆盖它
            }
        }
    }

    /**
     * 原子写三件套的核心：写 UTF-8 临时文件再原子替换；失败时清理临时文件，目标旧文件保持不变。
     * 原理：先把全部新内容写进同目录的 .tmp（慢、可能失败），再用一次 Files.move(ATOMIC_MOVE)
     * 瞬间顶掉目标名——读者任何时刻看到的要么是完整旧版要么是完整新版，绝不会读到半截 JSON。
     * 调用方：commit（正常保存）、writeRecovered（恢复写回）、restoreBackup（备份还原）。
     */
    private static void writeAtomically(Path target, String text) throws IOException {
        Path dir = target.getParent();
        if (dir != null) {
            Files.createDirectories(dir);
        }
        // tmp 必须和目标同目录：跨目录/跨盘 move 无法保证原子性
        String tmpName = target.getFileName().toString() + ".tmp";
        Path tmp = target.resolveSibling(tmpName);
        try {
            // CREATE+TRUNCATE_EXISTING：tmp 不存在就建，存在（上次失败残留）就清空重写
            Files.writeString(tmp, text, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING); // 个别文件系统不支持 ATOMIC_MOVE：退化为普通替换（仍有 REPLACE 语义）
            }
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // 已成功 move 时 tmp 不存在；失败时尽力清理
            }
        }
    }

    /** 按 UTF-8 整读一个文件（词库文件几百 KB 量级，一次读完最简单）。 */
    private static String readText(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8);
    }

    /**
     * 把当前快照渲染成与 seed.json 同结构的 JSON（UTF-8 文本，带缩进便于用户直接改）。
     * 全程 LinkedHashMap：字段顺序固定（schema→meta→categories→terms），diff 友好。
     */
    private static String render(LibraryData data) {
        // ── 顶层与 meta ──
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("schema", SCHEMA);
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("version", data.version);
        meta.put("updatedAt", data.updatedAt == null ? "" : data.updatedAt);
        meta.put("count", data.terms.size()); // 冗余计数：人肉看文件时一眼核对
        doc.put("meta", meta);

        // ── 分类数组（已按 order 排好）──
        List<Object> cats = new ArrayList<>();
        for (PromptCategory category : data.categories) {
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("id", category.getId());
            c.put("name", category.getName());
            c.put("order", category.getOrder());
            cats.add(c);
        }
        doc.put("categories", cats);

        // ── 词条数组：十个字段逐一铺平，顺序与 parseLibrary 的读取一一对应 ──
        List<Object> list = new ArrayList<>();
        for (PromptTerm term : data.terms.values()) {
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("tag", term.getTag());
            t.put("zh", term.getZh());
            t.put("aliases", new ArrayList<>(term.getAliases())); // 拷一份，避免序列化时共享内部列表
            t.put("category", term.getCategory());
            t.put("description", term.getDescription());
            t.put("example", term.getExample());
            t.put("source", term.getSource());
            t.put("favorite", term.isFavorite());
            t.put("createdAt", term.getCreatedAt());
            t.put("updatedAt", term.getUpdatedAt());
            list.add(t);
        }
        doc.put("terms", list);
        return prettyJson(doc) + "\n"; // 文件末尾补换行，符合文本文件惯例
    }

    /** 手写 JSON 美化输出的入口：预分配 64KB StringBuilder（904 条词库约几百 KB，减少扩容）。 */
    private static String prettyJson(Object value) {
        StringBuilder sb = new StringBuilder(1 << 16);
        writePretty(value, sb, 0);
        return sb.toString();
    }

    /**
     * 递归输出带两空格缩进的 JSON（不引第三方库的课程做法）。
     * 按运行时类型分流：null/字符串/布尔数字/Map/List；字符串转义复用 Json.stringify。
     */
    private static void writePretty(Object value, StringBuilder sb, int depth) {
        if (value == null) {
            sb.append("null");
            return;
        }
        if (value instanceof String s) {
            sb.append(Json.stringify(s)); // 引号与转义交给工具类，中文原样输出
            return;
        }
        if (value instanceof Boolean || value instanceof Number) {
            sb.append(Json.stringify(value));
            return;
        }
        if (value instanceof Map<?, ?> map) {
            if (map.isEmpty()) {
                sb.append("{}"); // 空对象一行带过
                return;
            }
            sb.append("{\n");
            int i = 0;
            int n = map.size();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                indent(sb, depth + 1); // 子层缩进深一级
                sb.append(Json.stringify(String.valueOf(entry.getKey()))).append(": ");
                writePretty(entry.getValue(), sb, depth + 1); // 值递归
                if (++i < n) {
                    sb.append(','); // 最后一项不带逗号（合法 JSON 不允许尾逗号）
                }
                sb.append('\n');
            }
            indent(sb, depth); // 收尾括号回到本层缩进
            sb.append('}');
            return;
        }
        if (value instanceof List<?> list) {
            if (list.isEmpty()) {
                sb.append("[]");
                return;
            }
            sb.append("[\n");
            for (int i = 0; i < list.size(); i++) {
                indent(sb, depth + 1);
                writePretty(list.get(i), sb, depth + 1);
                if (i + 1 < list.size()) {
                    sb.append(',');
                }
                sb.append('\n');
            }
            indent(sb, depth);
            sb.append(']');
            return;
        }
        sb.append(Json.stringify(String.valueOf(value))); // 未知类型兜底当字符串
    }

    /** 输出 depth 层缩进（每层两个空格）。 */
    private static void indent(StringBuilder sb, int depth) {
        for (int i = 0; i < depth; i++) {
            sb.append("  ");
        }
    }

    // ================================================================ tag 工具 / 杂项

    /**
     * tag 规范化：转半角、去首尾空白、转小写、空白→下划线、合并连续下划线、去首尾下划线。
     * 保留 Danbooru 常用的连字符与结尾括号（如 half-closed_eyes、infection_monitor_(arknights)）。
     * 结果是否合法用 {@link #isValidTag(String)} 判断。
     * 公开静态：界面的输入框提示、自测都直接用它，保证全项目一套规范化规则。
     */
    public static String normalizeTag(String raw) {
        if (raw == null) {
            return "";
        }
        String s = toHalfWidthAscii(raw).trim().toLowerCase(Locale.ROOT); // 全角→半角再小写
        s = s.replaceAll("\\s+", "_");   // 任意空白串 → 一个下划线（Purple Hair → purple_hair）
        s = s.replaceAll("_+", "_");     // 连续下划线合并成一个
        s = s.replaceAll("^_+|_+$", ""); // 掐掉首尾下划线
        return s;
    }

    /**
     * 规范化后的 tag 是否是允许的标签格式（小写字母/数字开头，可含 _ - 及结尾括号）。
     * 正则之外还要求至少含一个小写字母：纯数字/纯符号串不算有效标签。
     */
    public static boolean isValidTag(String tag) {
        if (tag == null || !TAG_PATTERN.matcher(tag).matches()) {
            return false; // 整串必须完全匹配（matches 而非 find）
        }
        for (int i = 0; i < tag.length(); i++) {
            char c = tag.charAt(i);
            if (c >= 'a' && c <= 'z') {
                return true; // 找到任一字母即通过
            }
        }
        return false; // 全是数字/下划线之类：拒绝
    }

    /**
     * 全角字符转半角：中文输入法常打出「ｐｕｒｐｌｅ＿ｈａｉｒ」，先转半角再规范化。
     * 全角 ASCII 区（U+FF01..U+FF5E）与半角差固定偏移 0xFEE0；全角/不换行空格统一成普通空格。
     */
    private static String toHalfWidthAscii(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '\uFF01' && c <= '\uFF5E') {
                sb.append((char) (c - 0xFEE0)); // 全角！～ → 半角!~
            } else if (c == '\u3000' || c == '\u00A0') {
                sb.append(' '); // 全角空格 / 不换行空格 → 普通空格（随后被规范化成下划线）
            } else {
                sb.append(c); // 其余字符（含中文）原样保留，交给后续格式校验去拒
            }
        }
        return sb.toString();
    }

    /** 当前时刻的 ISO 字符串（截断到秒，带时区偏移），createdAt/updatedAt 统一用它。 */
    private static String nowIso() {
        return OffsetDateTime.now().truncatedTo(ChronoUnit.SECONDS).format(TIME_FORMAT);
    }

    /** null 安全的 trim：null 当空串，省去到处判空。 */
    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    /** 把异常压成一句「类型: 消息」的中文可读描述（消息为空就只给类型名）。 */
    private static String describe(Throwable t) {
        if (t == null) {
            return "未知错误";
        }
        String message = t.getMessage();
        String type = t.getClass().getSimpleName();
        return (message == null || message.isBlank()) ? type : type + ": " + message;
    }

    /**
     * 一份完整词库的内存快照（加载 / 恢复时在内存里先算好，再一次性提交）。
     * 私有不可变小结构：四个 final 字段，parseLibrary 产出、apply/commit/render 消费。
     */
    private static final class LibraryData {
        final LinkedHashMap<String, PromptTerm> terms; // tag → 词条（保序）
        final List<PromptCategory> categories;         // 已排序的不可变分类表
        final int version;                             // 文件版本号
        final String updatedAt;                        // 最近保存时间（ISO 字符串）

        LibraryData(LinkedHashMap<String, PromptTerm> terms, List<PromptCategory> categories,
                    int version, String updatedAt) {
            this.terms = terms;
            this.categories = categories;
            this.version = version;
            this.updatedAt = updatedAt == null ? "" : updatedAt; // null 归一成空串
        }
    }
}