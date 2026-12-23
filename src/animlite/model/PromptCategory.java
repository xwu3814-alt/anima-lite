package animlite.model;

/**
 * 提示词分类（不可变）。
 *
 * id 是落盘/筛选用的英文标识（如 appearance），name 是界面显示的中文名（如 外观），
 * order 是显示顺序。分类的权威列表来自 library.json 的 categories 数组。
 */
public final class PromptCategory {

    private final String id;
    private final String name;
    private final int order;

    public PromptCategory(String id, String name, int order) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("分类 id 不能为空");
        }
        this.id = id.trim();
        this.name = (name == null || name.isBlank()) ? this.id : name.trim();
        this.order = order;
    }

    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public int getOrder() {
        return order;
    }

    @Override
    public String toString() {
        return name;
    }
}
