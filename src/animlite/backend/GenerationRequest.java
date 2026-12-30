package animlite.backend;

import animlite.model.GenParams;
import animlite.model.LoraSpec;

import java.util.List;

/**
 * ═══ 模块 6 · 出图后端 ═══
 *
 * 【一句话】交给后端的完整请求（「订单」）：正负提示词 + 生成参数 + 要挂的 LoRA，不可变值对象。
 * 【主流程位置】上游：模块 5 TaskQueue#submit 从 PromptBundle（模块 4）打包出它，
 *              模块 11 MainFrame#showWorkflowPreview 也 new 一份做编译预览；
 *              下游：模块 6 ComfyUIBackend#submit/#compileRequest 与 MockBackend#submit 消费它。
 * 【课程知识点】final 类 + final 字段的不可变对象、List.copyOf 防御式拷贝、null 宽容处理。
 * 【建议读法】构造器（看防御式拷贝）→ 四个 getter（原样读字段）。
 *
 * <p>它是模块 4 编排结果与模块 6 后端之间的「运输包装」：只带出图需要的字段，
 * 不带任务号/界面信息（那些记在模块 5 TaskRecord 身上）。</p>
 */
public final class GenerationRequest {

    // ── 订单四字段：构造后不可改（final），多线程下可安全共享 ──
    private final String positive;      // 正面提示词串（身份块 + 创作词，逗号分隔）
    private final String negative;      // 负面提示词串
    private final GenParams params;     // 宽高/步数/CFG/seed（模块 3）
    private final List<LoraSpec> loras; // 要挂的 LoRA 列表（不可变副本，可能为空）

    /**
     * 打包一份订单。调用方：模块 5 TaskQueue#submit、模块 11 MainFrame#showWorkflowPreview。
     * loras 传 null 按空列表处理；非 null 时 List.copyOf 做不可变拷贝，
     * 外部之后修改原列表不会影响这份订单（防御式拷贝）。
     */
    public GenerationRequest(String positive, String negative, GenParams params, List<LoraSpec> loras) {
        this.positive = positive;
        this.negative = negative;
        this.params = params;
        this.loras = loras == null ? List.of() : List.copyOf(loras); // null 宽容 + 不可变拷贝
    }

    /** 正面提示词串（原样返回，后端拿去编译/校验）。 */
    public String getPositive() {
        return positive;
    }

    /** 负面提示词串。 */
    public String getNegative() {
        return negative;
    }

    /** 生成参数（宽高/步数/CFG/seed）；后端编译前会再 validate 一次。 */
    public GenParams getParams() {
        return params;
    }

    /** 要挂的 LoRA 列表（不可变，空列表 = 不挂）。 */
    public List<LoraSpec> getLoras() {
        return loras;
    }
}