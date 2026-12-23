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
 * 本地提示词库服务：文件读写 + 内存索引 + 校验 + 中文检索。
 *
 * 存储（按《提示词库-本地存储与中文使用设计》细化稿）：
 * <pre>
 *   &lt;root&gt;/data/prompt_library/library.json     唯一的本地工作文件（用户可改）
 *   &lt;root&gt;/data/prompt_library/library.json.bak 每次保存前的自动备份
 *   &lt;root&gt;/data/prompt_library/seed.json        内置种子（由 tools/sync_prompt_library.js 生成）
 * </pre>
 *
 * 加载规则：library.json 缺失 → 从 seed.json 初始化；损坏 → 先试 .bak，再不行从 seed 重建。
 * 写入规则：每次 add/update/delete/收藏前把旧 library.json 复制为 .bak，再写 library.json.tmp，
 * 最后 ATOMIC_MOVE 替换；任一步失败都抛 {@link PromptLibraryException}，内存与旧文件保持原样。
 *
 * 线程：所有公开方法 synchronized，返回的列表均为不可变快照；Swing 在 EDT 同步调用即可。
 */
public class PromptLibraryService {

    /** 当前文件格式版本。 */
    public static final String SCHEMA = "animlite.promptlib.v1";

    private static final String DIR_NAME = "prompt_library";
    private static final String LIBRARY_NAME = "library.json";
    private static final String BACKUP_NAME = "library.json.bak";
    private static final String SEED_NAME = "seed.json";

    /** 与 tools/sync_prompt_library.js 的 normalizeTag / isValidTag 保持一致。 */
    private static final Pattern TAG_PATTERN =
            Pattern.compile("[a-z0-9][a-z0-9_-]*(?:\\([a-z0-9_-]+\\))?");
    private static final Set<String> VALID_SOURCES = Set.of("builtin", "user", "wiki");
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private final Path dataDir;
    private final Path libraryFile;
    private final Path backupFile;
    private final Path seedFile;

    private LinkedHashMap<String, PromptTerm> terms = new LinkedHashMap<>();
    private List<PromptCategory> categories = List.of();
    private int version = 1;
    private String loadMessage = "";

    /**
     * 自动加载词库。
     *
     * @param root 项目根目录（文件位于 root/data/prompt_library/）
     */
    public PromptLibraryService(Path root) {
        if (root == null) {
            throw new PromptLibraryException("提示词库根目录不能为空");
        }
        Path normalizedRoot = root.toAbsolutePath().normalize();
        this.dataDir = normalizedRoot.resolve("data").resolve(DIR_NAME);
        this.libraryFile = dataDir.resolve(LIBRARY_NAME);
        this.backupFile = dataDir.resolve(BACKUP_NAME);
        this.seedFile = dataDir.resolve(SEED_NAME);
        loadInitial();
    }

    // ================================================================ 读取 / 检索

    /**
     * 中文/英文检索。keyword 为空 = 全部；匹配 zh、aliases、tag、description（忽略大小写）。
     * categoryId 为 null/空 = 全部分类；onlyFavorite = 只看收藏。
     */
    public synchronized List<PromptTerm> search(String keyword, String categoryId, boolean onlyFavorite) {
        String kw = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        String cat = categoryId == null ? "" : categoryId.trim();
        List<PromptTerm> out = new ArrayList<>();
        for (PromptTerm term : terms.values()) {
            if (onlyFavorite && !term.isFavorite()) {
                continue;
            }
            if (!cat.isEmpty() && !term.getCategory().equals(cat)) {
                continue;
            }
            if (kw.isEmpty() || matches(term, kw)) {
                out.add(term);
            }
        }
        return List.copyOf(out);
    }

    private static boolean matches(PromptTerm term, String lowerKeyword) {
        if (term.getTag().toLowerCase(Locale.ROOT).contains(lowerKeyword)) {
            return true;
        }
        if (term.getZh().toLowerCase(Locale.ROOT).contains(lowerKeyword)) {
            return true;
        }
        if (term.getDescription().toLowerCase(Locale.ROOT).contains(lowerKeyword)) {
            return true;
        }
        for (String alias : term.getAliases()) {
            if (alias.toLowerCase(Locale.ROOT).contains(lowerKeyword)) {
                return true;
            }
        }
        return false;
    }

