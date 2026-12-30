package animlite.workflow;

import java.util.List;

/**
 * ═══ 模块 7 · 节点工作流编译 ═══
 *
 * 【一句话】节点类型注册表：10 种用户可摆放的节点在这里登记——类型 id、中文名、
 *           在出图链里的角色、输入/输出端口清单，是整张图的「词汇表」。
 * 【主流程位置】上游：WorkflowNode 构造时 find() 把字符串 type 解析成枚举；
 *              下游：WorkflowValidator 按 Role 检查起始/输出节点数量与端口匹配，
 *              WorkflowCompiler 按类型分发到各自的编译分支。
 * 【课程知识点】枚举带字段与方法（不止常量）、嵌套枚举 Role、record（Java 16+ 不可变数据载体）、
 *              List.of 不可变列表、线性查找注册表模式。
 * 【建议读法】先扫一遍 10 个枚举常量的端口定义（每种节点吃什么吐什么）→ Role/Port 两个嵌套类型
 *              → find()/fromId()（宽容版 vs 严格版查找）→ findInput/findOutput（校验器查端口用）。
 *
 * <p>节点图里的 {@code type} 存的是 {@link #getId()}（如 prompt_positive）；
 * 10 个类型全部在这里登记。AnimaBase（UNETLoader/CLIPLoader/VAELoader/CFGZeroStar）
 * 是编译器的隐式节点，不是用户节点类型。</p>
 */
public enum NodeType {

    // ── 10 个类型的登记格式：id、中文名、角色、输入端口列表、输出端口列表。──
    // 端口 = 名字 + PortType；List.of(...) 生成不可变列表，注册表建好后谁也改不了。
    // 提示词类：吃 CLIP（文本编码器），吐 CONDITIONING（编码后的条件向量）。
    PROMPT_POSITIVE("prompt_positive", "正面提示词", Role.PROMPT,
        List.of(new Port("clip", PortType.CLIP)),
        List.of(new Port("conditioning", PortType.CONDITIONING))),
    PROMPT_NEGATIVE("prompt_negative", "负面提示词", Role.PROMPT,
        List.of(new Port("clip", PortType.CLIP)),
        List.of(new Port("conditioning", PortType.CONDITIONING))),
    // LoRA 加载器：model/clip 进 → model/clip 出（在原模型上叠加 LoRA 权重后透传，可串联多个）。
    LORA_LOADER("lora_loader", "加载 LoRA", Role.LORA,
        List.of(new Port("model", PortType.MODEL), new Port("clip", PortType.CLIP)),
        List.of(new Port("model", PortType.MODEL), new Port("clip", PortType.CLIP))),
    // 起始节点二选一：吃 model + 正负 conditioning + vae，吐 latent 解码后的 image。
    TXT2IMG("txt2img", "文生图（起始节点）", Role.STARTER,
        List.of(new Port("model", PortType.MODEL),
            new Port("positive", PortType.CONDITIONING),
            new Port("negative", PortType.CONDITIONING),
            new Port("vae", PortType.VAE)),
        List.of(new Port("image", PortType.IMAGE))),
    IMG2IMG("img2img", "图生图（起始节点）", Role.STARTER,
        List.of(new Port("model", PortType.MODEL),
            new Port("positive", PortType.CONDITIONING),
            new Port("negative", PortType.CONDITIONING),
            new Port("vae", PortType.VAE)),
        List.of(new Port("image", PortType.IMAGE))),
    // 细节修复：端口最多的节点——除了 image 还要整套模型/编码器/条件（内部要重新采样脸部等区域）。
    ADETAILER("adetailer", "细节修复（ADetailer / FaceDetailer）", Role.DETAILER,
        List.of(new Port("image", PortType.IMAGE),
            new Port("model", PortType.MODEL),
            new Port("clip", PortType.CLIP),
            new Port("vae", PortType.VAE),
            new Port("positive", PortType.CONDITIONING),
            new Port("negative", PortType.CONDITIONING)),
        List.of(new Port("image", PortType.IMAGE))),
    // SD 放大：image 进 image 出（放大模型放大 + 分块低降噪重绘补细节，编译为 UltimateSDUpscale）。
    UPSCALE_MODEL("upscale_model", "SD 放大（UltimateSDUpscale）", Role.UPSCALE,
        List.of(new Port("image", PortType.IMAGE)),
        List.of(new Port("image", PortType.IMAGE))),
    // 终点（SINK）：只吃不吐——预览/保存是流水线末端，没有输出端口。
    PREVIEW_IMAGE("preview_image", "预览图片", Role.SINK,
        List.of(new Port("image", PortType.IMAGE)),
        List.of()),
    SAVE_IMAGE("save_image", "保存图片", Role.SINK,
        List.of(new Port("image", PortType.IMAGE)),
        List.of()),
    // 对比合成：source（原图）+ result（成图）两张进，拼好的对比图出；产物仍需接 SINK 才能落地。
    COMPARE_IMAGE("compare_image", "对比合成（ComfyUI · CR Simple Image Compare）", Role.COMPARE,
        List.of(new Port("source", PortType.IMAGE), new Port("result", PortType.IMAGE)),
        List.of(new Port("image", PortType.IMAGE)));

