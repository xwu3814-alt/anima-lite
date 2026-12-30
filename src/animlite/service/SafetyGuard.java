package animlite.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * ═══ 模块 4 · 提示词编排与安全 ═══
 *
 * 【一句话】统一文本校验器：用内置词表检查一段提示词是否命中禁用词，返回命中列表与中文原因。
 * 【主流程位置】出图前的统一闸门：模块5 TaskQueue#submit、模块6 ComfyUIBackend#compileRequest
 *              都调 checkAll(...) 做双保险；命中就不排队/不提交。
 * 【课程知识点】Set.of 不可变集合、LinkedHashSet 保序去重、正则 split 拆词、Locale.ROOT 大小写、
 *              静态内部类（Result）、防御式空值处理。
 * 【建议读法】check()（核心：拆词→匹配→返回 Result）→ checkAll()（多段合并）→ Result（结果对象）→ isSafe。
 *
 * <p>统一文本校验器：提供 check / checkAll 入口，供润色、词库和提交前流程调用。
 *
 * 英文按 token 匹配（下划线、连字符当分隔符），中文按子串匹配；词表内置。</p>
 */
public final class SafetyGuard {

    private SafetyGuard() {
        // 私有构造：纯静态工具类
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
        // 空文本直接放行，省去后续处理
        if (text == null || text.isBlank()) {
            return Result.safe();
        }
        LinkedHashSet<String> hits = new LinkedHashSet<>(); // 命中词集合：去重 + 保序

        // ── 英文匹配：下划线、连字符、标点都当作分隔符 ──
        // 先转小写（Locale.ROOT 避免土耳其 I 等区域差异），把 _ 和 - 换成空格，
        // 再按「非字母数字」切词；这样 snake_case / kebab-case / 标点分隔都能命中。
        String normalized = text.toLowerCase(Locale.ROOT).replace('_', ' ').replace('-', ' ');
        String[] rawTokens = normalized.split("[^a-z0-9]+");
        List<String> tokens = new ArrayList<>();
        for (String token : rawTokens) {
            if (!token.isEmpty()) {
                tokens.add(token); // 跳过空串（连续分隔符产生的）
            }
        }
        for (String token : tokens) {
            if (BLOCK_WORDS.contains(token)) {
                hits.add(token);
            } else if (token.length() > 3 && token.endsWith("s")
                    && BLOCK_WORDS.contains(token.substring(0, token.length() - 1))) {
                // 简单复数：breasts（表中已有）之外的写法也能兜住（去掉末尾 s 再查一次）
                hits.add(token);
            }
        }
        // 短语匹配：把整串词用空格拼起来并首尾加空格，按「空格+短语+空格」查，避免子串误伤
        String padded = " " + String.join(" ", tokens) + " ";
        for (String phrase : BLOCK_PHRASES) {
            if (padded.contains(" " + phrase + " ")) {
                hits.add(phrase);
            }
        }

        // ── 中文匹配：子串匹配（词表里的中文词，出现即命中）──
        for (String zh : BLOCK_ZH) {
            if (text.contains(zh)) {
                hits.add(zh);
            }
        }

        if (hits.isEmpty()) {
            return Result.safe();
        }
        return Result.blocked(List.copyOf(hits)); // 把命中列表冻结后交给 Result
    }

    /** 便捷判断：是否安全（等价于 check(text).isSafe()）。 */
    public static boolean isSafe(String text) {
        return check(text).isSafe();
    }

    /** 多个文本段合并检查（例如 positive + negative + 用户创作词）：拼成一段再 check。 */
    public static Result checkAll(String... texts) {
        if (texts == null || texts.length == 0) {
            return Result.safe();
        }
        StringBuilder joined = new StringBuilder();
        for (String text : texts) {
            if (text != null) {
                joined.append(text).append('\n'); // 用换行分隔，避免两段拼在一起误造新词
            }
        }
        return check(joined.toString());
    }

    /** 检查结果：是否命中、命中词与中文原因。不可变结果对象。 */
    public static final class Result {
        private final boolean safe;
        private final List<String> hits;
        private final String message;

        private Result(boolean safe, List<String> hits, String message) {
            this.safe = safe;
            this.hits = List.copyOf(hits); // 防御式拷贝，外部改原 list 不影响
            this.message = message == null ? "" : message;
        }

        /** 正常结果：安全、无命中、无消息。 */
        static Result safe() {
            return new Result(true, List.of(), "");
        }

        /** 被拦结果：附中文原因（列出命中词）。 */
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

        /** toString：安全显示 OK，否则显示原因——日志/界面直接用。 */
        @Override
        public String toString() {
            return safe ? "OK" : message;
        }
    }
}