    /** 全部词条（按库内顺序的不可变快照）。 */
    public synchronized List<PromptTerm> all() {
        return List.copyOf(terms.values());
    }

    /** 分类（按 order 排序；不可变）。 */
    public synchronized List<PromptCategory> categories() {
        return categories;
    }

    /** 按 tag 取词条（会自动规范化大小写/空格）；不存在返回 null。 */
    public synchronized PromptTerm get(String tag) {
        String key = normalizeTag(tag);
        return key.isEmpty() ? null : terms.get(key);
    }

    /** 是否已有该 tag（整体设计 §4 的 contains 便捷方法）。 */
    public synchronized boolean contains(String tag) {
        String key = normalizeTag(tag);
        return !key.isEmpty() && terms.containsKey(key);
    }

    public synchronized int count() {
        return terms.size();
    }

    /** 加载时发生的自动恢复说明；正常加载为空串。可直接显示给用户。 */
    public synchronized String getLoadMessage() {
        return loadMessage == null ? "" : loadMessage;
    }

    /** library.json 的实际路径（便于界面显示/排查）。 */
    public Path getLibraryFile() {
        return libraryFile;
    }

    // ================================================================ 增删改 / 收藏

    /**
     * 新增词条并立即保存。tag 会规范化；source 缺省为 user；createdAt/updatedAt 自动填。
     *
     * @return 实际写入的词条（tag 已规范化、来源/时间已填）
     * @throws PromptLibraryException 校验失败、重复 tag 或保存失败（内存不变）
     */
    public synchronized PromptTerm add(PromptTerm term) {
        if (term == null) {
            throw new PromptLibraryException("新增失败：词条不能为空");
        }
        String tag = normalizeTag(term.getTag());
        requireValidTag(tag);
        if (terms.containsKey(tag)) {
            throw new PromptLibraryException(
                    "新增失败：tag 已存在（已有此词条）：「" + tag + "」，请直接编辑它，或换一个 tag");
        }
        String now = nowIso();
        String source = normalizeSource(term.getSource(), "user");
        PromptTerm next = buildValidated(term, tag, source, now, now, "新增");
        LinkedHashMap<String, PromptTerm> nextTerms = new LinkedHashMap<>(terms);
        nextTerms.put(tag, next);
        commit(nextTerms, version + 1, now);
        return next;
    }

    /**
     * 修改词条并立即保存；允许改 tag（主键）。createdAt 保留，updatedAt=now。
     * 内置词（source=builtin）编辑后 source 仍为 builtin；其它情况 source 缺省沿用旧值。
     *
     * @throws PromptLibraryException 旧词条不存在、新 tag 重复、校验失败或保存失败
     */
    public synchronized PromptTerm update(String oldTag, PromptTerm term) {
        if (term == null) {
            throw new PromptLibraryException("修改失败：修改后的词条不能为空");
        }
        String oldKey = normalizeTag(oldTag);
        PromptTerm old = oldKey.isEmpty() ? null : terms.get(oldKey);
        if (old == null) {
            throw new PromptLibraryException("修改失败：要修改的词条不存在：" + oldTag);
        }
        String newTag = normalizeTag(term.getTag());
        requireValidTag(newTag);
        if (!newTag.equals(oldKey) && terms.containsKey(newTag)) {
            throw new PromptLibraryException(
                    "修改失败：新的 tag「" + newTag + "」已存在，不能改成它（可考虑合并词条）");
        }
        String now = nowIso();
        String source;
        if ("builtin".equals(old.getSource())) {
            source = "builtin"; // 编辑内置词不改变来源
        } else {
            source = normalizeSource(term.getSource(),
                    old.getSource().isEmpty() ? "user" : old.getSource());
        }
        String createdAt = old.getCreatedAt().isEmpty() ? now : old.getCreatedAt();
        PromptTerm next = buildValidated(term, newTag, source, createdAt, now, "修改");

        LinkedHashMap<String, PromptTerm> nextTerms = new LinkedHashMap<>();
        for (Map.Entry<String, PromptTerm> entry : terms.entrySet()) {
            if (entry.getKey().equals(oldKey)) {
                nextTerms.put(newTag, next);
            } else {
                nextTerms.put(entry.getKey(), entry.getValue());
            }
        }
        commit(nextTerms, version + 1, now);
        return next;
    }

