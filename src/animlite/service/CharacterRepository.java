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
 * 角色卡仓库：加载「Anima 角色库快照」+ 旧的 data/cards/*.json 自定义卡。
 *
 * 2026-12 起的数据来源有两层：
 *   1. data/library/characters.json —— 从 Anima character-db 导出的 base 形态快照（只读）；
 *   2. data/cards/*.json           —— Java 本地采集（source=local）与旧自定义卡（source=custom）。
 * 两个来源合在一个 LinkedHashMap 里，快照先加载；id 重复时保留先加载的那张。
 *
 * 存储选型是「内存集合（LinkedHashMap）」（课程要求三选一之一），
 * 好处是查询 O(1) 且保持文件加载顺序；坏处是重启即丢，所以原始数据始终以文件为准。
 */
public class CharacterRepository {

    private final Map<String, CharacterCard> cards = new LinkedHashMap<>();
    private int skipped;
    private int libraryCount;
    private Map<String, Object> libraryMeta = Map.of();

    /**
     * 兼容旧入口：清空后只加载一个 cards 目录（data/cards）——不再带 Anima 快照。
     * 正常启动请用 {@link #reload(Path)}。
     */
    public void loadAll(Path dir) {
        cards.clear();
        skipped = 0;
        libraryCount = 0;
        libraryMeta = Map.of();
        loadFolder(dir);
        Log.info("角色卡加载完成：成功 %d 张，跳过 %d 张", cards.size(), skipped);
    }

    /** 完整重载：先读角色库快照（若存在），再读本地角色卡目录（data/cards）。 */
    public void reload(Path root) {
        cards.clear();
        skipped = 0;
        libraryCount = 0;
        libraryMeta = Map.of();

        Path libraryFile = root.resolve("data").resolve("library").resolve("characters.json");
        if (Files.isRegularFile(libraryFile)) {
            loadLibrary(libraryFile);
        } else {
            Log.warn("没有找到角色库快照：%s", libraryFile);
            Log.warn("请先运行 tools/sync_anima_library.js（或 sync_library.bat）导出；现在只能用自定义卡。");
        }
        loadFolder(root.resolve("data").resolve("cards"));
        Log.info("角色库加载完成：Anima 快照 %d 张 + 自定义 %d 张，跳过 %d 张",
            libraryCount, cards.size() - libraryCount, skipped);
    }

