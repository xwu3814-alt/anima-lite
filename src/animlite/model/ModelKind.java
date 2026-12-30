package animlite.model;

import java.util.List;

/**
 * ═══ 模块 3 · 数据模型与角色库 ═══
 *
 * 【一句话】本地模型类别枚举：每一类带中文标签 + 在 ComfyUI/models 下的扫描根目录（可多个，按优先顺序）。
 * 【主流程位置】上游：模块 10 LocalModelCatalog 按 getDirectories() 递归扫盘、按类别归组（EnumMap）；
 *              下游：模块 6 ComfyUIBackend 按类别取底模 / CLIP / VAE / LoRA，模块 1 Main#printLocalModels
 *              与模块 11 界面按 getLabel() 分类展示；ordinal() 被模块 10 排序比较器用作类别先后。
 * 【课程知识点】枚举带字段与构造器（隐式 private）、可变参数（varargs）、List.of 不可变列表、
 *              枚举天然单例 / 可进 EnumMap / ordinal 排序。
 * 【建议读法】枚举常量表（类别 ↔ 目录映射）→ 构造器（varargs 收目录）→ 两个 getter。
 *
 * <p>目录名与 ComfyUI 的 folder_paths 约定一致：
 *   - UNET 同时兼容 unet/ 与 diffusion_models/（ComfyUI 的两个根目录）；
 *   - CLIP 同时扫 text_encoders/ 与 clip/（ComfyUI 把两者合并成一个模型名列表）；
 *   - VAE 为 vae/；LORA 为 loras/；放大模型为 upscale_models/。
 * 一个类别有多个根目录时，目录顺序与 ComfyUI folder_paths 的优先顺序一致：
 * 同名模型在多个根目录都出现时，ComfyUI 会先用排在前面的目录里的文件，扫描结果也按此去重。</p>
 */
public enum ModelKind {

    // ── 类别表：中文标签 + 扫描根目录（多目录按 ComfyUI 优先顺序排列）──
    UNET("底模（UNET）", "unet", "diffusion_models"),
    CLIP("文本编码器（CLIP）", "text_encoders", "clip"),
    VAE("VAE", "vae"),
    LORA("LoRA", "loras"),
    UPSCALE("放大模型", "upscale_models");

    private final String label;          // 界面中文标签
    private final List<String> directories; // 扫描根目录名（相对 comfyRoot/models），不可变

    /**
     * 枚举构造器（隐式 private，只在上面常量声明时调用）。
     * directories 用可变参数收：一个类别可挂多个根目录，List.of 冻结成不可变列表。
     */
    ModelKind(String label, String... directories) {
        this.label = label;
        this.directories = List.of(directories); // 不可变 + 保序：目录顺序 = ComfyUI 优先顺序
    }

    /** 界面上给人看的中文标签。 */
    public String getLabel() {
        return label;
    }

    /** 该类别的扫描根目录名（相对 comfyRoot/models，可能有多个，按 ComfyUI 优先顺序）；返回不可变列表。 */
    public List<String> getDirectories() {
        return directories;
    }
}