    /**
     * 按 tag 删除并立即保存。
     *
     * @return 词条存在并已删除返回 true；不存在返回 false（不写盘）
     */
    public synchronized boolean delete(String tag) {
        String key = normalizeTag(tag);
        if (key.isEmpty() || !terms.containsKey(key)) {
            return false;
        }
        LinkedHashMap<String, PromptTerm> nextTerms = new LinkedHashMap<>(terms);
        nextTerms.remove(key);
        commit(nextTerms, version + 1, nowIso());
        return true;
    }

    /** 切换收藏并立即保存。 */
    public synchronized PromptTerm toggleFavorite(String tag) {
        String key = normalizeTag(tag);
        PromptTerm current = key.isEmpty() ? null : terms.get(key);
        if (current == null) {
            throw new PromptLibraryException("设置收藏失败：词条不存在：" + tag);
        }
        return setFavorite(key, !current.isFavorite());
    }

    /** 显式设置收藏并立即保存（状态未变化时直接返回，不写盘）。 */
    public synchronized PromptTerm setFavorite(String tag, boolean favorite) {
        String key = normalizeTag(tag);
        PromptTerm current = key.isEmpty() ? null : terms.get(key);
        if (current == null) {
            throw new PromptLibraryException("设置收藏失败：词条不存在：" + tag);
        }
        if (current.isFavorite() == favorite) {
            return current;
        }
        String now = nowIso();
        PromptTerm updated = new PromptTerm(current.getTag(), current.getZh(), current.getAliases(),
                current.getCategory(), current.getDescription(), current.getExample(),
                current.getSource(), favorite, current.getCreatedAt(), now);
        LinkedHashMap<String, PromptTerm> nextTerms = new LinkedHashMap<>(terms);
        nextTerms.put(key, updated);
        commit(nextTerms, version + 1, now);
        return updated;
    }

    // ================================================================ 备份恢复

    /**
     * 恢复上次备份（library.json.bak）。先完整校验备份，再原子写回 library.json 并重载内存。
     * 备份不存在或损坏时抛 PromptLibraryException，当前内存与 library.json 均不变。
     * 注意：恢复本身不改写 .bak（所以恢复后仍可再次用同一份备份做还原）。
     */
    public synchronized void restoreBackup() {
        if (!Files.isRegularFile(backupFile)) {
            throw new PromptLibraryException("恢复备份失败：备份文件 library.json.bak 不存在");
        }
        LibraryData backup;
        try {
            backup = parseLibrary(readText(backupFile));
        } catch (Exception e) {
            throw new PromptLibraryException(
                    "恢复备份失败：备份文件 library.json.bak 已损坏，无法读取（" + describe(e) + "）", e);
        }
        try {
            writeAtomically(libraryFile, render(backup));
        } catch (IOException e) {
            throw new PromptLibraryException(
                    "恢复备份失败：无法写回 library.json（" + describe(e) + "），原词库保持不变", e);
        }
        apply(backup);
        loadMessage = "已从上次备份恢复（共 " + backup.terms.size() + " 条）";
        Log.info("提示词库：%s", loadMessage);
    }

    // ================================================================ 加载 / 恢复逻辑

