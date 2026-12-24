package animlite.service;

import java.util.Set;
import java.util.regex.Pattern;

/**
 * 角色标签的公共规则：自动采集、手动新增、保存前检查都用同一套。
 *
 * - 标签格式：小写英文 / 数字开头，只允许小写字母、数字、_、-、:、()、'、.；
 * - 词表校验统一走 SafetyGuard + 采集排除词；
 * - 外观 / 服装的词形判断也放在这里，避免自动整理和手动新增各用一套标准。
 */
public final class CharacterTagRules {

    private CharacterTagRules() {
    }

    private static final Pattern TAG_PATTERN = Pattern.compile("[a-z0-9][a-z0-9_\\-:()'.]*");

    /** 高频但属于人数 / 画质 / 来源元数据的标签，不进入外观与服装。 */
    private static final Set<String> SUBJECT_WORDS = Set.of(
        "1girl", "1boy", "1other", "solo", "solo_focus", "multiple_girls", "multiple_boys",
        "2girls", "2boys", "3girls", "3boys", "absurdres", "highres", "commentary",
        "english_text", "artist_name", "twitter_username", "web_address", "watermark",
        "username", "text", "speech_bubble");

    /** 采集时直接排除的通用标签（自动整理和手动新增共用）。 */
    private static final Set<String> EXCLUDED_GENERAL = Set.of(
        "nude", "naked", "topless", "bottomless", "nipples", "nipple", "areola", "areolae",
        "pussy", "penis", "testicles", "sex", "cum", "underwear", "panties", "bra", "bikini",
        "swimsuit", "lingerie", "cleavage", "large_breasts", "huge_breasts", "medium_breasts",
        "small_breasts", "breasts", "ass", "navel", "thighs", "bare_shoulders", "bare_legs");

    public static boolean isWellFormed(String tag) {
        return tag != null && TAG_PATTERN.matcher(tag).matches();
    }

    /** 已按 LocalCharacterStore.normalizeTag 规范化后的标签是否不允许进入角色卡。 */
    public static boolean isDisallowed(String normalizedTag) {
        return SafetyGuard.check(normalizedTag).isBlocked() || EXCLUDED_GENERAL.contains(normalizedTag);
    }

    public static boolean isSubjectWord(String tag) {
        return SUBJECT_WORDS.contains(tag);
    }

    public static boolean looksLikeClothing(String tag) {
        if (tag.startsWith("hair_") && (tag.contains("ornament") || tag.contains("pin")
            || tag.contains("clip") || tag.contains("band") || tag.contains("bow")
            || tag.contains("ribbon") || tag.contains("flower") || tag.contains("tie")
            || tag.contains("bun"))) {
            return true;
        }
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
            if (tag.equals(w) || tag.contains("_" + w) || tag.contains(w + "_") || tag.contains(w)) {
                return true;
            }
        }
        return false;
    }

    public static boolean looksLikeAppearance(String tag) {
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
