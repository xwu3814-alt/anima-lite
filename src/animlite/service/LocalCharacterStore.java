package animlite.service;

import animlite.model.CharacterDraft;
import animlite.util.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Java 本地采集角色的存储。
 *
 * 不碰随项目提供的 data/library/characters.json；写入 data/cards/local_*.json，
 * 和历史自定义卡共用同一套 CharacterRepository 加载逻辑。写完后由界面重载仓库即可出现。
 */
public final class LocalCharacterStore {

    private LocalCharacterStore() {
    }

    /** 把界面里用逗号 / 换行分隔的标签文本切成去重列表，并统一成小写下划线形式。 */
    public static List<String> parseTags(String text) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (text == null) {
            return List.of();
        }
        for (String raw : text.split("[,\\n]")) {
            String tag = normalizeTag(raw);
            if (!tag.isEmpty()) {
                out.add(tag);
            }
        }
        return List.copyOf(out);
    }

    /** 标签规范化：trim、小写、空白转下划线。 */
    public static String normalizeTag(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim().toLowerCase(Locale.ROOT);
        s = s.replaceAll("\\s+", "_");
        s = s.replaceAll("_+", "_");
        return s.replaceAll("^_+|_+$", "");
    }

    /** 由草稿计算本地 ID：有 Danbooru 标签时用 local/ + 标签，否则由英文名或显示名派生。 */
    public static String idFor(CharacterDraft draft) {
        String tag = normalizeTag(draft.tag());
        if (!tag.isEmpty()) {
            return "local/" + tag.replaceAll("[^a-z0-9_().\\-]+", "_");
        }
        String source = draft.nameEn().isBlank() ? draft.name() : draft.nameEn();
        String slug = source == null ? "" : source.trim().toLowerCase(Locale.ROOT)
            .replaceAll("[^a-z0-9]+", "_")
            .replaceAll("^_+|_+$", "");
        if (slug.isEmpty()) {
            slug = "character_" + Long.toString(System.currentTimeMillis(), 36);
        }
        return "local/" + slug;
    }

    /** 从 Danbooru 标签取作品 slug：fern_(sousou_no_frieren) → sousou_no_frieren。 */
    public static String workFromTag(String tag) {
        String t = normalizeTag(tag);
        int at = t.indexOf("_(");
        if (at >= 0 && t.endsWith(")")) {
            return t.substring(at + 2, t.length() - 1);
        }
        return "";
    }

    /**
     * 保存一份本地角色草稿。
     *
     * 步骤：① 校验显示名 → ② 算 local ID 并找同 ID 的旧文件 → ③ 未允许覆盖则报错 →
     * ④ 补默认值（英文名 / 触发词 / 作品）→ ⑤ 组装与 CharacterRepository 兼容的 JSON →
     * ⑥ 写 .tmp 后原子替换。JSON 的 source 固定为 "local"。
     *
     * @param overwrite true 时覆盖已有的同 ID 本地卡；false 时若已存在则抛 IOException
     * @return 写入的角色卡 JSON 文件
     */
    public static Path save(Path projectRoot, CharacterDraft draft, boolean overwrite) throws IOException {
        if (draft == null) {
            throw new IllegalArgumentException("角色草稿不能为空");
        }
        String name = draft.name().trim();
        if (name.isEmpty()) {
            throw new IllegalArgumentException("显示名称不能为空");
        }
        String id = idFor(draft);
        Path cardsDir = projectRoot.resolve("data").resolve("cards");
        Files.createDirectories(cardsDir);

        Path file = findFileForId(cardsDir, id);
        if (file == null) {
            String slug = id.substring("local/".length()).toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "_")
                .replaceAll("^_+|_+$", "");
            if (slug.isEmpty()) {
                slug = "character";
            }
            file = cardsDir.resolve("local_" + slug + ".json");
        }
        if (Files.exists(file) && !overwrite) {
            throw new IOException("本地角色已存在（" + id + "）。请确认覆盖，或修改角色标签后再采集。");
        }

        String tag = normalizeTag(draft.tag());
        String nameEn = draft.nameEn().trim();
        String trigger = draft.trigger().trim();
        if (nameEn.isEmpty()) {
            nameEn = draft.name().trim();
        }
        if (trigger.isEmpty()) {
            trigger = nameEn.isEmpty() ? "" : nameEn;
        }
        if (trigger.isEmpty()) {
            throw new IllegalArgumentException("触发词不能为空");
        }

        List<String> appearance = cleanList(draft.appearance());
        List<String> clothing = cleanList(draft.clothing());
        List<String> negative = cleanList(draft.negative());
        LinkedHashSet<String> flat = new LinkedHashSet<>();
        for (String tagToken : parseTags(draft.subject())) {
            flat.add(tagToken);
        }
        flat.addAll(appearance);
        flat.addAll(clothing);

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("id", id);
        root.put("name", name);
        root.put("nameEn", nameEn);
        String work = draft.work().trim();
        if (work.isEmpty()) {
            work = workFromTag(tag);
        }
        if (!work.isBlank()) {
            root.put("work", work);
        }
        if (!draft.workName().isBlank()) {
            root.put("workName", draft.workName().trim());
        }
        root.put("morph", "base");
        if (!trigger.isEmpty()) {
            root.put("trigger", trigger);
        }
        if (!draft.subject().isBlank()) {
            root.put("subject", draft.subject().trim());
        }
        Map<String, Object> byCat = new LinkedHashMap<>();
        byCat.put("appearance", appearance);
        byCat.put("clothing", clothing);
        root.put("tagsByCategory", byCat);
        root.put("tags", new ArrayList<>(flat));
        root.put("negative", negative);
        root.put("source", "local");
        root.put("status", "collected");
        if (!tag.isEmpty()) {
            root.put("collectedFrom", "danbooru");
            root.put("danbooruTag", tag);
        }
        if (!draft.notes().isBlank()) {
            root.put("notes", draft.notes().trim());
        }

        // 先写同目录 .tmp，再一步替换；Windows 不支持原子移动时退化成普通替换（仍不会写一半）。
        String text = pretty(root) + "\n";
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, text, StandardCharsets.UTF_8);
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
        return file;
    }

    /** 扫描 data/cards 里已有的同 ID 文件（兼容手动改名过文件的本地角色）。 */
    private static Path findFileForId(Path cardsDir, String id) {
        if (!Files.isDirectory(cardsDir)) {
            return null;
        }
        try (var stream = Files.list(cardsDir)) {
            for (Path p : stream.filter(p -> p.toString().endsWith(".json")).toList()) {
                try {
                    Map<String, Object> root = Json.asObject(Json.parse(Files.readString(p, StandardCharsets.UTF_8)));
                    if (id.equals(Json.string(root, "id", ""))) {
                        return p;
                    }
                } catch (RuntimeException | IOException ignored) {
                    // 坏文件交给 CharacterRepository 去报告；这里只找可用的同 ID 卡
                }
            }
        } catch (IOException ignored) {
            return null;
        }
        return null;
    }

    /** 规范化 + 去重（保序）标签列表；null 当空列表。 */
    private static List<String> cleanList(List<String> values) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (values != null) {
            for (String value : values) {
                String tag = normalizeTag(value);
                if (!tag.isEmpty()) {
                    out.add(tag);
                }
            }
        }
        return new ArrayList<>(out);
    }

    /** 缩进 2 空格的 JSON（数组保持单行，足够阅读 data/cards 里的文件）。 */
    private static String pretty(Object value) {
        StringBuilder sb = new StringBuilder();
        pretty(value, sb, 0);
        return sb.toString();
    }

    private static void pretty(Object value, StringBuilder sb, int indent) {
        if (value instanceof Map<?, ?> map) {
            sb.append("{\n");
            int i = 0;
            for (Map.Entry<?, ?> e : map.entrySet()) {
                sb.append(" ".repeat(indent + 2)).append(Json.stringify(String.valueOf(e.getKey()))).append(": ");
                pretty(e.getValue(), sb, indent + 2);
                if (++i < map.size()) {
                    sb.append(',');
                }
                sb.append('\n');
            }
            sb.append(" ".repeat(indent)).append('}');
        } else {
            sb.append(Json.stringify(value));
        }
    }
}