    private void loadInitial() {
        loadMessage = "";
        String mainError = null;
        if (Files.isRegularFile(libraryFile)) {
            try {
                apply(parseLibrary(readText(libraryFile)));
                return;
            } catch (RuntimeException | IOException e) {
                mainError = describe(e);
                Log.warn("提示词库：library.json 无法读取，尝试上次备份（%s）", mainError);
            }
        }

        // 只有 library.json 存在但损坏时才尝试 .bak；文件缺失按设计直接用 seed 初始化
        if (mainError != null && Files.isRegularFile(backupFile)) {
            try {
                LibraryData fromBackup = parseLibrary(readText(backupFile));
                String writeError = writeRecovered(fromBackup);
                apply(fromBackup);
                loadMessage = "library.json 已损坏，已从上次备份 library.json.bak 恢复（共 "
                        + fromBackup.terms.size() + " 条）" + writeErrorSuffix(writeError);
                Log.warn("提示词库：%s", loadMessage);
                return;
            } catch (RuntimeException | IOException backupError) {
                mainError = mainError + "；备份也不可用：" + describe(backupError);
                Log.warn("提示词库：备份恢复失败（%s）", describe(backupError));
            }
        }

        try {
            if (!Files.isRegularFile(seedFile)) {
                throw new IOException("找不到内置种子文件 " + seedFile);
            }
            LibraryData fromSeed = parseLibrary(readText(seedFile));
            String writeError = writeRecovered(fromSeed);
            apply(fromSeed);
            if (mainError == null) {
                loadMessage = "词库文件不存在，已从内置种子初始化（共 " + fromSeed.terms.size() + " 条）"
                        + writeErrorSuffix(writeError);
                Log.info("提示词库：%s", loadMessage);
            } else {
                loadMessage = "library.json 与备份均不可用，已从内置种子重建（共 "
                        + fromSeed.terms.size() + " 条），请检查" + writeErrorSuffix(writeError);
                Log.warn("提示词库：%s（原错误：%s）", loadMessage, mainError);
            }
        } catch (RuntimeException | IOException seedError) {
            throw new PromptLibraryException("提示词库加载失败：library.json"
                    + (mainError == null ? " 不存在" : " 已损坏（" + mainError + "）")
                    + "，备份不可用，内置种子 seed.json 也无法读取：" + describe(seedError), seedError);
        }
    }

    private static String writeErrorSuffix(String writeError) {
        return writeError == null ? "" : "（但写回 library.json 失败：" + writeError + "）";
    }

    /** 用恢复出的数据写回 library.json（不轮换 .bak，避免把损坏文件盖到好备份上）。 */
    private String writeRecovered(LibraryData data) {
        try {
            writeAtomically(libraryFile, render(data));
            return null;
        } catch (IOException e) {
            String error = describe(e);
            Log.warn("提示词库：恢复后写回 library.json 失败（%s）", error);
            return error;
        }
    }

    private void apply(LibraryData data) {
        this.terms = new LinkedHashMap<>(data.terms);
        this.categories = data.categories;
        this.version = data.version;
    }

    /** 读取并严格校验一份词库 JSON；任何结构问题都抛 IllegalArgumentException。 */
    private static LibraryData parseLibrary(String jsonText) {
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
        Map<String, Object> doc = Json.asObject(parsed);
        String schema = Json.string(doc, "schema", "");
        if (!SCHEMA.equals(schema)) {
            throw new IllegalArgumentException("schema 不是 " + SCHEMA + "（实际：" + schema + "）");
        }

        int fileVersion = 1;
        String updatedAt = "";
        Object metaObj = doc.get("meta");
        if (metaObj instanceof Map<?, ?>) {
            Map<String, Object> meta = Json.asObject(metaObj);
            fileVersion = Math.max(1, Json.integer(meta, "version", 1));
            updatedAt = Json.string(meta, "updatedAt", "");
        }

        Object catsObj = doc.get("categories");
        if (!(catsObj instanceof List<?>)) {
            throw new IllegalArgumentException("缺少 categories 数组");
        }
        LinkedHashMap<String, PromptCategory> catMap = new LinkedHashMap<>();
        int catIndex = 0;
        for (Object item : (List<?>) catsObj) {
            catIndex++;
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
            String name = trim(Json.string(m, "name", id));
            int order = Json.integer(m, "order", catIndex);
            catMap.put(id, new PromptCategory(id, name, order));
        }
        if (catMap.isEmpty()) {
            throw new IllegalArgumentException("categories 不能为空");
        }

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
            String tag = normalizeTag(rawTag);
            if (!isValidTag(tag)) {
                throw new IllegalArgumentException("terms 第 " + termIndex + " 项的 tag 不合法：" + rawTag);
            }
            if (loaded.containsKey(tag)) {
                throw new IllegalArgumentException("terms 中出现重复 tag：" + tag);
            }
            String category = trim(Json.string(m, "category"));
            if (!catMap.containsKey(category)) {
                throw new IllegalArgumentException("词条 " + tag + " 的分类不存在：" + category);
            }
            Object aliasesObj = m.get("aliases");
            if (aliasesObj != null && !(aliasesObj instanceof List<?>)) {
                throw new IllegalArgumentException("词条 " + tag + " 的 aliases 不是数组");
            }
            List<String> aliases = Json.asStringList(aliasesObj);
            String source = trim(Json.string(m, "source"));
            if (source.isEmpty()) {
                source = "builtin";
            }
            if (!VALID_SOURCES.contains(source)) {
                throw new IllegalArgumentException("词条 " + tag + " 的 source 不合法：" + source);
            }
            Object favoriteObj = m.get("favorite");
            if (favoriteObj != null && !(favoriteObj instanceof Boolean)) {
                throw new IllegalArgumentException("词条 " + tag + " 的 favorite 不是布尔值");
            }
            boolean favorite = Boolean.TRUE.equals(favoriteObj);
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
            loaded.put(tag, term);
        }

