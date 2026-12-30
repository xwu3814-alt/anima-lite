package animlite.workflow;

/**
 * ═══ 模块 7 · 节点工作流编译 ═══
 *
 * 【一句话】端口数据类型枚举：规定连线两端必须「同类型才能接」，对应 ComfyUI 的数据通道。
 * 【主流程位置】上游：NodeType 注册表用它声明每个端口的类型；
 *              下游：WorkflowValidator#validateEdges 比较 outPort.type() != inPort.type()
 *              拦截「IMAGE 接 MODEL」这类非法连线。
 * 【课程知识点】纯常量枚举（无字段版）、用类型系统表达领域约束。
 * 【建议读法】对照 NodeType 的端口清单看每个值在哪些端口出现即可，一分钟读完。
 *
 * <p>端口类型。第一版由固定槽位自动连线；显式 edges 只做结构与类型校验（为将来画布预留）。</p>
 */
public enum PortType {
    MODEL,        // 扩散模型（UNET）权重通道
    CLIP,         // 文本编码器通道
    VAE,          // 图像编解码器通道（latent ↔ 像素图）
    CONDITIONING, // 提示词编码后的条件向量
    LATENT,       // 潜空间张量（当前用户节点未直接暴露，为扩展预留）
    IMAGE,        // 像素图（ComfyUI 的 IMAGE 张量）
    TEXT,         // 纯文本（预留）
    INT,          // 整数参数（预留）
    FLOAT         // 浮点参数（预留）
}