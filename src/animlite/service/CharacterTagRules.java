package animlite.service;

import java.util.Set;
import java.util.regex.Pattern;

/**
 * ═══ 模块 8 · 新增角色 ═══
 *
 * 【一句话】角色标签的公共规则库：词形格式、禁用词表、人数/画质词表、外观/服装的词形判断，
 *           全部静态方法，无状态。
 * 【主流程位置】被本模块三方共用：LocalCharacterCollector（自动采集的过滤与归类）、
 *              CharacterTagValidator（保存前检查）、LocalCharacterStore 间接经 normalizeTag
 *              配合使用——「自动与手动同一标准」的标准就定义在这里。
 * 【课程知识点】正则 Pattern 预编译、Set.of 不可变集合、静态工具类（私有构造防实例化）、
 *              词形启发式判断（字符串包含匹配的取舍）。
 * 【建议读法】isWellFormed()（词形白名单）→ isDisallowed()（禁用词表）
 *              → looksLikeClothing() / looksLikeAppearance()（归类启发式，注意先服装后外观的调用约定）。
 *
 * <p>角色标签的公共规则：自动采集、手动新增、保存前检查都用同一套。</p>
 *
 * <p>- 标签格式：小写英文 / 数字开头，只允许小写字母、数字、_、-、:、()、'、.；
 * - 词表校验统一走 SafetyGuard + 采集排除词；
 * - 外观 / 服装的词形判断也放在这里，避免自动整理和手动新增各用一套标准。</p>
 */
public final class CharacterTagRules {

    private CharacterTagRules() {
        // 私有构造：纯静态规则库，不允许被 new（工具类惯例）。
    }

    // 词形白名单正则：首字符必须是小写字母/数字，后续允许 _ - : ( ) ' . ——
    // 覆盖 Danbooru 标签的全部合法字符（如 fern_(sousou_no_frieren)、re:zero、artist's_name）。
    // Pattern 预编译成常量：matches 会被高频调用，避免每次重新编译。
    private static final Pattern TAG_PATTERN = Pattern.compile("[a-z0-9][a-z0-9_\\-:()'.]*");

    /** 高频但属于人数 / 画质 / 来源元数据的标签，不进入外观与服装。 */
    // 这些词在帖子里出现率极高，但描述的是「画面里有几个人/图多清晰/水印文字」，
    // 不是角色本身的属性——采集统计和保存检查都要把它们剔掉。
    private static final Set<String> SUBJECT_WORDS = Set.of(
        "1girl", "1boy", "1other", "solo", "solo_focus", "multiple_girls", "multiple_boys",
        "2girls", "2boys", "3girls", "3boys", "absurdres", "highres", "commentary",
        "english_text", "artist_name", "twitter_username", "web_address", "watermark",
        "username", "text", "speech_bubble");

    /** 采集时直接排除的通用标签（自动整理和手动新增共用）。 */
    // 课程作品的入库标准：成人/裸露/性暗示及身体部位词一律不进角色卡。
    // 与 SafetyGuard 黑名单是并集关系（见 isDisallowed），两处都拦。
    private static final Set<String> EXCLUDED_GENERAL = Set.of(
        "nude", "naked", "topless", "bottomless", "nipples", "nipple", "areola", "areolae",
        "pussy", "penis", "testicles", "sex", "cum", "underwear", "panties", "bra", "bikini",
        "swimsuit", "lingerie", "cleavage", "large_breasts", "huge_breasts", "medium_breasts",
        "small_breasts", "breasts", "ass", "navel", "thighs", "bare_shoulders", "bare_legs");

    /**
     * 标签词形是否合法（须已规范化为小写下划线形式）。
     * 调用方：Collector 的候选解析/collect 入口、Validator 的 canonical。
     * null 返回 false；整串必须完全匹配白名单正则（matches 而非 find）。
     */
    public static boolean isWellFormed(String tag) {
        return tag != null && TAG_PATTERN.matcher(tag).matches();
    }

