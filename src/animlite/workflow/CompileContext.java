package animlite.workflow;

import animlite.model.GenParams;
import animlite.model.LoraSpec;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 一次编译的运行时上下文。
 *
 * <p><b>取值优先级</b>（仅对节点里也能配的字段）：本类显式设置的值 &gt; 启用节点 params &gt;
 * 内置默认值。模型名（unetName / clipName / vaeName）与 clipType 只从本类取，
 * 缺失或空白直接抛 {@link WorkflowException}，绝不输出占位符。</p>
 *
 * <p>内置默认值：832x1216、steps=10、cfg=1.0、seed=-1（随机）、sampler=er_sde、
 * scheduler=simple、img2img denoise=0.55；clipType 默认 stable_diffusion（沿用旧后端）。
 * 所有 setter 都返回 this，可链式调用。</p>
 */
public final class CompileContext {

    public static final int DEFAULT_WIDTH = 832;
    public static final int DEFAULT_HEIGHT = 1216;
    public static final int DEFAULT_STEPS = 10;
    public static final double DEFAULT_CFG = 1.0;
    public static final long DEFAULT_SEED = -1L;
    public static final String DEFAULT_SAMPLER = "er_sde";
    public static final String DEFAULT_SCHEDULER = "simple";
    public static final String DEFAULT_CLIP_TYPE = "stable_diffusion";
    public static final double DEFAULT_DENOISE = 0.55;

    private String positive;
    private String negative;
    private Integer width;
    private Integer height;
    private Integer steps;
    private Double cfg;
    private Long seed;
    private String sampler;
    private String scheduler;
    private List<LoraSpec> loras;
    private String unetName;
    private String clipName;
    private String clipType;
    private String vaeName;
    private String imageName;
    private Double denoise;
    private String upscaleModelName;
    private String detectorModelName;
    private String filenamePrefix;

    public CompileContext() {
    }

    /** 从表单的 GenParams 复制生成参数（全部作为显式覆盖）；seed 为负时由编译器随机化。 */
    public static CompileContext fromGenParams(GenParams params) {
        Objects.requireNonNull(params, "params");
        return new CompileContext()
            .setWidth(params.getWidth())
            .setHeight(params.getHeight())
            .setSteps(params.getSteps())
            .setCfg(params.getCfg())
            .setSeed(params.getSeed());
    }

    // ---------------------------------------------------------------- 提示词

    public CompileContext setPositive(String positive) {
        this.positive = positive;
        return this;
    }

    public CompileContext setNegative(String negative) {
        this.negative = negative;
        return this;
    }

    /** 未显式设置时返回 null（编译器改用 prompt_positive 节点的 text）。 */
    public String getPositive() {
        return positive;
    }

    public boolean hasPositiveOverride() {
        return positive != null;
    }

    public String getNegative() {
        return negative;
    }

    public boolean hasNegativeOverride() {
        return negative != null;
    }

    // ---------------------------------------------------------------- 生成参数

    public CompileContext setWidth(int width) {
        this.width = width;
        return this;
    }

    public int getWidth() {
        return width == null ? DEFAULT_WIDTH : width;
    }

    public boolean hasWidthOverride() {
        return width != null;
    }

    public CompileContext setHeight(int height) {
        this.height = height;
        return this;
    }

    public int getHeight() {
        return height == null ? DEFAULT_HEIGHT : height;
    }

    public boolean hasHeightOverride() {
        return height != null;
    }

    public CompileContext setSteps(int steps) {
        this.steps = steps;
        return this;
    }

    public int getSteps() {
        return steps == null ? DEFAULT_STEPS : steps;
    }

    public boolean hasStepsOverride() {
        return steps != null;
    }

    public CompileContext setCfg(double cfg) {
        this.cfg = cfg;
        return this;
    }

    public double getCfg() {
        return cfg == null ? DEFAULT_CFG : cfg;
    }

    public boolean hasCfgOverride() {
        return cfg != null;
    }

    public CompileContext setSeed(long seed) {
        this.seed = seed;
        return this;
    }

    public long getSeed() {
        return seed == null ? DEFAULT_SEED : seed;
    }

    public boolean hasSeedOverride() {
        return seed != null;
    }

