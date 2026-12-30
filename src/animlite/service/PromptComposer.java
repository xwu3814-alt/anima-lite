package animlite.service;

import animlite.model.CharacterCard;
import animlite.model.GenParams;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * ═══ 模块 4 · 提示词编排与安全 ═══
 *
 * 【一句话】把「角色身份块 + 用户创作词」拼成一份可提交的提示词包 PromptBundle：
 *           身份在前、创作在后，逗号拆标签、去重、保序，并给出告警。
 * 【主流程位置】上游：MainFrame#updatePreview / submitTask、ConsoleMenu、Main#runSelftest
 *              拿着角色卡（模块 3）和参数来调 compose()；
 *              下游：PromptBundle 交给 TaskQueue#submit（模块 5）排队出图。
 * 【课程知识点】集合框架 LinkedHashSet（去重 + 保序二合一）、方法重载、防御式校验、字符串处理。
 * 【建议读法】先看四个参数的 compose()（真正干活的），再看两个重载（便捷入口），
 *              最后看 addCsv()（拆标签的小工具）。
 *
 * <p>模块小引：出图提示词分两层——「角色身份块」是不可改的（trigger + 分类标签，只从
 * 角色卡来），「创作词」是用户自由写的（动作/表情/光照/场景）。本模块把两层拼在一起，
 * 但绝不混写：创作词只能追加，不能改写角色字段。输入是 CharacterCard + GenParams +
 * 可选的创作词/负面补充词，输出是 PromptBundle（正面串、负面串、参数、LoRA、告警）。</p>
 *
 * <p>提示词编排（2026-12-24 调整）：
 *   角色身份块（trigger + 标签，来自 refcard） → 用户创作词
 *
 * 场景 / 光照 / 构图 / 动作 / 表情 不设预设、不做机械拼装：它们属于创作层，和角色、服装、镜头
 * 互相牵制。用户在“创作词”写草稿，经 LLM 润色后采用，或直接输入标签。
 * 身份块只从 refcard 取，不能被创作词改写。
 *
 * 与旧版相同：不再写死质量前缀；所有片段按逗号拆成标签进入 LinkedHashSet 去重并保持顺序。</p>
 */
public class PromptComposer {

    // 基础负面词：无论哪个角色都垫底的「不要画什么」（低分辨率/水印/签名等）。
    // 角色卡自己的负面词、用户从词库加的负面词会追加在它后面。
    private static final String BASE_NEGATIVE = "lowres, worst quality, blurry, watermark, signature";

    /**
     * 便捷重载①：不带任何创作词，只用角色身份块出图（自检/快速预览用）。
     * 实际转调四参数版本，extraTags / extraNegativeTags 都给空列表。
     */
    public PromptBundle compose(CharacterCard card, GenParams params) {
        return compose(card, params, List.of(), List.of());
    }

    /**
     * 便捷重载②：只带正面创作词，不带负面补充词。
     * @param extraTags 用户从“创作词”里追加的标签（可为空）；不改角色身份字段
     */
    public PromptBundle compose(CharacterCard card, GenParams params, List<String> extraTags) {
        return compose(card, params, extraTags, List.of());
    }