    /** 节点在出图链里的角色。 */
    public enum Role {
        // 校验器按角色定规则：STARTER 必须恰一个、SINK 至少一个、其余固定槽位每类至多一个。
        PROMPT, LORA, STARTER, DETAILER, UPSCALE, COMPARE, SINK
    }

    /** 一个端口：名字 + 数据类型。 */
    public record Port(String name, PortType type) {
        // record 自动生成构造器/访问器 name()/type()/equals/hashCode：端口是不可变值对象，天然适合 record。
    }

    // ── 每个枚举常量的五份登记数据（构造后只读）──
    private final String id;           // JSON 里 type 字段的取值（全小写下划线风格）
    private final String displayName;  // 界面显示的中文名
    private final Role role;           // 出图链角色（校验规则的分组依据）
    private final List<Port> inputs;   // 输入端口（不可变）
    private final List<Port> outputs;  // 输出端口（不可变；SINK 为空列表）

    /** 枚举构造器（隐式 private）：JVM 创建常量时逐个调用，把登记数据存进 final 字段。 */
    NodeType(String id, String displayName, Role role, List<Port> inputs, List<Port> outputs) {
        this.id = id;
        this.displayName = displayName;
        this.role = role;
        this.inputs = inputs;
        this.outputs = outputs;
    }

    // ── 五个登记字段的只读 getter 一组（枚举无 setter，注册表天生不可变）。──

    public String getId() {
        return id;
    }

    public String getDisplayName() {
        return displayName;
    }

    public Role getRole() {
        return role;
    }

    public List<Port> getInputs() {
        return inputs;
    }

    public List<Port> getOutputs() {
        return outputs;
    }

    /** 是否终点节点（预览/保存）：校验器用它数「有没有输出」。 */
    public boolean isSink() {
        return role == Role.SINK;
    }

    /** 是否起始节点（txt2img/img2img）：校验器用它检查「恰好一个起点」。 */
    public boolean isStarter() {
        return role == Role.STARTER;
    }

    /** 按类型 id 查（不区分大小写不要；id 固定小写）；未知返回 null。 */
    public static NodeType find(String typeId) {
        if (typeId == null) {
            return null;
        }
        // values() 返回全部枚举常量；10 个元素线性扫即可，无需建静态 Map（简单优先）。
        for (NodeType type : values()) {
            if (type.id.equals(typeId)) { // 精确 equals：大小写敏感，"TXT2IMG" 不算合法 id
                return type;
            }
        }
        return null;
    }

    /**
     * find 的严格版：查不到直接抛中文 WorkflowException（空 id 报「（空）」）。
     * 调用方需要「必须是已知类型」时用这个；加载阶段想容错则用 find。
     */
    public static NodeType fromId(String typeId) throws WorkflowException {
        NodeType type = find(typeId);
        if (type == null) {
            throw new WorkflowException("未知节点类型：" + (typeId == null || typeId.isBlank() ? "（空）" : typeId));
        }
        return type;
    }

    /** 按名字查本类型的输入端口；没有该端口返回 null（校验器据此报「没有输入端口 X」）。 */
    public Port findInput(String name) {
        return findPort(inputs, name);
    }

    /** 按名字查本类型的输出端口；同 findInput，方向相反。 */
    public Port findOutput(String name) {
        return findPort(outputs, name);
    }

    /** findInput/findOutput 的公共实现：null 名字直接返回 null，其余线性比对端口名。 */
    private static Port findPort(List<Port> ports, String name) {
        if (name == null) {
            return null;
        }
        for (Port port : ports) {
            if (port.name().equals(name)) { // record 的访问器是 name() 而不是 getName()
                return port;
            }
        }
        return null;
    }
}