    /** 已按 LocalCharacterStore.normalizeTag 规范化后的标签是否不允许进入角色卡。 */
    // 两道闸取或：SafetyGuard 全局黑名单（出图安全共用）+ 本模块采集排除词。
    public static boolean isDisallowed(String normalizedTag) {
        return SafetyGuard.check(normalizedTag).isBlocked() || EXCLUDED_GENERAL.contains(normalizedTag);
    }

    /** 是否是人数 / 画质 / 元数据词（这类词不进外观与服装，但主体标签字段可以显式写 1girl 等）。 */
    public static boolean isSubjectWord(String tag) {
        return SUBJECT_WORDS.contains(tag);
    }

    /**
     * 词形启发式：这个标签「看起来像服装/配饰」吗？
     * 调用方：Collector#heuristic（规则归类）、Validator#assign（归类检查）。
     * 只是启发式不是权威——本地词库分类优先于它（见 Validator#assign）。
     */
    public static boolean looksLikeClothing(String tag) {
        // 特例先行：hair_ 开头的词默认像外观（头发），但 hair_ribbon/hairpin 等是发饰，归服装。
        if (tag.startsWith("hair_") && (tag.contains("ornament") || tag.contains("pin")
            || tag.contains("clip") || tag.contains("band") || tag.contains("bow")
            || tag.contains("ribbon") || tag.contains("flower") || tag.contains("tie")
            || tag.contains("bun"))) {
            return true;
        }
        // 服装/配饰关键词表：命中任意一个即算。contains 是宽松匹配（连子串都算），
        // 宁可多判给服装再由 Validator 复核，也不漏掉常见服饰词。
        for (String w : new String[]{"dress", "shirt", "skirt", "shorts", "pants", "trousers",
            "sleeve", "collar", "jacket", "coat", "uniform", "boots", "shoes", "socks",
            "stockings", "pantyhose", "thighhighs", "hat", "cap", "ribbon", "gloves", "cape",
            "cloak", "apron", "necktie", "scarf", "glasses", "choker", "belt", "armor",
            "swimsuit", "bikini", "underwear", "panties", "lingerie", "robe", "cardigan",
            "sweater", "hoodie", "blouse", "vest", "gown", "outfit", "clothes", "jewelry",
            "earrings", "bracelet", "necklace", "hair_ornament", "hairpin", "hairclip",
            "hairband", "headband", "headphones", "goggles", "mask", "bandages", "eyepatch",
            "kimono", "yukata", "hakama", "bodysuit", "leotard", "tunic", "veil", "suspenders",
            "brooch", "pendant", "piercing", "sandals", "heels", "loafers", "sneakers", "tabi",
            "capelet", "frills", "frilled", "lace", "trim", "zipper", "buttons", "pocket",
            "pockets", "corset", "obi", "sash", "accessory", "accessories"}) {
            // 前三个条件（全等/_w/w_）已被最后的 contains(w) 覆盖：保留是为了可读性，语义等价
            if (tag.equals(w) || tag.contains("_" + w) || tag.contains(w + "_") || tag.contains(w)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 词形启发式：这个标签「看起来像固有外观」吗（发色/发型/瞳色/耳角尾翼等）？
     * 调用方同上。注意调用约定：先判 looksLikeClothing 再判本方法，
     * 两边都像的词（如 hair_ribbon）按服装处理。
     */
    public static boolean looksLikeAppearance(String tag) {
        // 外观关键词表：同样是宽松 contains 匹配（purple_hair 含 hair 即命中）
        for (String w : new String[]{"hair", "bangs", "sidelocks", "ahoge", "twintails",
            "ponytail", "braid", "hime_cut", "bob_cut", "pupils", "eyes", "eyelash",
            "eyebrow", "eyeshadow", "ears", "skin", "tail", "wings", "horns", "fangs",
            "claws", "nails", "freckles", "heterochromia", "elf", "beard", "stubble",
            "mustache", "goatee", "sideburns"}) {
            if (tag.equals(w) || tag.contains(w)) {
                return true;
            }
        }
        return false;
    }
}