    /**
     * 真正干活的编排方法：身份块 + 创作词 → 去重保序 → 打包。
     * 调用方：MainFrame#updatePreview（刷新预览，不提交）、MainFrame#submitTask（提交）、
     * ConsoleMenu、Main#runSelftest，以及上面两个便捷重载。
     *
     * @param card              角色卡（身份块的唯一来源，不能为 null）
     * @param params            生成参数（宽高/步数/CFG/seed，内部会 validate）
     * @param extraTags         正面创作词（动作/表情/构图/光照/场景等）
     * @param extraNegativeTags 负面补充词（提示词库「加入负面」等）
     * @return PromptBundle：拼好的正/负面串 + 参数 + LoRA + 告警列表
     * @throws IllegalArgumentException 角色卡或参数为 null、或参数不合法时
     */
    public PromptBundle compose(CharacterCard card, GenParams params,
                                List<String> extraTags, List<String> extraNegativeTags) {
        // ── 第 1 步：防御式校验 ──
        // 空卡/空参数直接抛中文异常，把错误挡在编排之前，而不是等提交后才炸。
        if (card == null) {
            throw new IllegalArgumentException("角色卡不能为空");
        }
        if (params == null) {
            throw new IllegalArgumentException("生成参数不能为空");
        }
        params.validate(); // 参数自检：宽高/步数范围等（见 GenParams#validate，模块 3）

        // ── 第 2 步：拼正面提示词 ──
        // LinkedHashSet = 去重 + 保持插入顺序：身份块先进（排前面），创作词后进（排后面），
        // 重复标签自动丢弃但顺序不乱。addCsv 返回被去重掉的个数，累计起来最后报给用户。
        Set<String> positive = new LinkedHashSet<>();
        int duplicates = addCsv(positive, card.toPromptBlock()); // 身份块：trigger + 分类标签（模块 3 CharacterCard）
        if (extraTags != null) {
            for (String extra : extraTags) {
                duplicates += addCsv(positive, extra); // 创作词逐条追加；与身份块重复的会被去重
            }
        }

        // ── 第 3 步：拼负面提示词 ──
        // 顺序：基础负面词 → 角色卡自带负面词 → 用户负面补充词。同样用 LinkedHashSet 去重保序。
        Set<String> negative = new LinkedHashSet<>();
        for (String tag : BASE_NEGATIVE.split(",")) {
            negative.add(tag.trim()); // 拆逗号 + 去首尾空格，避免「 lowres」这种带空格的脏标签
        }
        for (String tag : card.getNegativeTags()) {
            negative.add(tag.trim());
        }
        if (extraNegativeTags != null) {
            for (String extra : extraNegativeTags) {
                if (extra == null) {
                    continue; // 列表里可能混进 null（界面没填），跳过不炸
                }
                for (String tag : extra.split(",")) {
                    String trimmed = tag.trim();
                    if (!trimmed.isEmpty()) { // 空串不进集合，免得拼出「,,」
                        negative.add(trimmed);
                    }
                }
            }
        }

        // ── 第 4 步：收集告警（不阻断，只提示）──
        List<String> warnings = new ArrayList<>();
        if (duplicates > 0) {
            warnings.add("已去重 " + duplicates + " 个重复标签"); // 告诉用户「你写的词和身份块撞了，已合并」
        }
        if (card.getTrigger().isBlank() && "anima".equalsIgnoreCase(card.getSource())) {
            warnings.add("角色卡缺少 trigger（请检查角色库快照导出）"); // anima 来源的卡必须有触发词
        }
        if (positive.isEmpty()) {
            warnings.add("提示词为空（角色卡没有可用标签）"); // 极端情况：卡是空的，提前预警
        }

        // ── 第 5 步：打包返回 ──
        // 把集合拼回逗号串；参数和 LoRA 原样带上（LoRA 来自角色卡，编排不改它）。
        return new PromptBundle(
            String.join(", ", positive),
            String.join(", ", negative),
            params,
            card.getLoras(),
            warnings);
    }

    /**
     * 把一段逗号分隔文本拆成标签加入集合；返回被去重掉的个数。
     * 「去重」靠 Set.add 的返回值：add 返回 false 说明已存在，即一个重复。
     * 例："a, b, a" → 加入 a、b，第二个 a 被去重，返回 1。
     */
    private static int addCsv(Set<String> target, String csv) {
        if (csv == null || csv.isBlank()) {
            return 0; // 空文本没什么可拆的
        }
        int dup = 0;
        for (String part : csv.split(",")) {
            String tag = part.trim();
            if (tag.isEmpty()) {
                continue; // 跳过空段（连续逗号 / 首尾逗号产生的空串）
            }
            if (!target.add(tag)) { // add 返回 false = 集合里已有 = 重复
                dup++;
            }
        }
        return dup;
    }
}