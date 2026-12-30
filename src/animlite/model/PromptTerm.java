package animlite.model;

import java.util.ArrayList;
import java.util.List;

/**
 * ═══ 模块 3 · 数据模型与角色库 ═══
 *
 * 【一句话】本地提示词库的一条词条（不可变值对象）：tag 是业务主键兼进 prompt 的原样文本，
 *           zh 是界面主显示，aliases 只用于中文搜索、不进 prompt。
 * 【主流程位置】上游：模块 9 PromptLibraryService 加载 library.json / 增改词条时构造它；
 *              下游：模块 9 搜索（zh / aliases / tag / description 匹配）、模块 11 PromptLibraryDialog 展示与收藏、
 *              模块 4 创作词追加（tag 原样进提示词）。
 * 【课程知识点】不可变值对象（全 final + 无 setter）、构造器重载与 this(...) 转调、
 *              防御式拷贝（List.copyOf）、withX 不可变更新模式、JavaBean 兼容 getter。
 * 【建议读法】两个构造器（完整 vs 界面便捷）→ clean / copyAliases（归一化）→ withFavorite（不可变更新）
 *              → getDisplayName（显示兜底）。
 *
 * <p>tag 是业务主键（也是进 prompt 的原样文本）；zh 是界面主显示；aliases 只用于中文搜索，
 * 不进 prompt。时间戳和来源由 PromptLibraryService 在增改时统一维护。
 * 面向界面的便捷构造：
 * <pre>
 *   new PromptTerm(tag, zh, aliases, category, description, example, favorite)   // source/时间由服务填
 *   new PromptTerm(tag, zh, aliases, category, description, example, source, favorite, createdAt, updatedAt)
 * </pre></p>
 */
public final class PromptTerm {

    // ── 全 final：构造后不可变；「修改」一律返回新实例（见 withFavorite / 服务层 update）──
    private final String tag;          // 业务主键 + 进 prompt 的原样文本（如 purple_hair）
    private final String zh;           // 中文名：界面主显示
    private final List<String> aliases; // 中文别名：只用于搜索，不进 prompt（不可变列表）
    private final String category;     // 所属分类 id（对应 PromptCategory#getId）
    private final String description;  // 释义（搜索也匹配它）
    private final String example;      // 用法示例（展示用）
    private final String source;       // 来源：builtin / user / wiki
    private final boolean favorite;    // 是否收藏
    private final String createdAt;    // 创建时间（服务维护）
    private final String updatedAt;    // 更新时间（服务维护）

    /**
     * 完整构造（用于加载 / 复制）。调用方：模块 9 PromptLibraryService（读 library.json、update 组装新词条）。
     * 所有字符串经 clean 归一化（null→空串 + trim），别名经 copyAliases 防御式拷贝。
     */
    public PromptTerm(String tag, String zh, List<String> aliases, String category,
                      String description, String example, String source,
                      boolean favorite, String createdAt, String updatedAt) {
        this.tag = clean(tag);
        this.zh = clean(zh);
        this.aliases = copyAliases(aliases);
        this.category = clean(category);
        this.description = clean(description);
        this.example = clean(example);
        this.source = clean(source);
        this.favorite = favorite;
        this.createdAt = clean(createdAt);
        this.updatedAt = clean(updatedAt);
    }

    /**
     * 给界面使用的便捷构造：source 留空时 add 默认 user、update 沿用旧来源；
     * createdAt / updatedAt 由服务自动填写（add=now，update 保留 createdAt）。
     * this(...) 转调完整构造：source / 时间戳先给 null，由服务层后续补齐。
     */
    public PromptTerm(String tag, String zh, List<String> aliases, String category,
                      String description, String example, boolean favorite) {
        this(tag, zh, aliases, category, description, example, null, favorite, null, null);
    }

    /** 字符串归一化：null → 空串，非 null 去首尾空格。所有字符串字段共用，保证 getter 永不返回 null。 */
    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }

    /**
     * 别名防御式拷贝：过滤 null / 空白项、逐项 trim，最后 List.copyOf 成不可变列表。
     * null / 空入参 → 空列表（getAliases 永不为 null）；外部改原列表不影响词条。
     */
    private static List<String> copyAliases(List<String> aliases) {
        if (aliases == null || aliases.isEmpty()) {
            return List.of(); // 空别名：共享不可变空列表，零开销
        }
        List<String> copy = new ArrayList<>(aliases.size()); // 预分配容量，避免扩容
        for (String alias : aliases) {
            if (alias != null && !alias.isBlank()) {
                copy.add(alias.trim()); // 脏数据容忍：null / 空白别名直接丢弃
            }
        }
        return List.copyOf(copy); // 不可变壳：词条构造后别名集合冻结
    }

    /** 琐碎 getter 一组（tag / zh / category / description / example / createdAt / updatedAt）：返回 final 字段，无副作用。 */
    public String getTag() {
        return tag;
    }

    public String getZh() {
        return zh;
    }

    /** 只读别名列表（永不为 null）。 */
    public List<String> getAliases() {
        return aliases;
    }

    public String getCategory() {
        return category;
    }

    public String getDescription() {
        return description;
    }

    public String getExample() {
        return example;
    }

    /** builtin / user / wiki。 */
    public String getSource() {
        return source;
    }

    public boolean isFavorite() {
        return favorite;
    }

    /** JavaBean 风格的兼容 getter（与 isFavorite 等价）：boolean 属性按 Bean 规范也可写 getXxx，供反射 / 绑定场景使用。 */
    public boolean getFavorite() {
        return favorite;
    }

    public String getCreatedAt() {
        return createdAt;
    }

    public String getUpdatedAt() {
        return updatedAt;
    }

    /**
     * 返回仅收藏状态不同的新词条（其它字段不变）——不可变对象的「修改」模式（withX）。
     * 便捷入口：模块 9 PromptLibraryService#setFavorite 当前用完整构造器直接组装，本方法与之等价。
     */
    public PromptTerm withFavorite(boolean newFavorite) {
        return new PromptTerm(tag, zh, aliases, category, description, example, source,
                newFavorite, createdAt, updatedAt);
    }

    /** 界面主显示：中文名（空时退回 tag）。 */
    public String getDisplayName() {
        return zh.isEmpty() ? tag : zh;
    }

    /** 日志 / 列表展示：有中文名显示「zh (tag)」，否则只显示 tag。 */
    @Override
    public String toString() {
        return zh.isEmpty() ? tag : zh + " (" + tag + ")";
    }
}
