package animlite.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 本地提示词库的一条词条（不可变值对象）。
 *
 * tag 是业务主键（也是进 prompt 的原样文本）；zh 是界面主显示；aliases 只用于中文搜索，
 * 不进 prompt。时间戳和来源由 PromptLibraryService 在增改时统一维护。
 *
 * 面向界面的便捷构造：
 * <pre>
 *   new PromptTerm(tag, zh, aliases, category, description, example, favorite)   // source/时间由服务填
 *   new PromptTerm(tag, zh, aliases, category, description, example, source, favorite, createdAt, updatedAt)
 * </pre>
 */
public final class PromptTerm {

    private final String tag;
    private final String zh;
    private final List<String> aliases;
    private final String category;
    private final String description;
    private final String example;
    private final String source;
    private final boolean favorite;
    private final String createdAt;
    private final String updatedAt;

    /** 完整构造（用于加载 / 复制）。 */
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
     */
    public PromptTerm(String tag, String zh, List<String> aliases, String category,
                      String description, String example, boolean favorite) {
        this(tag, zh, aliases, category, description, example, null, favorite, null, null);
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }

    private static List<String> copyAliases(List<String> aliases) {
        if (aliases == null || aliases.isEmpty()) {
            return List.of();
        }
        List<String> copy = new ArrayList<>(aliases.size());
        for (String alias : aliases) {
            if (alias != null && !alias.isBlank()) {
                copy.add(alias.trim());
            }
        }
        return List.copyOf(copy);
    }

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

    /** JavaBean 风格的兼容 getter（与 isFavorite 等价）。 */
    public boolean getFavorite() {
        return favorite;
    }

    public String getCreatedAt() {
        return createdAt;
    }

    public String getUpdatedAt() {
        return updatedAt;
    }

    /** 返回仅收藏状态不同的新词条（其它字段不变）。 */
    public PromptTerm withFavorite(boolean newFavorite) {
        return new PromptTerm(tag, zh, aliases, category, description, example, source,
                newFavorite, createdAt, updatedAt);
    }

    /** 界面主显示：中文名（空时退回 tag）。 */
    public String getDisplayName() {
        return zh.isEmpty() ? tag : zh;
    }

    @Override
    public String toString() {
        return zh.isEmpty() ? tag : zh + " (" + tag + ")";
    }
}
