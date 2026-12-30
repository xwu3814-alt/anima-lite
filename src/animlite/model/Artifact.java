package animlite.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * ═══ 模块 3 · 数据模型与角色库 ═══
 *
 * 【一句话】「能变成提示词的东西」的抽象根：共享 id / 名称 / 标签，
 *           「怎么把自己拼成一段提示词」交给子类 toPromptBlock()，
 *           模板方法 render() 把外层渲染格式统一固定下来。
 * 【主流程位置】上游：模块 3 CharacterRepository#fromJson 加载角色卡时构造唯一子类 CharacterCard；
 *              下游：模块 4 PromptComposer#compose 取 CharacterCard#toPromptBlock 作身份块，
 *              模块 11 MainFrame / ConsoleMenu 读名称 / 标签做展示。
 * 【课程知识点】抽象类与抽象方法、模板方法模式（render 用 final 固定骨架 + 调抽象钩子）、
 *              继承与 super 构造、防御式只读视图（Collections.unmodifiableList）、流式 API（addTag 返回 this）。
 * 【建议读法】构造器（校验与兜底）→ toPromptBlock()（抽象钩子）→ render()（模板方法，答辩重点）
 *              → getTags() / addTag()（集合封装：内部可变、外部只读）。
 *
 * <p>模块小引：模块 3 解决「把磁盘上的角色数据变成内存里可查询、可生成身份块的对象」。
 * 输入是 data/library/characters.json（角色库快照）与 data/cards/*.json（本地 / 自定义卡），
 * 输出是供模块 4 编排、模块 11 界面使用的 CharacterCard，以及生成参数 / 任务记录 /
 * 提示词词条 / 模型条目等一组值对象。本类是数据模型的抽象根：先固定「凡是能进提示词的
 * 东西都有 id / 名称 / 标签」，再把「怎么拼成提示词」留给子类——抽象与多态的课程示范落点。</p>
 *
 * <p>可转成提示词的最小单元（抽象类）。
 * 角色卡 CharacterCard 继承它，共享 id / 名称 / 标签；
 * 「怎么变成一段提示词」交给子类的 toPromptBlock() 实现。
 * （2026-12-24 起删除了场景预设：场景/光照属于创作层，不再作为机械拼装的数据源。）</p>
 */
public abstract class Artifact {

    // ── 共享状态：所有子类都带这三个字段（final：构造后不可换）──
    private final String id;    // 业务主键：构造时强制非空，角色库靠它去重 / 按 id 查卡
    private final String name;  // 显示名：为空时回退成 id，保证展示永远有可读文本
    private final List<String> tags = new ArrayList<>(); // 正向标签：内部可变（addTag 追加），外部只读（getTags 包壳）

    /**
     * 受保护构造：只供子类 super(...) 调用（抽象类本身不能被 new）。
     * 调用方：模块 3 CharacterCard 构造器。
     *
     * @param id   业务主键；null / 空白抛 IllegalArgumentException——把无名数据挡在源头
     * @param name 显示名；null / 空白时回退用 id，避免界面出现空名字
     */
    protected Artifact(String id, String name) {
        // 防御式校验：id 是去重和查询的键，空 id 会让角色库出现查不到的「幽灵卡」
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Artifact 的 id 不能为空");
        }
        this.id = id.trim(); // 去首尾空格：避免 " fern" 和 "fern" 被当成两个 id
        this.name = (name == null || name.isBlank()) ? this.id : name.trim(); // 三目兜底：名字空就用 id 顶上
    }

    /** 琐碎 getter 一组（getId / getName）：返回 final 字段，无副作用、永不为 null。 */
    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    /**
     * 正向标签的只读视图，防止外部直接改内部集合。
     * 调用方：模块 4 PromptComposer#compose（拼身份块）、模块 3 CharacterRepository#fromJson（补标签前查重）、
     * 模块 11 界面展示。调用方若 add/remove 会抛 UnsupportedOperationException。
     */
    public List<String> getTags() {
        return Collections.unmodifiableList(tags); // 包只读壳而非复制：零拷贝开销，但写操作被禁
    }

    /**
     * 追加一条正向标签，返回 this 支持链式调用（流式 API）。
     * 调用方：模块 3 CharacterRepository#fromJson（读 JSON 的 tags 数组 / 从分类与 subject 补标签）。
     * null / 空白静默跳过（容忍脏数据）；这里不去重——去重交给 CharacterCard#toPromptBlock 的 LinkedHashSet。
     */
    public Artifact addTag(String tag) {
        if (tag != null && !tag.isBlank()) {
            tags.add(tag.trim()); // 存 trim 后的干净标签，避免 " smile" 这类带空格脏词
        }
        return this; // 返回自身：支持 card.addTag("a").addTag("b") 链式写法
    }

    /**
     * 抽象钩子：子类各自把自身数据拼成提示词片段（身份块）。
     * 当前唯一实现是模块 3 CharacterCard#toPromptBlock；
     * 由模块 4 PromptComposer#compose 消费，作为正面提示词的前半段。
     *
     * @return 逗号分隔的标签串；空卡返回空串（编排层会另行告警）
     */
    public abstract String toPromptBlock();

    /**
     * 统一渲染格式（模板方法，答辩重点）：子类只管 toPromptBlock()，
     * 外层说明文字由抽象类统一决定，避免每个子类各写一遍。
     * final 禁止子类改写外层格式；getClass().getSimpleName() 取运行时真实类名（多态体现）。
     * 当前主流程直接走 toPromptBlock() 进编排，本方法是演示 / 调试输出入口，无固定业务调用方。
     */
    public final String render() {
        // 模板方法骨架：固定外壳「[类名] id(name) -> 」+ 可变内芯 toPromptBlock()（留给子类的变化点）
        return "[" + getClass().getSimpleName() + "] " + id + "(" + name + ") -> " + toPromptBlock();
    }

    /** 控制台 / 日志展示用：「id(name)」；子类 CharacterCard 覆写成「name [id]」风格。 */
    @Override
    public String toString() {
        return id + "(" + name + ")";
    }
}
