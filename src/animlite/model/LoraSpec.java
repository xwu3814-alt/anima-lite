package animlite.model;

/** 一条 LoRA 引用：名字用 ComfyUI 里显示的相对路径，强度一般 0.6-1.0。 */
public class LoraSpec {

    private final String name;
    private final double strength;

    public LoraSpec(String name, double strength) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("LoRA 名字不能为空");
        }
        this.name = name.trim();
        this.strength = strength;
    }

    public String getName() {
        return name;
    }

    public double getStrength() {
        return strength;
    }

    @Override
    public String toString() {
        return name + "@" + strength;
    }
}
