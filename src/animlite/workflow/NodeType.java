package animlite.workflow;

import java.util.List;

/**
 * 节点类型注册表：类型 id、中文名、角色、输入/输出端口。
 *
 * <p>节点图里的 {@code type} 存的是 {@link #getId()}（如 prompt_positive）；
 * 10 个类型全部在这里登记。AnimaBase（UNETLoader/CLIPLoader/VAELoader/CFGZeroStar）
 * 是编译器的隐式节点，不是用户节点类型。</p>
 */
public enum NodeType {

    PROMPT_POSITIVE("prompt_positive", "正面提示词", Role.PROMPT,
        List.of(new Port("clip", PortType.CLIP)),
        List.of(new Port("conditioning", PortType.CONDITIONING))),
    PROMPT_NEGATIVE("prompt_negative", "负面提示词", Role.PROMPT,
        List.of(new Port("clip", PortType.CLIP)),
        List.of(new Port("conditioning", PortType.CONDITIONING))),
    LORA_LOADER("lora_loader", "加载 LoRA", Role.LORA,
        List.of(new Port("model", PortType.MODEL), new Port("clip", PortType.CLIP)),
        List.of(new Port("model", PortType.MODEL), new Port("clip", PortType.CLIP))),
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
    ADETAILER("adetailer", "细节修复（ADetailer / FaceDetailer）", Role.DETAILER,
        List.of(new Port("image", PortType.IMAGE),
            new Port("model", PortType.MODEL),
            new Port("clip", PortType.CLIP),
            new Port("vae", PortType.VAE),
            new Port("positive", PortType.CONDITIONING),
            new Port("negative", PortType.CONDITIONING)),
        List.of(new Port("image", PortType.IMAGE))),
    UPSCALE_MODEL("upscale_model", "模型放大", Role.UPSCALE,
        List.of(new Port("image", PortType.IMAGE)),
        List.of(new Port("image", PortType.IMAGE))),
    PREVIEW_IMAGE("preview_image", "预览图片", Role.SINK,
        List.of(new Port("image", PortType.IMAGE)),
        List.of()),
    SAVE_IMAGE("save_image", "保存图片", Role.SINK,
        List.of(new Port("image", PortType.IMAGE)),
        List.of()),
    COMPARE_IMAGE("compare_image", "对比合成（ComfyUI · CR Simple Image Compare）", Role.COMPARE,
        List.of(new Port("source", PortType.IMAGE), new Port("result", PortType.IMAGE)),
        List.of(new Port("image", PortType.IMAGE)));

    /** 节点在出图链里的角色。 */
    public enum Role {
        PROMPT, LORA, STARTER, DETAILER, UPSCALE, COMPARE, SINK
    }

    /** 一个端口：名字 + 数据类型。 */
    public record Port(String name, PortType type) {
    }

    private final String id;
    private final String displayName;
    private final Role role;
    private final List<Port> inputs;
    private final List<Port> outputs;

    NodeType(String id, String displayName, Role role, List<Port> inputs, List<Port> outputs) {
        this.id = id;
        this.displayName = displayName;
        this.role = role;
        this.inputs = inputs;
        this.outputs = outputs;
    }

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

    public boolean isSink() {
        return role == Role.SINK;
    }

    public boolean isStarter() {
        return role == Role.STARTER;
    }

    /** 按类型 id 查（不区分大小写不要；id 固定小写）；未知返回 null。 */
    public static NodeType find(String typeId) {
        if (typeId == null) {
            return null;
        }
        for (NodeType type : values()) {
            if (type.id.equals(typeId)) {
                return type;
            }
        }
        return null;
    }

    public static NodeType fromId(String typeId) throws WorkflowException {
        NodeType type = find(typeId);
        if (type == null) {
            throw new WorkflowException("未知节点类型：" + (typeId == null || typeId.isBlank() ? "（空）" : typeId));
        }
        return type;
    }

    public Port findInput(String name) {
        return findPort(inputs, name);
    }

    public Port findOutput(String name) {
        return findPort(outputs, name);
    }

    private static Port findPort(List<Port> ports, String name) {
        if (name == null) {
            return null;
        }
        for (Port port : ports) {
            if (port.name().equals(name)) {
                return port;
            }
        }
        return null;
    }
}
