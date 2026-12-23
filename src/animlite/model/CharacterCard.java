package animlite.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 角色卡（refcard 的数据源）：作品 / 角色名 / 形态 + 正向标签 + 负向标签 + 默认参数 + 可选 LoRA。
 *
 * 2026-12 起额外承接从 Anima 角色库快照导出的字段：
 *   nameEn / workName / trigger / subject / tagsByCategory / looks / source / status
 * 旧的 data/cards/*.json 自定义卡仍然兼容（这些字段为空时 toPromptBlock 走原来的 character+morph 分支）。
 */
public class CharacterCard extends Artifact {

    private final String series;
    private final String character;
    private final String morph;
    private final List<String> negativeTags = new ArrayList<>();
    private final List<LoraSpec> loras = new ArrayList<>();
    private final GenParams defaults = new GenParams();

    // ── Anima 角色库快照字段（自定义卡可缺省）─────────────────────────────
    private String nameEn = "";
    private String workName = "";
    private String trigger = "";
    private String subject = "";
    private String source = "custom";
    private String status = "";
    /** 形如 {"appearance": [...], "clothing": [...]}；保持导出时的分类顺序。 */
    private final Map<String, List<String>> tagsByCategory = new LinkedHashMap<>();
    /** 该形态可用的 look 名字（只列名字，不存 design 文字）。 */
    private final List<String> looks = new ArrayList<>();

    public CharacterCard(String id, String name, String series, String character, String morph) {
        super(id, name);
        this.series = series == null ? "" : series;
        this.character = character == null ? "" : character;
        this.morph = (morph == null || morph.isBlank()) ? "default" : morph;
    }

    public String getSeries() {
        return series;
    }

    public String getCharacter() {
        return character;
    }

    public String getMorph() {
        return morph;
    }

    public GenParams getDefaults() {
        return defaults;
    }

    public List<String> getNegativeTags() {
        return Collections.unmodifiableList(negativeTags);
    }

    public List<LoraSpec> getLoras() {
        return Collections.unmodifiableList(loras);
    }

    public void addNegative(String tag) {
        if (tag != null && !tag.isBlank()) {
            negativeTags.add(tag.trim());
        }
    }

    public void addLora(LoraSpec lora) {
        if (lora != null) {
            loras.add(lora);
        }
    }

    // ---------------------------------------------------------------- 新字段

    public String getNameEn() {
        return nameEn;
    }

    public void setNameEn(String nameEn) {
        this.nameEn = nameEn == null ? "" : nameEn.trim();
    }

    public String getWorkName() {
        return workName;
    }

    public void setWorkName(String workName) {
        this.workName = workName == null ? "" : workName.trim();
    }

    public String getTrigger() {
        return trigger;
    }

    public void setTrigger(String trigger) {
        this.trigger = trigger == null ? "" : trigger.trim();
    }

    public String getSubject() {
        return subject;
    }

    public void setSubject(String subject) {
        this.subject = subject == null ? "" : subject.trim();
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = (source == null || source.isBlank()) ? "custom" : source.trim();
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status == null ? "" : status.trim();
    }

    public Map<String, List<String>> getTagsByCategory() {
        Map<String, List<String>> copy = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> e : tagsByCategory.entrySet()) {
            copy.put(e.getKey(), Collections.unmodifiableList(e.getValue()));
        }
        return Collections.unmodifiableMap(copy);
    }

    /** 把某个标签加进分类（只记录分类，不重复加到 flat tags —— flat tags 由 JSON 的 tags 数组/旧卡逻辑负责）。 */
    public void addCategoryTag(String category, String tag) {
        if (category == null || category.isBlank() || tag == null || tag.isBlank()) {
            return;
        }
        List<String> list = tagsByCategory.computeIfAbsent(category.trim(), k -> new ArrayList<>());
        String t = tag.trim();
        if (!list.contains(t)) {
            list.add(t);
        }
    }

    public List<String> getAppearanceTags() {
        return Collections.unmodifiableList(tagsByCategory.getOrDefault("appearance", List.of()));
    }

    public List<String> getClothingTags() {
        return Collections.unmodifiableList(tagsByCategory.getOrDefault("clothing", List.of()));
    }

    public List<String> getLooks() {
        return Collections.unmodifiableList(looks);
    }

    public void addLook(String look) {
        if (look != null && !look.isBlank() && !looks.contains(look.trim())) {
            looks.add(look.trim());
        }
    }

    /** 正向标签直接复用父类的 tags 集合。 */
    public List<String> getPositiveTags() {
        return getTags();
    }

    /**
     * 正提示词的身份块：
     *   - 有 trigger（Anima 角色）= trigger 各段 + 全部标签（LinkedHashSet 去重）
     *   - 没有 trigger（旧自定义卡）= 原来的 character + morph + tags 逻辑
     * 场景 / 补充词由 PromptComposer 负责拼接。
     */
    @Override
    public String toPromptBlock() {
        java.util.LinkedHashSet<String> parts = new java.util.LinkedHashSet<>();
        if (!trigger.isBlank()) {
            for (String s : trigger.split(",")) {
                if (!s.isBlank()) {
                    parts.add(s.trim());
                }
            }
        } else {
            if (!character.isBlank()) {
                parts.add(character);
            }
            if (!"default".equals(morph) && !morph.isBlank()) {
                parts.add(morph);
            }
        }
        for (String tag : getTags()) {
            if (tag != null && !tag.isBlank()) {
                parts.add(tag.trim());
            }
        }
        return String.join(", ", parts);
    }

    @Override
    public String toString() {
        return getName() + " [" + getId() + "]";
    }
}
