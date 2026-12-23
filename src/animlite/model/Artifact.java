package animlite.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 可转成提示词的最小单元（抽象类）。
 *
 * 角色卡 CharacterCard 继承它，共享 id / 名称 / 标签；
 * 「怎么变成一段提示词」交给子类的 toPromptBlock() 实现。
 * （2026-12-24 起删除了场景预设：场景/光照属于创作层，不再作为机械拼装的数据源。）
 */
public abstract class Artifact {

    private final String id;
    private final String name;
    private final List<String> tags = new ArrayList<>();

    protected Artifact(String id, String name) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Artifact 的 id 不能为空");
        }
        this.id = id.trim();
        this.name = (name == null || name.isBlank()) ? this.id : name.trim();
    }

    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    /** 只读视图，防止外部直接改内部集合。 */
    public List<String> getTags() {
        return Collections.unmodifiableList(tags);
    }

    public Artifact addTag(String tag) {
        if (tag != null && !tag.isBlank()) {
            tags.add(tag.trim());
        }
        return this;
    }

    /** 子类各自把自身数据拼成提示词片段。 */
    public abstract String toPromptBlock();

    /**
     * 统一渲染格式（模板方法）：子类只管 toPromptBlock()，
     * 外层说明文字由抽象类统一决定，避免每个子类各写一遍。
     */
    public final String render() {
        return "[" + getClass().getSimpleName() + "] " + id + "(" + name + ") -> " + toPromptBlock();
    }

    @Override
    public String toString() {
        return id + "(" + name + ")";
    }
}
