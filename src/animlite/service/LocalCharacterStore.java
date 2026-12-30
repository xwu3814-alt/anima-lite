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
 * ═══ 模块 8 · 新增角色 ═══
 *
 * 【一句话】本地角色的落盘器：把过了检查的 CharacterDraft 写成 data/cards/local_*.json，
 *           ID 由 idFor 生成、同 ID 覆盖需显式允许、临时文件 + 原子替换保证不写一半。
 * 【主流程位置】模块 8 链路的最后一环「写盘」：LocalCollectDialog#saveDraft 在
 *              CharacterTagValidator 检查通过且用户确认后调 save()；写完界面重载
 *              CharacterRepository（模块 3），新卡立刻出现在角色库里。
 *              另外 parseTags / normalizeTag / workFromTag 是全模块共用的标签小工具。
 * 【课程知识点】NIO Files（createDirectories / writeString / move）、ATOMIC_MOVE 原子替换
 *              与不支持时的降级、try-with-resources 关目录流、JSON 手工美化输出。
 * 【建议读法】save()（六步主线，重点看结尾的原子写）→ idFor()（ID 规则）
 *              → findFileForId()（为什么按内容找而不是按文件名找）→ parseTags / normalizeTag。
 *
 * <p>不碰随项目提供的 data/library/characters.json；写入 data/cards/local_*.json，
 * 和历史自定义卡共用同一套 CharacterRepository 加载逻辑。写完后由界面重载仓库即可出现。</p>
 */
public final class LocalCharacterStore {

    private LocalCharacterStore() {
        // 私有构造：纯静态存储器，不允许被 new（工具类惯例）。
    }

