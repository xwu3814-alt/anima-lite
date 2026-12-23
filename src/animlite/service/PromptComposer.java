package animlite.service;

import animlite.model.CharacterCard;
import animlite.model.GenParams;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 提示词编排（2026-12-24 调整）：
 *   角色身份块（trigger + 标签，来自 refcard） → 用户创作词
 *
 * 场景 / 光照 / 构图 / 动作 / 表情 不设预设、不做机械拼装：它们属于创作层，和角色、服装、镜头
 * 互相牵制。用户在“创作词”写草稿，经 LLM 润色后采用，或直接输入标签。
 * 身份块只从 refcard 取，不能被创作词改写。
 *
 * 与旧版相同：不再写死质量前缀；所有片段按逗号拆成标签进入 LinkedHashSet 去重并保持顺序。
 */
public class PromptComposer {

    private static final String BASE_NEGATIVE = "lowres, worst quality, blurry, watermark, signature";

    public PromptBundle compose(CharacterCard card, GenParams params) {
        return compose(card, params, List.of(), List.of());
    }

    /**
     * @param extraTags 用户从“创作词”里追加的标签（可为空）；不改角色身份字段
     */
    public PromptBundle compose(CharacterCard card, GenParams params, List<String> extraTags) {
        return compose(card, params, extraTags, List.of());
    }

    /**
     * @param extraTags         正面创作词（动作/表情/构图/光照/场景等）
     * @param extraNegativeTags 负面补充词（提示词库「加入负面」等）
     */
    public PromptBundle compose(CharacterCard card, GenParams params,
                                List<String> extraTags, List<String> extraNegativeTags) {
        if (card == null) {
            throw new IllegalArgumentException("角色卡不能为空");
        }
        if (params == null) {
            throw new IllegalArgumentException("生成参数不能为空");
        }
        params.validate();

        Set<String> positive = new LinkedHashSet<>();
        int duplicates = addCsv(positive, card.toPromptBlock());
        if (extraTags != null) {
            for (String extra : extraTags) {
                duplicates += addCsv(positive, extra);
            }
        }

        Set<String> negative = new LinkedHashSet<>();
        for (String tag : BASE_NEGATIVE.split(",")) {
            negative.add(tag.trim());
        }
        for (String tag : card.getNegativeTags()) {
            negative.add(tag.trim());
        }
        if (extraNegativeTags != null) {
            for (String extra : extraNegativeTags) {
                if (extra == null) {
                    continue;
                }
                for (String tag : extra.split(",")) {
                    String trimmed = tag.trim();
                    if (!trimmed.isEmpty()) {
                        negative.add(trimmed);
                    }
                }
            }
        }

        List<String> warnings = new ArrayList<>();
        if (duplicates > 0) {
            warnings.add("已去重 " + duplicates + " 个重复标签");
        }
        if (card.getTrigger().isBlank() && "anima".equalsIgnoreCase(card.getSource())) {
            warnings.add("角色卡缺少 trigger（请检查角色库快照导出）");
        }
        if (positive.isEmpty()) {
            warnings.add("提示词为空（角色卡没有可用标签）");
        }

        return new PromptBundle(
            String.join(", ", positive),
            String.join(", ", negative),
            params,
            card.getLoras(),
            warnings);
    }

    /** 把一段逗号分隔文本拆成标签加入集合；返回被去重掉的个数。 */
    private static int addCsv(Set<String> target, String csv) {
        if (csv == null || csv.isBlank()) {
            return 0;
        }
        int dup = 0;
        for (String part : csv.split(",")) {
            String tag = part.trim();
            if (tag.isEmpty()) {
                continue;
            }
            if (!target.add(tag)) {
                dup++;
            }
        }
        return dup;
    }
}