    /** 读取角色库快照：schema=animlite.library.v1。单条损坏只跳过该条。 */
    private void loadLibrary(Path file) {
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            Map<String, Object> root = Json.asObject(Json.parse(text));
            Object metaRaw = root.get("meta");
            if (metaRaw instanceof Map<?, ?>) {
                libraryMeta = Json.asObject(metaRaw);
            }
            Object listRaw = root.get("characters");
            if (!(listRaw instanceof List<?>)) {
                throw new IllegalArgumentException("快照缺少 characters 数组");
            }
            for (Object item : Json.asArray(listRaw)) {
                try {
                    CharacterCard card = fromJson(Json.asObject(item));
                    if (cards.containsKey(card.getId())) {
                        Log.warn("角色卡 id 重复，已跳过：%s", card.getId());
                        skipped++;
                        continue;
                    }
                    cards.put(card.getId(), card);
                    libraryCount++;
                } catch (CardParseException | RuntimeException e) {
                    skipped++;
                    Log.warn("跳过损坏的角色库记录：%s", e.getMessage());
                }
            }
            Log.info("Anima 角色库快照：%d 张（%s）", libraryCount,
                String.valueOf(libraryMeta.getOrDefault("filterVersion", "?")));
        } catch (IOException e) {
            Log.error("读取角色库快照失败：%s", e.getMessage());
        } catch (RuntimeException e) {
            Log.error("解析角色库快照失败：%s", e.getMessage());
        }
    }

    /** 加载一个目录下所有 .json（本地采集卡 / 自定义卡）；单个文件坏掉只跳过并告警，不影响其它卡片。 */
    private void loadFolder(Path dir) {
        if (!Files.isDirectory(dir)) {
            Log.warn("角色卡目录不存在：%s", dir);
            return;
        }
        try {
            List<Path> files = new ArrayList<>();
            try (var stream = Files.list(dir)) {
                stream.filter(p -> p.toString().endsWith(".json")).sorted().forEach(files::add);
            }
            for (Path file : files) {
                try {
                    CharacterCard card = loadOne(file);
                    if (cards.containsKey(card.getId())) {
                        Log.warn("角色卡 id 重复，已跳过：%s", card.getId());
                        skipped++;
                        continue;
                    }
                    cards.put(card.getId(), card);
                } catch (CardParseException e) {
                    skipped++;
                    Log.warn("跳过损坏的角色卡 %s：%s", file.getFileName(), e.getMessage());
                }
            }
        } catch (IOException e) {
            Log.error("扫描角色卡目录失败：%s", e.getMessage());
        }
    }

    private CharacterCard loadOne(Path file) throws CardParseException {
        String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new CardParseException("读取失败：" + file.getFileName(), e);
        }
        Map<String, Object> root;
        try {
            root = Json.asObject(Json.parse(text));
        } catch (RuntimeException e) {
            throw new CardParseException("JSON 格式错误：" + e.getMessage(), e);
        }
        return fromJson(root);
    }

    /** 旧卡 JSON 与角色库快照记录都走这里（快照缺 series/character 时从 work/nameEn 回退）。 */
    private CharacterCard fromJson(Map<String, Object> root) throws CardParseException {
        String id = Json.string(root, "id");
        if (id == null || id.isBlank()) {
            throw new CardParseException("缺少 id 字段", null);
        }
        String series = Json.string(root, "series", "");
        if (series.isBlank()) {
            series = Json.string(root, "work", "");
        }
        String character = Json.string(root, "character", "");
        if (character.isBlank()) {
            character = Json.string(root, "nameEn", "");
        }
        String morph = Json.string(root, "morph", "default");
        CharacterCard card = new CharacterCard(id, Json.string(root, "name", id), series, character, morph);
        card.setNameEn(Json.string(root, "nameEn", ""));
        card.setWorkName(Json.string(root, "workName", ""));
        card.setTrigger(Json.string(root, "trigger", ""));
        card.setSubject(Json.string(root, "subject", ""));
        card.setSource(Json.string(root, "source", "custom"));
        card.setStatus(Json.string(root, "status", ""));

        Object tagsByCategory = root.get("tagsByCategory");
        if (tagsByCategory instanceof Map<?, ?>) {
            for (Map.Entry<String, Object> e : Json.asObject(tagsByCategory).entrySet()) {
                for (String tag : Json.asStringList(e.getValue())) {
                    card.addCategoryTag(e.getKey(), tag);
                }
            }
        }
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
        // subject 里的 1girl/solo 如果在 flat tags 里缺失，也补进去
        for (String part : card.getSubject().split(",")) {
            String t = part.trim();
            if (!t.isEmpty() && !card.getTags().contains(t)) {
                card.addTag(t);
            }
        }
        for (String look : Json.asStringList(root.get("looks"))) {
            card.addLook(look);
        }
        for (String tag : Json.asStringList(root.get("negative"))) {
            card.addNegative(tag);
        }
        // 可选：loras: [{"name":"...", "strength":0.8}]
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
        if (root.get("params") instanceof Map) {
            Map<String, Object> params = Json.asObject(root.get("params"));
            GenParams defaults = card.getDefaults();
            defaults.setWidth(Json.integer(params, "width", defaults.getWidth()));
            defaults.setHeight(Json.integer(params, "height", defaults.getHeight()));
            defaults.setSteps(Json.integer(params, "steps", defaults.getSteps()));
            defaults.setCfg(Json.decimal(params, "cfg", defaults.getCfg()));
            defaults.setSeed(Json.longValue(params, "seed", defaults.getSeed()));
        }
        return card;
    }

    public CharacterCard get(String id) {
        return cards.get(id);
    }

    public List<CharacterCard> all() {
        return Collections.unmodifiableList(new ArrayList<>(cards.values()));
    }

    /** 关键字过滤：ID / 中文名 / 英文名 / 作品 / trigger / 标签 任一包含即可（不区分大小写）。 */
    public List<CharacterCard> search(String keyword) {
        String k = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        if (k.isEmpty()) {
            return all();
        }
        List<CharacterCard> out = new ArrayList<>();
        for (CharacterCard card : cards.values()) {
            if (matches(card, k)) {
                out.add(card);
            }
        }
        return out;
    }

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
        for (String tag : card.getTags()) {
            if (tag != null && tag.toLowerCase(Locale.ROOT).contains(k)) {
                return true;
            }
        }
        return false;
    }

    public int size() {
        return cards.size();
    }

    public int getSkipped() {
        return skipped;
    }

    public int getLibraryCount() {
        return libraryCount;
    }

    public int getCustomCount() {
        return cards.size() - libraryCount;
    }

    /** 角色库快照文件里的 meta（generatedAt / exportedCount / filterVersion ...）；没有快照时为空 Map。 */
    public Map<String, Object> getLibraryMeta() {
        return libraryMeta;
    }
}