        List<PromptCategory> cats = new ArrayList<>(catMap.values());
        cats.sort(Comparator.comparingInt(PromptCategory::getOrder)
                .thenComparing(PromptCategory::getId));
        return new LibraryData(loaded, List.copyOf(cats), fileVersion, updatedAt);
    }

    // ================================================================ 校验 / 写入

    private PromptTerm buildValidated(PromptTerm input, String tag, String source,
                                      String createdAt, String updatedAt, String operation) {
        String category = trim(input.getCategory());
        if (category.isEmpty()) {
            throw new PromptLibraryException(operation + "失败：分类不能为空，请选择一个分类");
        }
        if (!hasCategory(category)) {
            throw new PromptLibraryException(operation + "失败：分类不存在：" + category);
        }
        checkSafety("tag", tag);

        String zh = trim(input.getZh());
        String description = trim(input.getDescription());
        String example = trim(input.getExample());
        checkSafety("中文名 zh", zh);
        // description 是解释文本，不参与提示词校验；否则内置词条改不动。
        checkSafety("示例 example", example);

        List<String> aliases = new ArrayList<>();
        Set<String> seenAliases = new LinkedHashSet<>();
        for (String rawAlias : input.getAliases()) {
            String alias = trim(rawAlias);
            if (alias.isEmpty()) {
                continue;
            }
            String aliasKey = alias.toLowerCase(Locale.ROOT);
            if (!seenAliases.add(aliasKey)) {
                continue;
            }
            checkSafety("别名「" + alias + "」", alias);
            aliases.add(alias);
        }

        return new PromptTerm(tag, zh, aliases, category, description, example,
                source, input.isFavorite(), createdAt, updatedAt);
    }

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

    private static void checkSafety(String fieldLabel, String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        SafetyGuard.Result result = SafetyGuard.check(text);
        if (result.isBlocked()) {
            throw new PromptLibraryException("文本校验未通过：" + fieldLabel + " " + result.getMessage());
        }
    }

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
     * 保存新快照：旧 library.json → .bak，新内容 → library.json.tmp → ATOMIC_MOVE 替换。
     * 只有落盘成功才替换内存状态；失败抛中文异常，内存保持调用前状态。
     */
    private void commit(Map<String, PromptTerm> nextTerms, int nextVersion, String now) {
        LibraryData next = new LibraryData(new LinkedHashMap<>(nextTerms), categories, nextVersion, now);
        try {
            Files.createDirectories(dataDir);
            rotateBackup();
            writeAtomically(libraryFile, render(next));
        } catch (IOException e) {
            throw new PromptLibraryException(
                    "保存提示词库失败：" + describe(e) + "（本次修改已回滚，原词库未被破坏）", e);
        }
        this.terms = new LinkedHashMap<>(nextTerms);
        this.version = nextVersion;
    }

    private void rotateBackup() throws IOException {
        if (!Files.isRegularFile(libraryFile)) {
            return;
        }
        Path backupTmp = backupFile.resolveSibling(BACKUP_NAME + ".tmp");
        try {
            Files.copy(libraryFile, backupTmp, StandardCopyOption.REPLACE_EXISTING);
            try {
                Files.move(backupTmp, backupFile,
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(backupTmp, backupFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            try {
                Files.deleteIfExists(backupTmp);
            } catch (IOException ignored) {
                // 清理临时文件失败不影响主流程；下次保存会覆盖它
            }
        }
    }

    /** 写 UTF-8 临时文件再原子替换；失败时清理临时文件，目标旧文件保持不变。 */
    private static void writeAtomically(Path target, String text) throws IOException {
        Path dir = target.getParent();
        if (dir != null) {
            Files.createDirectories(dir);
        }
        String tmpName = target.getFileName().toString() + ".tmp";
        Path tmp = target.resolveSibling(tmpName);
        try {
            Files.writeString(tmp, text, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // 已成功 move 时 tmp 不存在；失败时尽力清理
            }
        }
    }

    private static String readText(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8);
    }

    /** 把当前快照渲染成与 seed.json 同结构的 JSON（UTF-8 文本，带缩进便于用户直接改）。 */
    private static String render(LibraryData data) {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("schema", SCHEMA);
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("version", data.version);
        meta.put("updatedAt", data.updatedAt == null ? "" : data.updatedAt);
        meta.put("count", data.terms.size());
        doc.put("meta", meta);

        List<Object> cats = new ArrayList<>();
        for (PromptCategory category : data.categories) {
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("id", category.getId());
            c.put("name", category.getName());
            c.put("order", category.getOrder());
            cats.add(c);
        }
        doc.put("categories", cats);

        List<Object> list = new ArrayList<>();
        for (PromptTerm term : data.terms.values()) {
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("tag", term.getTag());
            t.put("zh", term.getZh());
            t.put("aliases", new ArrayList<>(term.getAliases()));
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
        return prettyJson(doc) + "\n";
    }

    private static String prettyJson(Object value) {
        StringBuilder sb = new StringBuilder(1 << 16);
        writePretty(value, sb, 0);
        return sb.toString();
    }

    private static void writePretty(Object value, StringBuilder sb, int depth) {
        if (value == null) {
            sb.append("null");
            return;
        }
        if (value instanceof String s) {
            sb.append(Json.stringify(s));
            return;
        }
        if (value instanceof Boolean || value instanceof Number) {
            sb.append(Json.stringify(value));
            return;
        }
        if (value instanceof Map<?, ?> map) {
            if (map.isEmpty()) {
                sb.append("{}");
                return;
            }
            sb.append("{\n");
            int i = 0;
            int n = map.size();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                indent(sb, depth + 1);
                sb.append(Json.stringify(String.valueOf(entry.getKey()))).append(": ");
                writePretty(entry.getValue(), sb, depth + 1);
                if (++i < n) {
                    sb.append(',');
                }
                sb.append('\n');
            }
            indent(sb, depth);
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
        sb.append(Json.stringify(String.valueOf(value)));
    }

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
     */
    public static String normalizeTag(String raw) {
        if (raw == null) {
            return "";
        }
        String s = toHalfWidthAscii(raw).trim().toLowerCase(Locale.ROOT);
        s = s.replaceAll("\\s+", "_");
        s = s.replaceAll("_+", "_");
        s = s.replaceAll("^_+|_+$", "");
        return s;
    }

    /** 规范化后的 tag 是否是允许的标签格式（小写字母/数字开头，可含 _ - 及结尾括号）。 */
    public static boolean isValidTag(String tag) {
        if (tag == null || !TAG_PATTERN.matcher(tag).matches()) {
            return false;
        }
        for (int i = 0; i < tag.length(); i++) {
            char c = tag.charAt(i);
            if (c >= 'a' && c <= 'z') {
                return true;
            }
        }
        return false;
    }

    private static String toHalfWidthAscii(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '\uFF01' && c <= '\uFF5E') {
                sb.append((char) (c - 0xFEE0));
            } else if (c == '\u3000' || c == '\u00A0') {
                sb.append(' ');
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String nowIso() {
        return OffsetDateTime.now().truncatedTo(ChronoUnit.SECONDS).format(TIME_FORMAT);
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private static String describe(Throwable t) {
        if (t == null) {
            return "未知错误";
        }
        String message = t.getMessage();
        String type = t.getClass().getSimpleName();
        return (message == null || message.isBlank()) ? type : type + ": " + message;
    }

    /** 一份完整词库的内存快照（加载 / 恢复时在内存里先算好，再一次性提交）。 */
    private static final class LibraryData {
        final LinkedHashMap<String, PromptTerm> terms;
        final List<PromptCategory> categories;
        final int version;
        final String updatedAt;

        LibraryData(LinkedHashMap<String, PromptTerm> terms, List<PromptCategory> categories,
                    int version, String updatedAt) {
            this.terms = terms;
            this.categories = categories;
            this.version = version;
            this.updatedAt = updatedAt == null ? "" : updatedAt;
        }
    }
}