    /**
     * 实际提交种子：seed &gt;= 0 原样使用；seed &lt; 0 时在 [0, 1_000_000_000) 里随机取一个
     * （与 {@link GenParams#effectiveSeed()} 的区间一致）。每次调用都会重新随机。
     */
    public long effectiveSeed() {
        long value = getSeed();
        return value >= 0 ? value : randomSeed();
    }

    static long randomSeed() {
        return ThreadLocalRandom.current().nextLong(1_000_000_000L);
    }

    public CompileContext setSampler(String sampler) {
        this.sampler = sampler;
        return this;
    }

    /** setSampler 的别名。 */
    public CompileContext setSamplerName(String sampler) {
        return setSampler(sampler);
    }

    public String getSampler() {
        return sampler == null ? DEFAULT_SAMPLER : sampler;
    }

    public String getSamplerName() {
        return getSampler();
    }

    public boolean hasSamplerOverride() {
        return sampler != null;
    }

    public CompileContext setScheduler(String scheduler) {
        this.scheduler = scheduler;
        return this;
    }

    public String getScheduler() {
        return scheduler == null ? DEFAULT_SCHEDULER : scheduler;
    }

    public boolean hasSchedulerOverride() {
        return scheduler != null;
    }

    // ---------------------------------------------------------------- LoRA

    /** 传非 null 的列表会覆盖 lora_loader 节点里的 loras；传空列表表示本次不挂 LoRA，传 null 取消覆盖。 */
    public CompileContext setLoras(List<LoraSpec> loras) {
        this.loras = loras == null ? null : Collections.unmodifiableList(new ArrayList<>(loras));
        return this;
    }

    public List<LoraSpec> getLoras() {
        return loras == null ? List.of() : loras;
    }

    public boolean hasLorasOverride() {
        return loras != null;
    }

    // ---------------------------------------------------------------- 模型名（无默认值，必须显式给）

    public CompileContext setUnetName(String unetName) {
        this.unetName = unetName;
        return this;
    }

    public String getUnetName() {
        return unetName;
    }

    public CompileContext setClipName(String clipName) {
        this.clipName = clipName;
        return this;
    }

    public String getClipName() {
        return clipName;
    }

    public CompileContext setClipType(String clipType) {
        this.clipType = clipType;
        return this;
    }

    public String getClipType() {
        return clipType == null ? DEFAULT_CLIP_TYPE : clipType;
    }

    public boolean hasClipTypeOverride() {
        return clipType != null;
    }

    public CompileContext setVaeName(String vaeName) {
        this.vaeName = vaeName;
        return this;
    }

    public String getVaeName() {
        return vaeName;
    }

    // ---------------------------------------------------------------- 扩展节点（img2img / upscale / adetailer / save）

    public CompileContext setImageName(String imageName) {
        this.imageName = imageName;
        return this;
    }

    public String getImageName() {
        return imageName;
    }

    public boolean hasImageNameOverride() {
        return imageName != null;
    }

    public CompileContext setDenoise(double denoise) {
        this.denoise = denoise;
        return this;
    }

    public double getDenoise() {
        return denoise == null ? DEFAULT_DENOISE : denoise;
    }

    public boolean hasDenoiseOverride() {
        return denoise != null;
    }

    public CompileContext setUpscaleModelName(String upscaleModelName) {
        this.upscaleModelName = upscaleModelName;
        return this;
    }

    public String getUpscaleModelName() {
        return upscaleModelName;
    }

    public boolean hasUpscaleModelNameOverride() {
        return upscaleModelName != null;
    }

    public CompileContext setDetectorModelName(String detectorModelName) {
        this.detectorModelName = detectorModelName;
        return this;
    }

    public String getDetectorModelName() {
        return detectorModelName;
    }

    public boolean hasDetectorModelNameOverride() {
        return detectorModelName != null;
    }

    public CompileContext setFilenamePrefix(String filenamePrefix) {
        this.filenamePrefix = filenamePrefix;
        return this;
    }

    public String getFilenamePrefix() {
        return filenamePrefix;
    }

    public boolean hasFilenamePrefixOverride() {
        return filenamePrefix != null;
    }
}
