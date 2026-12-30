package animlite.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ═══ 模块 3 · 数据模型与角色库 ═══
 *
 * 【一句话】角色卡：继承 Artifact 的唯一子类，承载「作品 / 角色 / 形态 + 正负标签 + 默认参数 + LoRA」，
 *           toPromptBlock() 产出出图身份块——身份块只从角色卡来，创作词不能改写它。
 * 【主流程位置】上游：模块 3 CharacterRepository#fromJson 从 JSON 构造并填充它；
 *              下游：模块 4 PromptComposer#compose 调 toPromptBlock() 取身份块、getNegativeTags() 取负面词、
 *              getLoras() 取 LoRA、getDefaults() 取默认参数；模块 11 MainFrame / ConsoleMenu 展示与搜索。
 * 【课程知识点】继承（extends Artifact + super 构造）、模板方法钩子实现（toPromptBlock）、
 *              LinkedHashMap 保序、防御式拷贝（getTagsByCategory）、不可变视图、方法覆写（@Override）。
 * 【建议读法】构造器（旧卡三字段）→ 快照字段区（2026-12 新增）→ toPromptBlock()（身份块两条分支，核心）
 *              → getTagsByCategory() / addCategoryTag()（分类标签的封装）。
 *
 * <p>角色卡（refcard 的数据源）：作品 / 角色名 / 形态 + 正向标签 + 负向标签 + 默认参数 + 可选 LoRA。
 * 2026-12 起额外承接角色库快照的字段：
 *   nameEn / workName / trigger / subject / tagsByCategory / looks / source / status
 * 旧的 data/cards/*.json 自定义卡仍然兼容（这些字段为空时 toPromptBlock 走原来的 character+morph 分支）。</p>
 */
public class CharacterCard extends Artifact {

    // ── 旧卡三字段（final：构造后不变；自定义卡与快照卡都有）──
    private final String series;     // 作品标识（如 sousou_no_frieren）；快照卡缺省时由 work 回退（见仓库 fromJson）
    private final String character;  // 角色英文名；快照卡缺省时由 nameEn 回退
    private final String morph;      // 形态：空 / 空白统一归一成 "default"
    private final List<String> negativeTags = new ArrayList<>(); // 角色专属负面词：垫在基础负面词之后（模块 4）
    private final List<LoraSpec> loras = new ArrayList<>();      // 可选 LoRA 引用：随卡带入提示词包（模块 4/6）
    private final GenParams defaults = new GenParams();          // 卡自带默认参数：可被 JSON 的 params 覆写（可变对象）

    // ── 角色库快照字段（自定义卡可缺省）─────────────────────────────────
    private String nameEn = "";   // 英文名 / Danbooru 风格标签名
    private String workName = ""; // 作品显示名（中文）；空时界面回退显示 series
    private String trigger = "";  // 触发词：快照角色身份块的首段；空则走旧卡 character+morph 分支
    private String subject = "";  // 主体描述（如 1girl, solo）：加载时缺的段会补进 flat tags
    private String source = "custom"; // 来源：anima=角色库快照 / local=本地采集 / custom=自定义卡
    private String status = "";   // 状态备注（展示用，不参与出图）
    /** 形如 {"appearance": [...], "clothing": [...]}；保持导出时的分类顺序。 */
    private final Map<String, List<String>> tagsByCategory = new LinkedHashMap<>(); // LinkedHashMap：分类顺序 = 导出顺序
    /** 该形态可用的 look 名字（只列名字，不存 design 文字）。 */
    private final List<String> looks = new ArrayList<>();

    /**
     * 构造一张角色卡（旧卡三字段 + 父类 id/name）。
     * 调用方：模块 3 CharacterRepository#fromJson（唯一构造入口）。
     * series / character 为 null 归一成空串；morph 空白归一成 "default"——
     * 保证 toPromptBlock 的「非 default 才拼 morph」判断永远有确定值。
     */
    public CharacterCard(String id, String name, String series, String character, String morph) {
        super(id, name); // 父类校验 id 非空、name 兜底（见 Artifact 构造器）
        this.series = series == null ? "" : series;
        this.character = character == null ? "" : character;
        this.morph = (morph == null || morph.isBlank()) ? "default" : morph;
    }

    /** 琐碎 getter 一组（series / character / morph / defaults）：旧卡三字段只读；defaults 是可变对象，仓库会往里写参数。 */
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

    /** 负面词只读视图：模块 4 PromptComposer#compose 逐条追加进负面集合，外部不能改。 */
    public List<String> getNegativeTags() {
        return Collections.unmodifiableList(negativeTags);
    }

    /** LoRA 只读视图：模块 4 打包进 PromptBundle，模块 6 ComfyUIBackend 据此挂 LoRA 节点。 */
    public List<LoraSpec> getLoras() {
        return Collections.unmodifiableList(loras);
    }

    /** 追加一条负面词；null / 空白静默跳过。调用方：模块 3 CharacterRepository#fromJson（读 negative 数组）。 */
    public void addNegative(String tag) {
        if (tag != null && !tag.isBlank()) {
            negativeTags.add(tag.trim());
        }
    }

    /** 追加一条 LoRA 引用；null 静默跳过。调用方：模块 3 CharacterRepository#fromJson（读 loras 数组）。 */
    public void addLora(LoraSpec lora) {
        if (lora != null) {
            loras.add(lora);
        }
    }

    // ---------------------------------------------------------------- 新字段