    /**
     * 把界面里用逗号 / 换行分隔的标签文本切成去重列表，并统一成小写下划线形式。
     * 调用方：对话框读表单、Validator 拆主体标签、Collector 兼容 LLM 的非数组返回。
     * null 返回空列表；LinkedHashSet 去重且保留输入顺序。
     */
    public static List<String> parseTags(String text) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (text == null) {
            return List.of();
        }
        for (String raw : text.split("[,\\n]")) { // 逗号或换行都算分隔符
            String tag = normalizeTag(raw);
            if (!tag.isEmpty()) {
                out.add(tag);
            }
        }
        return List.copyOf(out);
    }

    /**
     * 标签规范化：trim、小写、空白转下划线（全模块唯一的写法标准，处处引用它）。
     * 例：" Purple  Hair " → purple_hair；null 返回空串。
     */
    public static String normalizeTag(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim().toLowerCase(Locale.ROOT); // Locale.ROOT：避免土耳其语等区域的大小写陷阱
        s = s.replaceAll("\\s+", "_");   // 连续空白折叠成一个下划线
        s = s.replaceAll("_+", "_");     // 连续下划线折叠成一个
        return s.replaceAll("^_+|_+$", ""); // 掐掉首尾下划线
    }

    /**
     * 由草稿计算本地 ID：有 Danbooru 标签时用 local/ + 标签，否则由英文名或显示名派生。
     * 调用方：save() 与对话框的覆盖预检。同一标签永远算出同一 ID——这就是「同 ID 覆盖」的依据。
     */
    public static String idFor(CharacterDraft draft) {
        String tag = normalizeTag(draft.tag());
        if (!tag.isEmpty()) {
            // 标签路径：保留字母数字和 _ ( ) . -，其余字符折叠成下划线（ID 要能安全进文件名/查询）
            return "local/" + tag.replaceAll("[^a-z0-9_().\\-]+", "_");
        }
        // 无标签（纯手动新增）：英文名优先，没有就用显示名转 slug
        String source = draft.nameEn().isBlank() ? draft.name() : draft.nameEn();
        String slug = source == null ? "" : source.trim().toLowerCase(Locale.ROOT)
            .replaceAll("[^a-z0-9]+", "_")
            .replaceAll("^_+|_+$", "");
        if (slug.isEmpty()) {
            // 连名字都派生不出（如纯中文名）：用时间戳的 36 进制兜底，保证 ID 唯一非空
            slug = "character_" + Long.toString(System.currentTimeMillis(), 36);
        }
        return "local/" + slug;
    }

    /** 从 Danbooru 标签取作品 slug：fern_(sousou_no_frieren) → sousou_no_frieren；没有后缀返回空串。 */
    public static String workFromTag(String tag) {
        String t = normalizeTag(tag);
        int at = t.indexOf("_(");
        if (at >= 0 && t.endsWith(")")) {
            return t.substring(at + 2, t.length() - 1); // 跳过 "_(" 两个字符、去掉结尾 ")"
        }
        return "";
    }

    /**
     * 保存一份本地角色草稿（本模块唯一写文件的方法）。
     * 调用方：LocalCollectDialog#saveDraft——必须已过 CharacterTagValidator 且用户确认。
     *
     * 步骤：① 校验显示名 → ② 算 local ID 并找同 ID 的旧文件 → ③ 未允许覆盖则报错 →
     * ④ 补默认值（英文名 / 触发词 / 作品）→ ⑤ 组装与 CharacterRepository 兼容的 JSON →
     * ⑥ 写 .tmp 后原子替换。JSON 的 source 固定为 "local"。
     *
     * @param projectRoot 项目根目录（写到其下 data/cards/）
     * @param draft       待保存草稿（应为检查后的规范化版本）
     * @param overwrite   true 时覆盖已有的同 ID 本地卡；false 时若已存在则抛 IOException
     * @return 写入的角色卡 JSON 文件
     * @throws IllegalArgumentException 草稿为空 / 显示名为空 / 触发词补不出来
     * @throws IOException              同 ID 已存在且未允许覆盖，或磁盘写入失败
     */
    public static Path save(Path projectRoot, CharacterDraft draft, boolean overwrite) throws IOException {
        // ── ① 前置校验：草稿和显示名不能为空 ──
        if (draft == null) {
            throw new IllegalArgumentException("角色草稿不能为空");
        }
        String name = draft.name().trim();
        if (name.isEmpty()) {
            throw new IllegalArgumentException("显示名称不能为空");
        }
        // ── ② 算 ID、确保目录存在、找同 ID 旧文件 ──
        String id = idFor(draft);
        Path cardsDir = projectRoot.resolve("data").resolve("cards");
        Files.createDirectories(cardsDir); // 已存在则静默成功

        Path file = findFileForId(cardsDir, id);
        if (file == null) {
            // 没有旧文件：按 ID 派生新文件名 local_<slug>.json（只留字母数字，文件名更安全）
            String slug = id.substring("local/".length()).toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "_")
                .replaceAll("^_+|_+$", "");
            if (slug.isEmpty()) {
                slug = "character";
            }
            file = cardsDir.resolve("local_" + slug + ".json");
        }
        // ── ③ 覆盖闸门：同 ID 已存在且未允许覆盖 → 中文报错，绝不静默覆盖 ──
        if (Files.exists(file) && !overwrite) {
            throw new IOException("本地角色已存在（" + id + "）。请确认覆盖，或修改角色标签后再采集。");
        }

        // ── ④ 补默认值：英文名缺省用显示名，触发词缺省用英文名；触发词最终不能为空 ──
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

        // ── ⑤ 组装 JSON（LinkedHashMap 保序，字段顺序稳定便于人工核对/diff）──
        // 标签再清洗一遍（防绕过 Validator 直接调 save 的路径），flat 是主体+外观+服装的合并平铺列表。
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
        // 作品 slug 缺省从标签括号里推；空字段不写入 JSON（保持文件干净）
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
        root.put("morph", "base"); // 本地新卡都是基础形态（模块 3 的形态字段）
        if (!trigger.isEmpty()) {
            root.put("trigger", trigger);
        }
        if (!draft.subject().isBlank()) {
            root.put("subject", draft.subject().trim());
        }
        // tagsByCategory 供界面分组展示；tags 平铺列表供 CharacterRepository 拼提示词——两份都要
        Map<String, Object> byCat = new LinkedHashMap<>();
        byCat.put("appearance", appearance);
        byCat.put("clothing", clothing);
        root.put("tagsByCategory", byCat);
        root.put("tags", new ArrayList<>(flat));
        root.put("negative", negative);
        root.put("source", "local");      // 来源标记：仓库据此把它算进「本地/自定义」而非快照
        root.put("status", "collected");
        if (!tag.isEmpty()) {
            // 有 Danbooru 标签才记录采集出处，方便日后回站核对
            root.put("collectedFrom", "danbooru");
            root.put("danbooruTag", tag);
        }
        if (!draft.notes().isBlank()) {
            root.put("notes", draft.notes().trim());
        }

        // ── ⑥ 原子写：先写同目录 .tmp，再一步替换；Windows 不支持原子移动时退化成普通替换（仍不会写一半）──
        // 关键点：tmp 与目标同目录（同一文件系统才能 move）；崩溃最多留下 .tmp，正式文件要么是旧的要么是完整新的。
        String text = pretty(root) + "\n";
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, text, StandardCharsets.UTF_8);
        try {
            // ATOMIC_MOVE + REPLACE_EXISTING：替换这一步不可分割，读者永远看不到半截 JSON
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            // 某些文件系统不支持原子移动：降级普通替换。内容已完整写在 tmp，依旧不会出现半截文件。
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
        return file;
    }

    /**
     * 扫描 data/cards 里已有的同 ID 文件（兼容手动改名过文件的本地角色）。
     * 为什么按内容找而不按文件名找：文件名只是派生产物，用户可能改过名；ID 写在 JSON 里才是权威。
     * 只被 save 调用；坏文件跳过（交给 CharacterRepository 去报告），目录不存在返回 null。
     */
    private static Path findFileForId(Path cardsDir, String id) {
        if (!Files.isDirectory(cardsDir)) {
            return null;
        }
        // try-with-resources：Files.list 的目录流必须关闭，否则泄漏句柄
        try (var stream = Files.list(cardsDir)) {
            for (Path p : stream.filter(p -> p.toString().endsWith(".json")).toList()) {
                try {
                    Map<String, Object> root = Json.asObject(Json.parse(Files.readString(p, StandardCharsets.UTF_8)));
                    if (id.equals(Json.string(root, "id", ""))) {
                        return p; // 找到同 ID：save 会复用这个文件名（覆盖旧卡而不是另开新文件）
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

    /** 规范化 + 去重（保序）标签列表；null 当空列表。只被 save 调用（落盘前最后一道清洗）。 */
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

    /** 缩进 2 空格的 JSON（数组保持单行，足够阅读 data/cards 里的文件）。入口：save 序列化根对象。 */
    private static String pretty(Object value) {
        StringBuilder sb = new StringBuilder();
        pretty(value, sb, 0);
        return sb.toString();
    }

    /**
     * 递归美化：Map 展开成多行缩进对象；其余类型（数组/字符串/数字）直接 Json.stringify 单行输出。
     * 手写而不用现成库：课程项目自带 Json 工具只有紧凑输出，这里补一个够读的最小实现。
     */
    private static void pretty(Object value, StringBuilder sb, int indent) {
        if (value instanceof Map<?, ?> map) {
            sb.append("{\n");
            int i = 0;
            for (Map.Entry<?, ?> e : map.entrySet()) {
                // 键也要走 Json.stringify 转义；值递归处理（嵌套 Map 继续展开）
                sb.append(" ".repeat(indent + 2)).append(Json.stringify(String.valueOf(e.getKey()))).append(": ");
                pretty(e.getValue(), sb, indent + 2);
                if (++i < map.size()) {
                    sb.append(','); // 除最后一项外都补逗号
                }
                sb.append('\n');
            }
            sb.append(" ".repeat(indent)).append('}');
        } else {
            sb.append(Json.stringify(value)); // 数组/标量：单行紧凑形式
        }
    }
}