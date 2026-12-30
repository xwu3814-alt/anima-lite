package animlite.model;

/**
 * ═══ 模块 3 · 数据模型与角色库 ═══
 *
 * 【一句话】一条 LoRA 引用（不可变值对象）：名字 + 强度，随角色卡带入提示词包，最终挂进出图工作流。
 * 【主流程位置】上游：模块 3 CharacterRepository#fromJson 读角色卡 JSON 的 loras 数组构造它、CharacterCard#addLora 收进卡；
 *              下游：模块 4 PromptComposer#compose 原样打包进 PromptBundle → 模块 5 TaskQueue#submit 转 GenerationRequest
 *              → 模块 6 ComfyUIBackend / 模块 7 WorkflowCompiler#resolveLoras 挂 LoRA 节点。
 * 【课程知识点】不可变值对象（final 字段 + 无 setter）、构造期防御式校验、toString 自定义格式。
 * 【建议读法】构造器（名字校验）→ toString（name@strength 展示格式）。
 *
 * <p>一条 LoRA 引用：名字用 ComfyUI 里显示的相对路径，强度一般 0.6-1.0。
 * 名字相对该类别扫描根目录（如 loras/ 下），Windows 上保留反斜杠（同模块 3 ModelEntry#getName 的约定）。</p>
 */
public class LoraSpec {

    private final String name;      // ComfyUI 期望的 LoRA 名（相对 loras/ 根目录，保留本机分隔符）
    private final double strength;  // 挂载强度：构造时不校验范围，仓库缺省给 1.0

    /**
     * 构造一条 LoRA 引用。调用方：模块 3 CharacterRepository#fromJson（读 loras 数组，强度缺省 1.0）。
     *
     * @param name     LoRA 名；null / 空白抛 IllegalArgumentException——无名 LoRA 无法挂载
     * @param strength 强度；原样保存（典型 0.6-1.0，不做范围校验）
     */
    public LoraSpec(String name, double strength) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("LoRA 名字不能为空");
        }
        this.name = name.trim(); // 去首尾空格；内部空格 / 反斜杠保留（ComfyUI 名字的一部分）
        this.strength = strength;
    }

    /** 琐碎 getter 一组（getName / getStrength）：返回 final 字段，无副作用。 */
    public String getName() {
        return name;
    }

    public double getStrength() {
        return strength;
    }

    /** 展示 / 日志格式：「name@strength」（如 x.safetensors@1.0）。 */
    @Override
    public String toString() {
        return name + "@" + strength;
    }
}