    /**
     * 快照字段 getter/setter 一组（nameEn / workName / trigger / subject / status）：
     * setter 统一把 null 归一成空串并 trim，保证调用方永远拿到非 null 干净文本。
     * 调用方：模块 3 CharacterRepository#fromJson 逐字段填充。
     */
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

    /** source 特殊兜底：null / 空白回退 "custom"（自定义卡），其余 trim；模块 4 据此判断「anima 卡必须有 trigger」。 */
    public void setSource(String source) {
        this.source = (source == null || source.isBlank()) ? "custom" : source.trim();
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status == null ? "" : status.trim();
    }

    /**
     * 分类标签的防御式拷贝：新 LinkedHashMap + 每类包只读壳 + 整体再包只读壳。
     * 为什么拷贝而不是直接包壳：内层 List 若只包壳，外部仍能通过原引用改内容；
     * 这里逐类重建，外部拿到的是完全独立的只读快照。保持导出时的分类顺序。
     * 调用方：模块 3 CharacterRepository#fromJson（flat tags 为空时从分类补标签）。
     */
    public Map<String, List<String>> getTagsByCategory() {
        Map<String, List<String>> copy = new LinkedHashMap<>(); // LinkedHashMap 保序：分类顺序与导出一致
        for (Map.Entry<String, List<String>> e : tagsByCategory.entrySet()) {
            copy.put(e.getKey(), Collections.unmodifiableList(e.getValue())); // 每类各包一层只读壳
        }
        return Collections.unmodifiableMap(copy); // 外层再包壳：增删分类也被禁
    }

    /**
     * 把某个标签加进分类（只记录分类，不重复加到 flat tags —— flat tags 由 JSON 的 tags 数组/旧卡逻辑负责）。
     * 调用方：模块 3 CharacterRepository#fromJson（读 tagsByCategory 对象）。
     * 分类 / 标签任一空白则静默跳过；同类内去重（contains 判断），保持首次出现顺序。
     */
    public void addCategoryTag(String category, String tag) {
        if (category == null || category.isBlank() || tag == null || tag.isBlank()) {
            return; // 脏数据容忍：空分类 / 空标签不进库
        }
        // computeIfAbsent：分类不存在就建一个新 ArrayList，存在直接复用（一行顶「查+建」两步）
        List<String> list = tagsByCategory.computeIfAbsent(category.trim(), k -> new ArrayList<>());
        String t = tag.trim();
        if (!list.contains(t)) { // 同类内去重：同一标签不重复进同一分类
            list.add(t);
        }
    }

    /** appearance 分类标签只读视图；缺该分类时返回空列表（getOrDefault 兜底，永不 null）。 */
    public List<String> getAppearanceTags() {
        return Collections.unmodifiableList(tagsByCategory.getOrDefault("appearance", List.of()));
    }

    /** clothing 分类标签只读视图；缺该分类时返回空列表。模块 3 RefCard#renderText 据此分「外观/服装」两行展示。 */
    public List<String> getClothingTags() {
        return Collections.unmodifiableList(tagsByCategory.getOrDefault("clothing", List.of()));
    }

    /** look 名字只读视图（该形态可用的服装造型名，只列名字）。 */
    public List<String> getLooks() {
        return Collections.unmodifiableList(looks);
    }

    /** 追加一个 look 名字；空白跳过、同名去重。调用方：模块 3 CharacterRepository#fromJson（读 looks 数组）。 */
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
     * 正提示词的身份块（本类核心，模板方法钩子的实现）：
     *   - 有 trigger（快照角色）= trigger 各段 + 全部标签（LinkedHashSet 去重）
     *   - 没有 trigger（旧自定义卡）= 原来的 character + morph + tags 逻辑
     * 场景 / 补充词由 PromptComposer 负责拼接。
     * 调用方：模块 4 PromptComposer#compose（身份块唯一来源）、模块 3 RefCard#toPromptBlock / #getTriggerText。
     * 注意：分类标签 tagsByCategory 不直接进身份块——flat tags 才是来源；
     * 仓库 fromJson 在 flat tags 为空时已从分类补过一份，两条路殊途同归。
     *
     * @return 逗号分隔的身份块串；空卡返回空串
     */
    @Override
    public String toPromptBlock() {
        // LinkedHashSet = 去重 + 保序二合一：trigger/character 先进（排前），标签后进（排后），重复自动丢
        java.util.LinkedHashSet<String> parts = new java.util.LinkedHashSet<>();
        if (!trigger.isBlank()) {
            // ── 分支①：快照角色——trigger 按逗号拆段，逐段 trim 后入集合（空段跳过）──
            for (String s : trigger.split(",")) {
                if (!s.isBlank()) {
                    parts.add(s.trim());
                }
            }
        } else {
            // ── 分支②：旧自定义卡——没有 trigger，用 character + morph 拼身份 ──
            if (!character.isBlank()) {
                parts.add(character);
            }
            // morph 为 "default" 时不拼（默认形态无需额外标签），非默认形态才进身份块
            if (!"default".equals(morph) && !morph.isBlank()) {
                parts.add(morph);
            }
        }
        // ── 公共尾巴：无论哪条分支，全部 flat 正向标签追加在后（与前面重复的会被 Set 去重）──
        for (String tag : getTags()) {
            if (tag != null && !tag.isBlank()) {
                parts.add(tag.trim());
            }
        }
        return String.join(", ", parts); // 拼回逗号串交给模块 4 编排
    }

    /** 列表 / 控制台展示用：「name [id]」（覆写父类 Artifact#toString 的「id(name)」风格）。 */
    @Override
    public String toString() {
        return getName() + " [" + getId() + "]";
    }
}
