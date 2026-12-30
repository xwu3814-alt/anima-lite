package animlite.service;

import animlite.model.GenParams;
import animlite.model.LoraSpec;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * ═══ 模块 4 · 提示词编排与安全 ═══
 *
 * 【一句话】编排结果的不可变打包：正面串 + 负面串 + 参数 + LoRA + 告警，交给后端直接提交。
 * 【主流程位置】上游：模块4 PromptComposer#compose 产出它；
 *              下游：模块5 TaskQueue#submit 取它打包成 GenerationRequest；界面预览也读它。
 * 【课程知识点】不可变对象（final 字段 + List.copyOf 防御式拷贝）、方法重载、toString。
 * 【建议读法】五参构造（真正赋值）→ getter → toString（预览展示）。
 *
 * <p>编排好的提示词 + 参数 + LoRA，交给后端直接提交。</p>
 */
public final class PromptBundle {

    // ── 全部 final：构造后不可变，线程间传递安全 ──
    private final String positive;        // 正面提示词串
    private final String negative;        // 负面提示词串
    private final GenParams params;       // 生成参数
    private final List<LoraSpec> loras;   // 要挂的 LoRA（来自角色卡）
    private final List<String> warnings;  // 编排告警（去重数等）

    /** 便捷重载①：无 LoRA、无告警。 */
    public PromptBundle(String positive, String negative, GenParams params) {
        this(positive, negative, params, List.of());
    }

    /** 便捷重载②：有 LoRA、无告警。 */
    public PromptBundle(String positive, String negative, GenParams params, List<LoraSpec> loras) {
        this(positive, negative, params, loras, List.of());
    }

    /**
     * 全参构造：loras/warnings 做防御式拷贝（List.copyOf），外部改原列表不影响本对象。
     * null 规整成空列表，避免下游 NPE。
     */
    public PromptBundle(String positive, String negative, GenParams params, List<LoraSpec> loras,
                        List<String> warnings) {
        this.positive = positive;
        this.negative = negative;
        this.params = params;
        this.loras = loras == null ? List.of() : List.copyOf(loras);
        this.warnings = warnings == null ? List.of() : List.copyOf(new ArrayList<>(warnings));
    }

    // ── getter（只读）──
    public String getPositive() {
        return positive;
    }

    public String getNegative() {
        return negative;
    }

    public GenParams getParams() {
        return params;
    }

    public List<LoraSpec> getLoras() {
        return loras;
    }

    /** 编排时的提醒（去重了多少、哪些补充词值得留意等）；返回只读视图。 */
    public List<String> getWarnings() {
        return Collections.unmodifiableList(warnings);
    }

    /** 多行文本展示（界面预览/自检打印用）：positive/negative/params/loras/warnings。 */
    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append("positive = ").append(positive)
            .append("\n  negative = ").append(negative)
            .append("\n  params   = ").append(params);
        if (!loras.isEmpty()) {
            sb.append("\n  loras    = ").append(loras);
        }
        for (String w : warnings) {
            sb.append("\n  warning  = ").append(w);
        }
        return sb.toString();
    }
}