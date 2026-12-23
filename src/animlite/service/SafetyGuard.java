package animlite.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 统一文本校验器：提供 check / checkAll 入口，供润色、词库和提交前流程调用。
 *
 * 英文按 token 匹配（下划线、连字符当分隔符），中文按子串匹配；词表内置。
 */
public final class SafetyGuard {

    private SafetyGuard() {
    }

    /** 英文词表：按 token 命中。 */
    private static final Set<String> BLOCK_WORDS = Set.of(
        "nude", "naked", "topless", "bottomless", "nipple", "nipples", "areola", "areolae",
        "pussy", "penis", "testicle", "testicles", "sex", "sexual", "sexually", "intercourse",
        "vaginal", "fellatio", "handjob", "paizuri", "masturbation", "masturbate",
        "orgasm", "squirt", "cum", "semen", "ejaculation", "ejaculate",
        "bondage", "bdsm", "ahegao", "rape", "dildo", "vibrator", "tentacle", "tentacles",
        "pubic", "clitoris", "labia", "crotch", "upskirt",
        "nsfw", "explicit", "cumdump",
        "prostitute", "brothel", "orgy", "threesome", "bukkake", "deepthroat", "creampie",
        "pantyshot", "exhibitionism",
        "erotic", "porn", "pornography", "hentai", "r18", "r18g",
        "loli", "lolicon", "shota", "futanari", "futa"
    );

    /** 短语词表（拆词后再拼回空格比对）。 */
    private static final List<String> BLOCK_PHRASES = List.of();

    /** 中文词表：按子串匹配。 */
    private static final List<String> BLOCK_ZH = List.of(
        "裸体", "裸露", "裸照", "露点", "走光", "色情", "情色", "做爱", "性交", "性行为",
        "口交", "肛交", "自慰", "手淫", "射精", "精液", "淫荡", "淫乱", "淫秽",
        "乳头", "阴部", "阴道", "阴茎", "睾丸", "强奸", "轮奸", "性虐",
        "恋童", "幼女", "萝莉", "成人内容", "黄色网站"
    );

    /**
     * 检查一段文本。
     *
     * @param text 任意文本（null / 空串直接返回未命中）
     * @return 检查结果；永远不为 null
     */
    public static Result check(String text) {
        if (text == null || text.isBlank()) {
            return Result.safe();
        }
        LinkedHashSet<String> hits = new LinkedHashSet<>();

        // 英文：下划线、连字符、标点都当作分隔符
        String normalized = text.toLowerCase(Locale.ROOT).replace('_', ' ').replace('-', ' ');
        String[] rawTokens = normalized.split("[^a-z0-9]+");
        List<String> tokens = new ArrayList<>();
        for (String token : rawTokens) {
            if (!token.isEmpty()) {
                tokens.add(token);
            }
        }
        for (String token : tokens) {
            if (BLOCK_WORDS.contains(token)) {
                hits.add(token);
            } else if (token.length() > 3 && token.endsWith("s")
                    && BLOCK_WORDS.contains(token.substring(0, token.length() - 1))) {
                // 简单复数：breasts（表中已有）之外的写法也能兜住
                hits.add(token);
            }
        }
        String padded = " " + String.join(" ", tokens) + " ";
        for (String phrase : BLOCK_PHRASES) {
            if (padded.contains(" " + phrase + " ")) {
                hits.add(phrase);
            }
        }

        // 中文：子串匹配
        for (String zh : BLOCK_ZH) {
            if (text.contains(zh)) {
                hits.add(zh);
            }
        }

        if (hits.isEmpty()) {
            return Result.safe();
        }
        return Result.blocked(List.copyOf(hits));
    }

    /** 便捷判断。 */
    public static boolean isSafe(String text) {
        return check(text).isSafe();
    }

    /** 多个文本段合并检查（例如 positive + negative + 用户创作词）。 */
    public static Result checkAll(String... texts) {
        if (texts == null || texts.length == 0) {
            return Result.safe();
        }
        StringBuilder joined = new StringBuilder();
        for (String text : texts) {
            if (text != null) {
                joined.append(text).append('\n');
            }
        }
        return check(joined.toString());
    }

    /** 检查结果：是否命中、命中词与中文原因。 */
    public static final class Result {
        private final boolean safe;
        private final List<String> hits;
        private final String message;

        private Result(boolean safe, List<String> hits, String message) {
            this.safe = safe;
            this.hits = List.copyOf(hits);
            this.message = message == null ? "" : message;
        }

        static Result safe() {
            return new Result(true, List.of(), "");
        }

        static Result blocked(List<String> hits) {
            return new Result(false, hits,
                "命中不可用的词：" + String.join(", ", hits) + "（请调整后重试）");
        }

        public boolean isSafe() {
            return safe;
        }

        public boolean isBlocked() {
            return !safe;
        }

        public List<String> getHits() {
            return hits;
        }

        public String getMessage() {
            return message;
        }

        @Override
        public String toString() {
            return safe ? "OK" : message;
        }
    }
}
