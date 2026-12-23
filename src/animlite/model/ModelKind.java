package animlite.model;

import java.util.List;

/**
 * 本地模型类别，以及每一类在 ComfyUI/models 下对应的扫描目录（全部递归）。
 *
 * 目录名与 ComfyUI 的 folder_paths 约定一致：
 *   - UNET 同时兼容 unet/ 与 diffusion_models/（ComfyUI 的两个根目录）；
 *   - CLIP 同时扫 text_encoders/ 与 clip/（ComfyUI 把两者合并成一个模型名列表）；
 *   - VAE 为 vae/；LORA 为 loras/；放大模型为 upscale_models/。
 *
 * 一个类别有多个根目录时，目录顺序与 ComfyUI folder_paths 的优先顺序一致：
 * 同名模型在多个根目录都出现时，ComfyUI 会先用排在前面的目录里的文件，扫描结果也按此去重。
 */
public enum ModelKind {

    UNET("底模（UNET）", "unet", "diffusion_models"),
    CLIP("文本编码器（CLIP）", "text_encoders", "clip"),
    VAE("VAE", "vae"),
    LORA("LoRA", "loras"),
    UPSCALE("放大模型", "upscale_models");

    private final String label;
    private final List<String> directories;

    ModelKind(String label, String... directories) {
        this.label = label;
        this.directories = List.of(directories);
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
