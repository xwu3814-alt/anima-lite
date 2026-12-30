package animlite.model;

/**
 * ═══ 模块 3 · 数据模型与角色库 ═══
 *
 * 【一句话】提示词分类（不可变值对象）：英文 id 落盘 / 筛选，中文 name 界面显示，order 定显示顺序。
 * 【主流程位置】上游：模块 9 PromptLibraryService 从 library.json 的 categories 数组构造（权威列表），
 *              按 order 再按 id 排序；模块 11 PromptLibraryDialog 另加一个虚拟「全部分类」（order=-1）。
 *              下游：词条 PromptTerm#getCategory 存的是本类 id；界面下拉与筛选读 name / order。
 * 【课程知识点】不可变值对象、构造期校验与兜底（id 强制非空、name 回退 id）、toString 服务于下拉显示。
 * 【建议读法】构造器（校验 + 兜底）→ 三个 getter → toString（为什么返回 name）。
 *
 * <p>id 是落盘/筛选用的英文标识（如 appearance），name 是界面显示的中文名（如 外观），
 * order 是显示顺序。分类的权威列表来自 library.json 的 categories 数组。</p>
 */
public final class PromptCategory {

    private final String id;   // 英文标识：落盘 / 词条归类 / 筛选用，构造后不可变
    private final String name; // 中文显示名：空时回退 id，保证下拉永远有可读文本
    private final int order;   // 显示顺序：越小越靠前（虚拟「全部分类」用 -1 排最前）

    /**
     * 构造一个分类。调用方：模块 9 PromptLibraryService（读 categories 数组）、
     * 模块 11 PromptLibraryDialog（虚拟「全部分类」）。
     *
     * @param id    英文标识；null / 空白抛 IllegalArgumentException——无 id 的分类无法落盘 / 筛选
     * @param name  中文显示名；null / 空白回退用 id
     * @param order 显示顺序（原样保存，不校验）
     */
    public PromptCategory(String id, String name, int order) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("分类 id 不能为空");
        }
        this.id = id.trim();
        this.name = (name == null || name.isBlank()) ? this.id : name.trim(); // 三目兜底：名字空就用 id
        this.order = order;
    }

    /** 琐碎 getter 一组（getId / getName / getOrder）：返回 final 字段，无副作用。 */
    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public int getOrder() {
        return order;
    }

    /** 返回中文 name：JComboBox 等控件直接拿 toString 当显示文本，无需另写渲染器。 */
    @Override
    public String toString() {
        return name;
    }
}
