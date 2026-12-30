package animlite.workflow;

import animlite.model.GenParams;
import animlite.model.LoraSpec;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;

/**
 * ═══ 模块 7 · 节点工作流编译 ═══
 *
 * 【一句话】一次编译的运行时上下文：装着本次出图的提示词、生成参数、模型名等「显式覆盖值」，
 *           编译器按「显式设置 &gt; 节点 params &gt; 内置默认值」三级优先取值。
 * 【主流程位置】上游：ComfyUIBackend（模块 6）把 GenerationRequest 里的提示词/参数/LoRA
 *              灌进本类（fromGenParams + 各 setter），再连同 WorkflowGraph 交给 WorkflowCompiler；
 *              WorkflowValidator#validate(graph, ctx) 也用它做带上下文的完整校验。
 * 【课程知识点】Builder 风格链式 setter（返回 this）、包装类型 null 语义（null=未设置→回落默认）、
 *              防御式拷贝 + 不可变列表、ThreadLocalRandom 线程本地随机数。
 * 【建议读法】先看字段区（为什么全是包装类型）→ fromGenParams（表单参数怎么进来）
 *              → 任选一组 set/get/hasXxxOverride（三件套套路，全部同构）
 *              → effectiveSeed（负 seed 随机化）→ setLoras（null/空列表/非空的三态语义）。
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

    // ── 内置默认值（第三优先级兜底）：与 Anima turbo 底模的推荐参数对齐 ──
    public static final int DEFAULT_WIDTH = 832;                    // 竖构图宽
    public static final int DEFAULT_HEIGHT = 1216;                  // 竖构图高（832x1216 ≈ SDXL 推荐像素量）
    public static final int DEFAULT_STEPS = 10;                     // turbo 模型少步数即可出图
    public static final double DEFAULT_CFG = 1.0;                   // turbo 模型低 CFG
    public static final long DEFAULT_SEED = -1L;                    // -1 是「随机」哨兵值，不是真实种子
    public static final String DEFAULT_SAMPLER = "er_sde";          // ComfyUI 采样器名
    public static final String DEFAULT_SCHEDULER = "simple";        // 噪声调度器名
    public static final String DEFAULT_CLIP_TYPE = "stable_diffusion"; // CLIPLoader 的 type 参数
    public static final double DEFAULT_DENOISE = 0.55;              // img2img 重绘幅度

    // ── 覆盖值字段：故意全用包装类型/引用类型，null = 「本次没显式设置」。──
    // 编译器据此区分三态：有值→用它；null→看节点 params；节点也没配→getXxx() 回落上面的默认常量。
    private String positive;            // 正面提示词覆盖（来自模块 4 编排结果）
    private String negative;            // 负面提示词覆盖
    private Integer width;              // 以下生成参数五件套：null 时 getter 给默认值
    private Integer height;
    private Integer steps;
    private Double cfg;
    private Long seed;                  // long：种子可达 10 位数，int 装不下
    private String sampler;
    private String scheduler;
    private List<LoraSpec> loras;       // LoRA 覆盖：null=不覆盖 / 空列表=明确不挂 / 非空=用这份
    private String unetName;            // 以下模型名无默认值：必须由后端按本地扫描结果显式注入
    private String clipName;
    private String clipType;            // 例外：clipType 有默认（stable_diffusion）
    private String vaeName;
    private String imageName;           // img2img 的输入图（ComfyUI input 目录里的文件名）
    private Double denoise;             // img2img 重绘幅度
    private String upscaleModelName;    // 放大模型名（upscale_model 节点用）
    private String detectorModelName;   // 检测模型名（adetailer 节点用）
    private String filenamePrefix;      // save_image 的文件名前缀

    /** 空上下文：所有字段未设置，取值全靠节点 params 和默认值（校验器的探针就从一个空上下文起步）。 */
    public CompileContext() {
    }

    /** 从表单的 GenParams 复制生成参数（全部作为显式覆盖）；seed 为负时由编译器随机化。 */
    public static CompileContext fromGenParams(GenParams params) {
        Objects.requireNonNull(params, "params"); // 编程错误立刻 NPE，消息带参数名方便定位
        // 链式 setter：每个 set 返回 this，一行连缀读完五份覆盖。
        return new CompileContext()
            .setWidth(params.getWidth())
            .setHeight(params.getHeight())
            .setSteps(params.getSteps())
            .setCfg(params.getCfg())
            .setSeed(params.getSeed());
    }

    // ---------------------------------------------------------------- 提示词
    // 三件套套路（下面每组参数都一样）：
    //   setXxx(v) 记录覆盖并返回 this；getXxx() 未设置时回落默认；hasXxxOverride() 告诉编译器
    //   「要不要压过节点 params」——注意 getPositive/getNegative 例外：无默认值，未设置返回 null。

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
        this.width = width; // 自动装箱成 Integer：从此「已显式设置」
        return this;
    }

    public int getWidth() {
        return width == null ? DEFAULT_WIDTH : width; // null 回落默认；非 null 自动拆箱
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
        return seed == null ? DEFAULT_SEED : seed; // 未设置时返回 -1（随机哨兵），不是具体数字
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
        return value >= 0 ? value : randomSeed(); // 负数（含默认 -1）都视为「随机」
    }

    /** 包内可见的随机种子工具：ThreadLocalRandom 每线程独立实例，多线程队列并发编译也不抢锁。 */
    static long randomSeed() {
        return ThreadLocalRandom.current().nextLong(1_000_000_000L); // nextLong(bound)：[0, bound) 均匀分布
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
        // 防御式两步：new ArrayList 拷贝隔断外部引用，再包 unmodifiableList 禁止调用方拿到后偷改。
        this.loras = loras == null ? null : Collections.unmodifiableList(new ArrayList<>(loras));
        return this;
    }

    public List<LoraSpec> getLoras() {
        return loras == null ? List.of() : loras; // 未覆盖时给空列表（区别于 hasLorasOverride 的 null 判断）
    }

    public boolean hasLorasOverride() {
        return loras != null; // 空列表也算覆盖：用户明确说了「这次不挂 LoRA」
    }

    // ---------------------------------------------------------------- 模型名（无默认值，必须显式给）
    // 这一组 getter 不做默认值回落：模型文件因人而异，瞎给默认名会让 ComfyUI 报「模型不存在」，
    // 不如让编译器在缺失时抛中文 WorkflowException（见类 javadoc）。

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
        return clipType == null ? DEFAULT_CLIP_TYPE : clipType; // 唯一有默认的「模型侧」字段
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
    // 同样是 set/get/has 三件套；imageName/upscaleModelName/detectorModelName/filenamePrefix
    // 无默认值（未设置返回 null，编译器再看节点 params），denoise 有默认 0.55。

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