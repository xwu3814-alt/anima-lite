package animlite.util;

import java.util.Base64;

/**
 * ═══ 模块 2 · 基础工具 ═══
 *
 * 【一句话】提供一张内置的 256x256 渐变 PNG（base64 硬编码），离线时当占位图用。
 * 【主流程位置】下游：模块6 MockBackend#submit 调 pngBytes() 写出占位图；
 *              让无 ComfyUI/无显卡/断网时整条「提交→轮询→存档→看历史」仍可演示。
 * 【课程知识点】Base64 编解码、static 常量、byte[] 与文件 IO。
 * 【建议读法】pngBytes()（唯一入口，解码 base64 成 PNG 字节）。
 *
 * <p>离线模式下的占位图（256x256 渐变 PNG）。
 *
 * 作用：没有 ComfyUI、没有显卡、答辩机房断网时，MockBackend 依然能产出一张
 * 真正能打开的 PNG，让「提交 -> 轮询 -> 存档 -> 看历史」整条链路都能演示。</p>
 */
public final class Placeholder {

    // 一张真实 PNG 的 base64 编码（硬编码，避免离线时还要读外部资源文件）。
    private static final String BASE64 =
        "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";

    private Placeholder() {
        // 私有构造：纯静态工具类，不允许实例化
    }

    /** 把内置 base64 解码成 PNG 字节数组，供 MockBackend 直接写文件。 */
    public static byte[] pngBytes() {
        return Base64.getDecoder().decode(BASE64);
    }
}
