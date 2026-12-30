package animlite.workflow;

import animlite.model.LoraSpec;
import animlite.util.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ═══ 模块 7 · 节点工作流编译 ═══
 *
 * 【一句话】把 {@link WorkflowGraph}（人能读懂的节点图）编译成 ComfyUI API JSON
 *           （{@code Map<节点 id, {class_type, inputs}>}），交给 ComfyUIBackend 提交。
 * 【主流程位置】上游：ComfyUIBackend#compileRequest（模块 6）把 GenerationRequest 灌进
 *              CompileContext，连同 Main 启动时加载的默认图 data/workflow_defs/anima_default.json
 *              一起调 compile()；下游：产出的 Map 经 toJson 序列化后 POST /prompt 给 ComfyUI。
 *              WorkflowValidator 校验时也复用本类的 resolveForValidation 做「带上下文」检查。
 * 【课程知识点】两阶段编译（resolve 解析校验 → buildApi 生成产物）、内部类当一次编译的工作区、
 *              record 不可变值对象、LinkedHashMap 保序、三级取值优先级、防御式中文报错。
 * 【建议读法】compile()（入口三步）→ Plan.resolve()（按什么顺序解析哪些槽位）
 *              → resolveGeneration()（三级优先级的代表写法，其余 resolveXxx 同构）
 *              → buildApi()（固定线性链怎么一段段拼出来，LoRA 串链是难点）。
 *
 * <p>固定槽位：隐式 AnimaBase（UNETLoader→[LoraLoader 链]→CFGZeroStar；CLIPLoader→[LoraLoader 链]；
 * VAELoader）→ 提示词 CLIPTextEncode → KSampler → VAEDecode → [FaceDetailer] → [UltimateSDUpscale（SD 放大 + 重绘）]
 * → [CR Simple Image Compare] → 启用的输出节点。preview_image → PreviewImage，save_image → SaveImage；
 * compare_image 编译成 ComfyUI 的 CR Simple Image Compare（并排合成 IMAGE，再接 save/preview）。</p>
 *
 * <p>输入值优先级：CompileContext 显式设置 &gt; 启用节点 params &gt; 默认值；模型名必须由上下文提供，
 * 空白直接抛中文 {@link WorkflowException}。seed &lt; 0 时在 [0, 1_000_000_000) 内随机（同 GenParams.effectiveSeed）。</p>
 */
public final class WorkflowCompiler {

    // ── adetailer 两个枚举型字符串参数的合法值白名单（Set.of 不可变集合，contains O(1)）。──
    // SAM 检测提示方式：告诉分割模型「从哪儿起手找脸」（中心点/横竖线/矩形框/掩码等）。
    private static final Set<String> SAM_DETECTION_HINTS = Set.of(
        "center-1", "horizontal-2", "vertical-2", "rect-4", "diamond-4",
        "mask-area", "mask-points", "mask-point-bbox", "none");
    // SAM 负向提示策略：False=不用 / Small=取小区域 / Outter=取外围（注意是插件原拼写，不是 Outer）。
    private static final Set<String> SAM_MASK_HINT_NEGATIVES = Set.of("False", "Small", "Outter");

    private WorkflowCompiler() {
        // 私有构造：纯静态工具类，不允许被 new（与 Main 同款惯例）。
    }

    /**
     * 默认上下文的快捷写法；模型名未提供时仍会抛中文 WorkflowException。
     * 调用方：只需要结构级验证/演示的场景；真实出图走双参版本（后端必须注入模型名）。
     */
    public static Map<String, Object> compile(WorkflowGraph graph) throws WorkflowException {
        return compile(graph, new CompileContext());
    }

    /**
     * 编译工作流（真正干活的入口）。返回纯 ComfyUI API JSON 结构：{@code Map<节点 id, {class_type, inputs}>}，
     * 可直接用 {@code Json.stringify(compile(...))} 或 {@link #toJson(Map)} 序列化。
     * 调用方：ComfyUIBackend#compileRequest（模块 6）、WorkflowSelfTest 各测试组。
     * 三步：空图拦截 → 结构校验 → Plan 先 resolve（解析+校验全部参数）再 buildApi（拼 JSON）。
     *
     * @param graph 节点图（不能为 null）
     * @param ctx   本次编译的显式覆盖值；null 时按空上下文处理（全靠节点 params + 默认值）
     * @return ComfyUI API JSON 的 Map 形态，key 是编译器分配的节点 id
     * @throws WorkflowException 图为 null、结构不合法、缺必需节点、参数越界、模型名缺失等（消息全中文）
     */
    public static Map<String, Object> compile(WorkflowGraph graph, CompileContext ctx) throws WorkflowException {
        if (graph == null) {
            throw new WorkflowException("工作流为空（graph 为 null）");
        }
        CompileContext realCtx = ctx == null ? new CompileContext() : ctx; // null 容错：换成空上下文而不是 NPE
        WorkflowValidator.validateStructure(graph); // 先查图本身（id 重复/未知类型/环等），再谈参数
        Plan plan = new Plan(graph, realCtx);       // 每次编译新建工作区：Plan 有状态，绝不跨次复用
        plan.resolve();                             // 阶段一：找槽位 + 解析所有最终值（失败在这抛）
        return plan.buildApi();                     // 阶段二：拿解析好的值拼 API JSON（不再做校验）
    }

    /** 序列化编译结果；不传 Map 的便捷入口见 {@link #compileToJson}。调用方：后端提交前转文本。 */
    public static String toJson(Map<String, Object> api) {
        return Json.stringify(api);
    }

    /** 编译并直接返回 ComfyUI API JSON 文本（compile + toJson 一步到位）。 */
    public static String compileToJson(WorkflowGraph graph, CompileContext ctx) throws WorkflowException {
        return toJson(compile(graph, ctx));
    }

    /**
     * 只跑 resolve 不产 JSON：给 WorkflowValidator#validate(graph, ctx) 复用的「带上下文完整校验」。
     * 包内可见（无修饰符）：这是校验器的内部协作口，不对模块外开放。
     */
    static void resolveForValidation(WorkflowGraph graph, CompileContext ctx) throws WorkflowException {
        new Plan(graph, ctx == null ? new CompileContext() : ctx).resolve();
    }

    /**
     * 一条 LoRA 的最终挂载参数：文件名 + MODEL 侧强度 + CLIP 侧强度。
     * record（Java 16+）：自动生成构造器/访问器/equals，天然不可变——解析完就不许再改。
     */
    private record LoraLink(String name, double strengthModel, double strengthClip) {
    }

    /**
     * adetailer（细节修复）节点解析后的全套参数快照。
     * 字段直接给默认值 = 「节点没配时的兜底」；resolveDetailer() 逐项覆盖并校验。
     * 用普通可变类而非 record：三十来个字段逐个经「读参数→回落→校验」赋值，可变字段写起来最直白。
     */
    private static final class DetailerSettings {
        String detector;             // 检测模型文件名（如 bbox/face_yolov8m.pt），必填无默认
        String positiveText;         // 独立正面提示词（null/空白 = 复用主提示词）
        String negativeText;         // 独立负面提示词（同上）
        double denoise = 0.5;        // 局部重绘幅度：比全图 img2img 保守，只微调脸部
        long seed;                   // 未配置时复用主 seed（在 resolveDetailer 里赋）
        int steps;                   // 未配置时复用主 steps
        double cfg;                  // 未配置时复用主 cfg
        String sampler;              // 未配置时复用主 sampler
        String scheduler;            // 未配置时复用主 scheduler
        double guideSize = 512.0;    // 检测区域放大到多大再重绘（太小修不出细节）
        boolean guideSizeFor = true; // guide_size 按 bbox 还是整图算（插件语义，默认 bbox）
        double maxSize = 1024.0;     // 重绘区域尺寸上限
        int feather = 5;             // 掩码边缘羽化像素：让修复区和原图过渡自然
        boolean noiseMask = true;    // 只在掩码区域内加噪（区域外保持原样）
        boolean forceInpaint = true; // 强制走 inpaint 管线
        double bboxThreshold = 0.5;  // 检测框置信度阈值：低于它的框丢弃
        int bboxDilation = 10;       // 检测框向外扩多少像素
        double bboxCropFactor = 3.0; // 裁剪区域 = bbox × 该倍数（带上下文才修得自然）
        String samDetectionHint = "center-1"; // SAM 分割提示方式（白名单见 SAM_DETECTION_HINTS）
        int samDilation = 0;         // SAM 掩码膨胀像素
        double samThreshold = 0.93;  // SAM 掩码置信度阈值
        int samBboxExpansion = 0;    // SAM 前 bbox 再扩张像素
        double samMaskHintThreshold = 0.7;    // 掩码提示阈值
        String samMaskHintUseNegative = "False"; // 负向提示策略（白名单见 SAM_MASK_HINT_NEGATIVES）
        int dropSize = 10;           // 小于该尺寸的检测框直接忽略（噪点框）
        String wildcard = "";        // 通配词（插件高级功能，默认不用）
        int cycle = 1;               // 修复循环次数
    }

    // ---------------------------------------------------------------- 解析 & 校验

    /**
     * 一次编译的工作区：先把启用的节点找出来（固定槽位：正/负提示词、LoRA、起点、
     * 细节修复、放大、预览、保存、对比），再把 CompileContext 里的参数和节点 params
     * 解析成最终值。resolve() 只做解析和校验，不生成 JSON。
     * 「工作区」模式的好处：buildApi 里全是现成字段，不用再碰 graph/ctx，两阶段职责干净。
     */
    private static final class Plan {
        private final WorkflowGraph graph; // 输入的节点图（只读使用）
        private final CompileContext ctx;  // 显式覆盖值（第一优先级来源）

        // ── 固定槽位：每类至多一个启用节点；required 的找不到就抛，optional 的可为 null。──
        private WorkflowNode posNode;      // 正面提示词节点（必需）
        private WorkflowNode negNode;      // 负面提示词节点（必需）
        private WorkflowNode loraNode;     // LoRA 加载器（可选；关闭时 ctx.loras 也不生效）
        private WorkflowNode starterNode;  // 起始节点（txt2img/img2img 二选一，恰一个）
        private NodeType starterType;      // 起点的类型：决定空 latent 还是 LoadImage+VAEEncode
        private WorkflowNode adetailerNode; // 细节修复（可选）
        private WorkflowNode upscaleNode;  // 模型放大（可选）
        private WorkflowNode previewNode;  // 预览输出（可选，但与 save 至少启用一个）
        private WorkflowNode saveNode;     // 保存输出（可选）
        private WorkflowNode compareNode;  // 对比合成（可选）

        // ── 解析后的最终值（resolve 填、buildApi 读；全部已过三级优先级和范围校验）。──
        private String positiveText;
        private String negativeText;
        private int width;
        private int height;
        private int steps;
        private double cfg;
        private long seed;               // 已随机化：负数哨兵在 resolveGeneration 里换成真种子
        private String sampler;
        private String scheduler;
        private int batchSize;
        private List<LoraLink> loras = List.of(); // 默认空列表：buildApi 的 for 循环零次即「不挂 LoRA」
        private String unetName;
        private String clipName;
        private String clipType;
        private String vaeName;
        private String imageName;        // img2img 输入图文件名
        private double denoise;          // txt2img 恒 1.0；img2img 取解析值
        private String upscaleModelName;
        private double upscaleBy;          // 最终放大倍率（原图 × 它；与放大模型自身倍率无关）
        private int upscaleSteps;          // SD 重绘步数（默认 4：turbo 档低步数）
        private double upscaleDenoise;     // SD 重绘降噪（默认 0.14：只补细节，不大改画面）
        private String upscaleModeType;    // 分块模式：Linear / Chess / None
        private int upscaleTileWidth;      // 分块宽（像素）
        private int upscaleTileHeight;     // 分块高（像素）
        private String filenamePrefix;
        private String compareMode;
        private DetailerSettings detailer; // adetailer 启用时才非 null

        Plan(WorkflowGraph graph, CompileContext ctx) {
            this.graph = graph;
            this.ctx = ctx;
        }

        /**
         * 解析顺序（越靠前越基础）：
         *   找固定槽位 → 提示词 → 生成参数 → LoRA 链 → 模型名 → 起点附加项
         *   → 放大 → 细节修复 → 文件名前缀 → 对比模式。
         * 每一步都可能抛中文 WorkflowException（缺节点 / 值越界 / 缺模型名）。
         * 顺序有讲究：detailer 要复用主 seed/steps/cfg，所以必须排在 resolveGeneration 之后；
         * compare 要判断有没有「前后差异」，所以排在 adetailer/upscale 槽位确定之后。
         */
        void resolve() throws WorkflowException {
            // ── 第 1 步：认领固定槽位（谁启用了、每类是不是只有一个）──
            posNode = required(NodeType.PROMPT_POSITIVE);
            negNode = required(NodeType.PROMPT_NEGATIVE);
            loraNode = optional(NodeType.LORA_LOADER);
            starterNode = starter();               // 起点特殊：两种类型合起来数，恰好一个
            starterType = starterNode.getType();
            adetailerNode = optional(NodeType.ADETAILER);
            upscaleNode = optional(NodeType.UPSCALE_MODEL);
            previewNode = optional(NodeType.PREVIEW_IMAGE);
            saveNode = optional(NodeType.SAVE_IMAGE);
            compareNode = optional(NodeType.COMPARE_IMAGE);

            // ── 第 2 步：按依赖顺序解析各槽位的最终参数 ──
            resolvePrompts();
            resolveGeneration();
            resolveLoras();
            resolveModels();
            resolveStarterExtras();
            // 可选节点只在启用时解析：关闭的节点即使参数是垃圾也不报错（用户临时关掉某环节的语义）。
            if (upscaleNode != null) {
                resolveUpscale();
            }
            if (adetailerNode != null) {
                detailer = resolveDetailer();
            }
            if (saveNode != null) {
                resolveFilenamePrefix();
            }
            if (compareNode != null) {
                resolveCompareMode();
            }
        }

        // ------------------------------------------------------------ 固定槽位找节点

        /** 必需槽位：找不到启用节点就抛中文错误（带类型 id 和中文名，用户能对着界面找）。 */
        private WorkflowNode required(NodeType type) throws WorkflowException {
            WorkflowNode node = optional(type);
            if (node == null) {
                throw new WorkflowException("缺少启用的 " + type.getId() + " 节点（" + type.getDisplayName() + "）");
            }
            return node;
        }

        /**
         * 可选槽位：返回唯一启用的该类节点；没有返回 null；多于一个抛错。
         * 「第一版固定槽位」= 不做通用图拓扑排序，每类节点只认一个，编译顺序写死（简单可靠）。
         */
        private WorkflowNode optional(NodeType type) throws WorkflowException {
            List<WorkflowNode> list = graph.nodesOfType(type, true); // true = 只看启用的
            if (list.size() > 1) {
                throw new WorkflowException("第一版固定槽位只允许启用一个 " + type.getId() + " 节点");
            }
            return list.isEmpty() ? null : list.get(0);
        }

        /**
         * 找起始节点：txt2img 和 img2img 是同一角色的两种实现，合并计数后必须恰好一个。
         * 拷进新 ArrayList 再 addAll：nodesOfType 返回的列表不动它（防副作用）。
         */
        private WorkflowNode starter() throws WorkflowException {
            List<WorkflowNode> list = new ArrayList<>(graph.nodesOfType(NodeType.TXT2IMG, true));
            list.addAll(graph.nodesOfType(NodeType.IMG2IMG, true));
            if (list.size() != 1) {
                // 三元拼两种文案：0 个说「缺少」，2 个说「只允许一个」——都比笼统的「数量错误」好定位。
                throw new WorkflowException(list.isEmpty()
                    ? "缺少起始节点：请启用一个 txt2img（文生图）或 img2img（图生图）节点"
                    : "第一版只允许启用一个起始节点（txt2img 或 img2img）");
            }
            return list.get(0);
        }

        // ------------------------------------------------------------ 提示词、生成参数、LoRA

        /**
         * 解析正/负提示词：ctx 显式覆盖 > 节点 text 参数。
         * 正面是出图的最低要求，空白直接抛；负面允许缺省（归一成空串，编码成「无负面条件」）。
         */
        private void resolvePrompts() throws WorkflowException {
            positiveText = ctx.hasPositiveOverride() ? ctx.getPositive() : posNode.optStringParam("text");
            if (positiveText == null || positiveText.isBlank()) {
                throw new WorkflowException("正面提示词不能为空：请填写 prompt_positive 节点的 text，或设置 CompileContext.positive");
            }
            String negative = ctx.hasNegativeOverride() ? ctx.getNegative() : negNode.optStringParam("text");
            negativeText = negative == null ? "" : negative; // null → ""：CLIPTextEncode 的 text 不接受 null
        }

        /**
         * 解析生成参数八件套（宽高/步数/CFG/seed/采样器/调度器/批次）。
         * 每项都是同一个三级套路：ctx.hasXxxOverride() ? ctx 值 : (节点值 == null ? 默认常量 : 节点值)，
         * 拿到最终值立刻做范围校验——错误在编译期报中文，而不是提交后 ComfyUI 报英文。
         */
        private void resolveGeneration() throws WorkflowException {
            // 宽：8 的倍数是 latent 空间硬约束（VAE 下采样 8 倍），16–16384 是合理区间。
            Integer nodeWidth = starterNode.optIntParam("width");
            width = ctx.hasWidthOverride() ? ctx.getWidth()
                : (nodeWidth == null ? CompileContext.DEFAULT_WIDTH : nodeWidth);
            if (width < 16 || width > 16384 || width % 8 != 0) {
                throw new WorkflowException("生成宽度（width）不合理：" + width
                    + "（必须是 16–16384 之间且为 8 的倍数）");
            }
            // 高：与宽同规则。
            Integer nodeHeight = starterNode.optIntParam("height");
            height = ctx.hasHeightOverride() ? ctx.getHeight()
                : (nodeHeight == null ? CompileContext.DEFAULT_HEIGHT : nodeHeight);
            if (height < 16 || height > 16384 || height % 8 != 0) {
                throw new WorkflowException("生成高度（height）不合理：" + height
                    + "（必须是 16–16384 之间且为 8 的倍数）");
            }
            // 步数：1–100；turbo 底模 10 步即可，上限防手滑输 10000 卡死服务器。
            Integer nodeSteps = starterNode.optIntParam("steps");
            steps = ctx.hasStepsOverride() ? ctx.getSteps()
                : (nodeSteps == null ? CompileContext.DEFAULT_STEPS : nodeSteps);
            if (steps < 1 || steps > 100) {
                throw new WorkflowException("采样步数（steps）不合理：" + steps + "（必须在 1–100 之间）");
            }
            // CFG：0–30。写成 !(cfg >= 0 && cfg <= 30) 而不是 cfg < 0 || cfg > 30：
            // NaN 与任何数比较都是 false，前者能把 NaN 也拦下（后者会放行）。
            Double nodeCfg = starterNode.optDoubleParam("cfg");
            cfg = ctx.hasCfgOverride() ? ctx.getCfg()
                : (nodeCfg == null ? CompileContext.DEFAULT_CFG : nodeCfg);
            if (!(cfg >= 0 && cfg <= 30)) {
                throw new WorkflowException("CFG（cfg）不合理：" + cfg + "（必须在 0–30 之间）");
            }
            // seed：long 装 10 位数；负数是「随机」哨兵，在这里一次性换成 [0,1e9) 的真种子，
            // 之后 buildApi/detailer 拿到的都是确定值（同一次编译内可复现）。
            Long nodeSeed = starterNode.optLongParam("seed");
            long rawSeed = ctx.hasSeedOverride() ? ctx.getSeed()
                : (nodeSeed == null ? CompileContext.DEFAULT_SEED : nodeSeed);
            seed = rawSeed >= 0 ? rawSeed : CompileContext.randomSeed();
            // 采样器：兼容两个键名（sampler / samplerName），trim 后不许空白。
            String nodeSampler = starterNode.optStringParam("sampler", "samplerName");
            sampler = ctx.hasSamplerOverride() ? ctx.getSampler()
                : (nodeSampler == null ? CompileContext.DEFAULT_SAMPLER : nodeSampler);
            if (sampler == null || sampler.isBlank()) {
                throw new WorkflowException("采样器名称（sampler）不能为空");
            }
            sampler = sampler.trim();
            // 调度器：同采样器套路。
            String nodeScheduler = starterNode.optStringParam("scheduler");
            scheduler = ctx.hasSchedulerOverride() ? ctx.getScheduler()
                : (nodeScheduler == null ? CompileContext.DEFAULT_SCHEDULER : nodeScheduler);
            if (scheduler == null || scheduler.isBlank()) {
                throw new WorkflowException("调度器名称（scheduler）不能为空");
            }
            scheduler = scheduler.trim();
            // 批次：只认节点参数（ctx 没有 batchSize 覆盖口），兼容驼峰/下划线两种键名；默认 1。
            Integer nodeBatch = starterNode.optIntParam("batchSize", "batch_size");
            batchSize = nodeBatch == null ? 1 : nodeBatch;
            if (batchSize < 1 || batchSize > 4096) {
                throw new WorkflowException("批次大小（batchSize）不合理：" + batchSize + "（必须在 1–4096 之间）");
            }
        }

        /**
         * 解析 LoRA 链：lora_loader 节点启用是总开关——关闭时即使 ctx.loras 非空也整体忽略。
         * 启用时两条来源二选一：ctx 覆盖（来自角色卡的 LoraSpec）> 节点 params.loras（JSON 数组）。
         * 解析完统一过强度校验，最后 List.copyOf 定格成不可变列表。
         */
        private void resolveLoras() throws WorkflowException {
            List<LoraLink> links = new ArrayList<>();
            if (loraNode != null) { // 节点没启用：links 保持空，后面直接 copyOf(空)
                if (ctx.hasLorasOverride()) {
                    // 来源①：ctx 显式列表（含空列表 = 明确不挂）。index 从 1 数，报错文案给人看。
                    int index = 0;
                    for (LoraSpec spec : ctx.getLoras()) {
                        index++;
                        if (spec == null) {
                            throw new WorkflowException("CompileContext.loras 第 " + index + " 项为空");
                        }
                        String name = requireLoraName(spec.getName(), "CompileContext.loras 第 " + index + " 项");
                        // LoraSpec 只有一个强度：MODEL/CLIP 两侧同值（想分开配走节点 params 的对象形态）。
                        links.add(new LoraLink(name, spec.getStrength(), spec.getStrength()));
                    }
                } else {
                    // 来源②：节点 params.loras，JSON 原生形态（List），逐项交给 parseLoraItem。
                    Object raw = loraNode.getParam("loras");
                    if (raw != null) {
                        if (!(raw instanceof List<?> list)) { // 模式匹配取反：不是数组直接报中文
                            throw new WorkflowException("节点 " + loraNode.getId() + " 的 loras 必须是数组");
                        }
                        int index = 0;
                        for (Object item : list) {
                            index++;
                            links.add(parseLoraItem(item, index));
                        }
                    }
                }
                // 两条来源汇合后统一校验强度（-100–100），错误消息带 LoRA 名方便定位是哪条。
                for (LoraLink link : links) {
                    validateLoraStrength(link);
                }
            }
            loras = List.copyOf(links); // 不可变快照：buildApi 阶段谁也别想再改链
        }

        /** LoRA 名卫兵：null/空白抛中文错误（where 说明出处），合法则 trim 返回。 */
        private String requireLoraName(String value, String where) throws WorkflowException {
            if (value == null || value.isBlank()) {
                throw new WorkflowException(where + " 的 LoRA 名不能为空");
            }
            return value.trim();
        }

        /**
         * 解析节点 params.loras 的一项，支持两种写法：
         *   "xxx.safetensors"                          → 名字字符串，两侧强度默认 1.0
         *   {name, strength?, strengthModel?, strengthClip?} → 对象，可分别配两侧强度
         * 强度回落链：专属键（strengthModel/strengthClip）> 通用键 strength > 1.0。
         */
        private LoraLink parseLoraItem(Object item, int index) throws WorkflowException {
            String where = "节点 " + loraNode.getId() + " 的 loras 第 " + index + " 项"; // 报错定位前缀，下面复用
            if (item instanceof String s) {
                return new LoraLink(requireLoraName(s, where), 1.0, 1.0);
            }
            if (item instanceof Map<?, ?>) {
                Map<String, Object> map = Json.asObject(item); // 泛型擦除下的安全转型工具（Json 提供）
                Object nameRaw = map.get("name");
                if (!(nameRaw instanceof String name)) {
                    throw new WorkflowException(where + " 缺少字符串 name");
                }
                String cleanName = requireLoraName(name, where);
                Double common = optionalMapDouble(map, "strength", where);
                Double model = optionalMapDouble(map, "strengthModel", where);
                Double clip = optionalMapDouble(map, "strengthClip", where);
                // 嵌套三元表达回落链：专属 > 通用 > 1.0（两侧各算各的）。
                double sm = model != null ? model : (common != null ? common : 1.0);
                double sc = clip != null ? clip : (common != null ? common : 1.0);
                return new LoraLink(cleanName, sm, sc);
            }
            // 既不是字符串也不是对象（数字/布尔/数组…）：形态就不对。
            throw new WorkflowException(where + " 必须是 LoRA 名字字符串或 {name, strength} 对象");
        }

        /**
         * 从 Map 里读可选数字：没配返回 null（交给上层回落）；配了就必须是有限数字
         * （Number 直接取，String 容忍手写 JSON 的数字字符串），否则抛中文错误。
         * NaN/Infinity 一律拒绝——进了 API JSON 会让 ComfyUI 解析失败。
         */
        private Double optionalMapDouble(Map<String, Object> map, String key, String where)
            throws WorkflowException {
            Object value = map.get(key);
            if (value == null) {
                return null; // 「没配」不是错误，回落默认由调用方决定
            }
            if (value instanceof Number n) {
                double d = n.doubleValue();
                if (Double.isFinite(d)) {
                    return d;
                }
            } else if (value instanceof String s) {
                try {
                    double d = Double.parseDouble(s.trim());
                    if (Double.isFinite(d)) {
                        return d;
                    }
                } catch (NumberFormatException ignored) {
                    // 统一在下面报中文错误
                }
            }
            // 所有非法路径（类型不对/parse 失败/非有限值）汇到这里，一条消息说清哪个键什么值。
            throw new WorkflowException(where + " 的 " + key + " 不是有效数字：" + value);
        }

        /** 强度范围校验：两侧都必须在 -100–100（负强度=反向作用，是合法玩法；NaN 同样被 ! 写法拦住）。 */
        private void validateLoraStrength(LoraLink link) throws WorkflowException {
            if (!(link.strengthModel() >= -100 && link.strengthModel() <= 100)
                || !(link.strengthClip() >= -100 && link.strengthClip() <= 100)) {
                throw new WorkflowException("LoRA 强度不合理：" + link.name()
                    + "（strengthModel=" + link.strengthModel() + "，strengthClip=" + link.strengthClip()
                    + "；允许 -100–100）");
            }
        }

        /**
         * 解析四个模型侧字段：只认 ctx（本地扫描结果由后端注入），没有节点回退、没有默认值。
         * 理由：模型文件因人而异，瞎给默认名只会让 ComfyUI 报「模型不存在」，不如编译期就拦。
         */
        private void resolveModels() throws WorkflowException {
            unetName = requireName(ctx.getUnetName(), "UNet 模型名（unetName，来自本地扫描）");
            clipName = requireName(ctx.getClipName(), "CLIP 模型名（clipName，来自本地扫描）");
            clipType = requireName(ctx.getClipType(), "CLIP 类型（clipType）"); // getClipType 自带默认 stable_diffusion，一般不缺
            vaeName = requireName(ctx.getVaeName(), "VAE 模型名（vaeName，来自本地扫描）");
        }

        /** 模型名卫兵：null/空白抛中文错误并指路 CompileContext；合法则 trim（防文件名带空格匹配不上）。 */
        private String requireName(String value, String what) throws WorkflowException {
            if (value == null || value.isBlank()) {
                throw new WorkflowException(what + " 不能为空：请通过 CompileContext 设置（不能使用占位符）");
            }
            return value.trim();
        }

        // ------------------------------------------------------------ 扩展节点

        /**
         * 起点附加项：img2img 需要输入图 + 重绘幅度；txt2img 什么都不用（denoise 恒 1.0 = 全量去噪）。
         * imageName 是 ComfyUI input 目录下的文件名（不是本地路径），上传由后端负责。
         */
        private void resolveStarterExtras() throws WorkflowException {
            if (starterType == NodeType.IMG2IMG) {
                String image = ctx.hasImageNameOverride() ? ctx.getImageName()
                    : starterNode.optStringParam("image", "imageName"); // 兼容两个键名
                if (image == null || image.isBlank()) {
                    throw new WorkflowException("图生图缺少输入图片：请设置 img2img 节点的 image（ComfyUI input 下的文件名）"
                        + "或 CompileContext.imageName");
                }
                imageName = image.trim();
                Double nodeDenoise = starterNode.optDoubleParam("denoise");
                denoise = ctx.hasDenoiseOverride() ? ctx.getDenoise()
                    : (nodeDenoise == null ? CompileContext.DEFAULT_DENOISE : nodeDenoise);
                checkRange("图生图 denoise", denoise, 0, 1); // 0=完全保留原图，1=等于重画
            } else {
                denoise = 1.0; // txt2img 从纯噪声起步，语义上就是 denoise=1
            }
        }

        /**
         * 解析 SD 放大（UltimateSDUpscale）参数：模型名 + 倍率 / 步数 / 降噪 / 分块模式 / 分块尺寸。
         * 默认值对齐常用 turbo 配置：放大 2x、4 步、denoise 0.14、Linear 分块；
         * cfg / 采样器 / 调度器不单独配，编译时沿用主采样（与主图同一档 turbo 参数）。
         * 模型名：ctx 覆盖 > 节点 model（兼容三个键名），空白抛中文错误并给示例文件名。
         */
        private void resolveUpscale() throws WorkflowException {
            String model = ctx.hasUpscaleModelNameOverride() ? ctx.getUpscaleModelName()
                : upscaleNode.optStringParam("model", "modelName", "upscaleModel");
            if (model == null || model.isBlank()) {
                throw new WorkflowException("放大模型名为空：请设置 upscale_model 节点的 model"
                    + "（例如 4x-AnimeSharp.safetensors）或 CompileContext.upscaleModelName");
            }
            upscaleModelName = model.trim();

            // ── 倍率 / 步数 / 降噪 / 分块模式：节点 params 可覆盖，缺省用常用 turbo 配置 ──
            Double by = upscaleNode.optDoubleParam("upscaleBy", "by", "upscale_by");
            upscaleBy = by == null ? 2.0 : by;
            checkRange("SD 放大倍率（upscaleBy）", upscaleBy, 0.05, 4.0);
            Integer st = upscaleNode.optIntParam("steps");
            upscaleSteps = st == null ? 4 : st;
            checkIntRange("SD 放大重绘步数（steps）", upscaleSteps, 1, 10000);
            Double dn = upscaleNode.optDoubleParam("denoise");
            upscaleDenoise = dn == null ? 0.14 : dn;
            checkRange("SD 放大重绘降噪（denoise）", upscaleDenoise, 0.0, 1.0);
            String mode = upscaleNode.optStringParam("modeType", "mode_type");
            upscaleModeType = mode == null || mode.isBlank() ? "Linear" : mode.trim();
            if (!upscaleModeType.equals("Linear") && !upscaleModeType.equals("Chess")
                    && !upscaleModeType.equals("None")) {
                throw new WorkflowException("upscale_model 的 modeType 只支持 Linear / Chess / None，当前是："
                    + upscaleModeType);
            }

            // ── 分块尺寸：显式参数优先；缺省按常用 V9 工作流的 min(1536, max(512, 原图边长)) 自动算 ──
            // 原图尺寸只有 txt2img 编译期已知（width/height）；img2img 不知道底图大小，用 guide 512 兜底。
            int guideSize = 512; // 引导尺寸（下限）
            int maxSize = 1536;  // 分块上限
            Integer tw = upscaleNode.optIntParam("tileWidth", "tile_width");
            Integer th = upscaleNode.optIntParam("tileHeight", "tile_height");
            int baseW = starterType == NodeType.TXT2IMG ? width : guideSize;
            int baseH = starterType == NodeType.TXT2IMG ? height : guideSize;
            upscaleTileWidth = tw == null ? Math.min(maxSize, Math.max(guideSize, baseW)) : tw;
            upscaleTileHeight = th == null ? Math.min(maxSize, Math.max(guideSize, baseH)) : th;
            checkIntRange("SD 放大分块宽（tileWidth）", upscaleTileWidth, 64, 8192);
            checkIntRange("SD 放大分块高（tileHeight）", upscaleTileHeight, 64, 8192);
        }

        /**
         * 解析保存文件名前缀：ctx 覆盖 > 节点 filenamePrefix（兼容下划线键）> 兜底 "AnimaLite"。
         * 注意与其他字段不同：null 有兜底，但「显式给了空白」仍报错——用户主动清空视为配置错误。
         */
        private void resolveFilenamePrefix() throws WorkflowException {
            String prefix = ctx.hasFilenamePrefixOverride() ? ctx.getFilenamePrefix()
                : saveNode.optStringParam("filenamePrefix", "filename_prefix");
            if (prefix == null) {
                prefix = "AnimaLite"; // 两边都没配：给项目名做默认前缀
            }
            filenamePrefix = prefix.trim();
            if (filenamePrefix.isEmpty()) {
                throw new WorkflowException("save_image 节点的 filenamePrefix 不能为空");
            }
        }

        /**
         * 解析对比模式并检查「前后差异」前提：
         *   source_vs_result = 原图 vs 结果（只有 img2img 有原图）
         *   before_vs_after  = 处理前 vs 处理后（txt2img 需 adetailer/upscale 制造差异）
         * 纯 txt2img 直出时前后是同一张图，对比无意义，编译期直接拦。
         */
        private void resolveCompareMode() throws WorkflowException {
            String mode = compareNode.optStringParam("mode");
            compareMode = mode == null || mode.isBlank() ? "source_vs_result" : mode.trim(); // 缺省按源图对比
            if (!compareMode.equals("source_vs_result") && !compareMode.equals("before_vs_after")) {
                throw new WorkflowException("compare_image 的 mode 不支持：" + compareMode
                    + "（可选 source_vs_result / before_vs_after）");
            }
            // 对比合成需要“前后两张图”：img2img 有原图；txt2img 需要细节修复 / 放大才有前后差异
            boolean hasBefore = starterType == NodeType.IMG2IMG || adetailerNode != null || upscaleNode != null;
            if (!hasBefore) {
                throw new WorkflowException("compare_image 需要前后差异：请启用 img2img（原图 → 结果），"
                    + "或在 txt2img 链上启用 adetailer / upscale_model 后再开启对比合成");
            }
        }

        /**
         * 解析 adetailer 全套参数（三十来项），套路统一：读节点参数（兼容驼峰/下划线键）
         * → null 回落默认（采样五件套回落主链已解析的值）→ 范围/白名单校验。
         * 只有 detector 是必填无默认；其余全部可缺省。返回填好的 DetailerSettings 快照。
         */
        private DetailerSettings resolveDetailer() throws WorkflowException {
            DetailerSettings d = new DetailerSettings();
            WorkflowNode n = adetailerNode;
            // ── 检测模型（必填）：ctx 覆盖 > 节点 detector（四个候选键名兼容历史写法）──
            String detector = ctx.hasDetectorModelNameOverride() ? ctx.getDetectorModelName()
                : n.optStringParam("detector", "bboxDetector", "bbox_detector", "detectorModel");
            if (detector == null || detector.isBlank()) {
                throw new WorkflowException("adetailer 缺少检测模型：请设置节点 " + n.getId()
                    + " 的 detector（例如 bbox/face_yolov8m.pt）或 CompileContext.detectorModelName");
            }
            d.detector = detector.trim();
            // 独立正/负提示词：可为 null（buildApi 里 null/空白 = 复用主提示词编码）。
            d.positiveText = n.optStringParam("positive");
            d.negativeText = n.optStringParam("negative");

            // ── 采样五件套 + denoise：没配就复用主链的值（保证修复风格与整图一致）──
            Double value = n.optDoubleParam("denoise");
            d.denoise = value == null ? 0.5 : value;
            if (!(d.denoise > 0 && d.denoise <= 1)) { // 注意左开右闭：0 意味着完全不修，无意义
                throw new WorkflowException("adetailer denoise 不合理：" + d.denoise + "（必须大于 0 且不超过 1）");
            }
            Long seedValue = n.optLongParam("seed");
            long rawSeed = seedValue == null ? seed : seedValue; // 回落主 seed（已是随机化后的确定值）
            d.seed = rawSeed >= 0 ? rawSeed : CompileContext.randomSeed(); // 节点显式配负数也随机
            Integer stepsValue = n.optIntParam("steps");
            d.steps = stepsValue == null ? steps : stepsValue;
            checkIntRange("adetailer 采样步数（steps）", d.steps, 1, 100);
            Double cfgValue = n.optDoubleParam("cfg");
            d.cfg = cfgValue == null ? cfg : cfgValue;
            checkRange("adetailer CFG（cfg）", d.cfg, 0, 30);
            String samplerValue = n.optStringParam("sampler", "samplerName");
            d.sampler = samplerValue == null ? sampler : samplerValue.trim();
            if (d.sampler.isEmpty()) {
                throw new WorkflowException("adetailer 采样器名称（sampler）不能为空");
            }
            String schedulerValue = n.optStringParam("scheduler");
            d.scheduler = schedulerValue == null ? scheduler : schedulerValue.trim();
            if (d.scheduler.isEmpty()) {
                throw new WorkflowException("adetailer 调度器名称（scheduler）不能为空");
            }

            // ── 区域尺寸与掩码过渡：guide/max 尺寸、羽化、两个布尔开关 ──
            Double guideSize = n.optDoubleParam("guideSize", "guide_size");
            d.guideSize = guideSize == null ? 512.0 : guideSize;
            checkRange("adetailer guideSize", d.guideSize, 64, 16384);
            Boolean guideSizeFor = n.optBooleanParam("guideSizeFor", "guide_size_for");
            d.guideSizeFor = guideSizeFor == null || guideSizeFor; // null 或非 false 都算 true（缺省开）
            Double maxSize = n.optDoubleParam("maxSize", "max_size");
            d.maxSize = maxSize == null ? 1024.0 : maxSize;
            checkRange("adetailer maxSize", d.maxSize, 64, 16384);
            Integer feather = n.optIntParam("feather");
            d.feather = feather == null ? 5 : feather;
            checkIntRange("adetailer feather", d.feather, 0, 100);
            Boolean noiseMask = n.optBooleanParam("noiseMask", "noise_mask");
            d.noiseMask = noiseMask == null || noiseMask;
            Boolean forceInpaint = n.optBooleanParam("forceInpaint", "force_inpaint");
            d.forceInpaint = forceInpaint == null || forceInpaint;

            // ── bbox 检测框三参数：置信度阈值 / 扩张像素 / 裁剪倍数 ──
            Double bboxThreshold = n.optDoubleParam("bboxThreshold", "bbox_threshold");
            d.bboxThreshold = bboxThreshold == null ? 0.5 : bboxThreshold;
            checkRange("adetailer bboxThreshold", d.bboxThreshold, 0, 1);
            Integer bboxDilation = n.optIntParam("bboxDilation", "bbox_dilation");
            d.bboxDilation = bboxDilation == null ? 10 : bboxDilation;
            checkIntRange("adetailer bboxDilation", d.bboxDilation, -512, 512); // 允许负值 = 向内收缩
            Double bboxCropFactor = n.optDoubleParam("bboxCropFactor", "bbox_crop_factor");
            d.bboxCropFactor = bboxCropFactor == null ? 3.0 : bboxCropFactor;
            checkRange("adetailer bboxCropFactor", d.bboxCropFactor, 1, 10);

            // ── SAM 分割六参数：提示方式/膨胀/阈值/bbox 扩张/掩码提示阈值/负向策略 ──
            String hint = n.optStringParam("samDetectionHint", "sam_detection_hint");
            d.samDetectionHint = hint == null ? "center-1" : hint.trim();
            if (!SAM_DETECTION_HINTS.contains(d.samDetectionHint)) {
                // 错误消息把白名单排序后列出：Set.of 本身无序，sorted 保证提示文案稳定。
                throw new WorkflowException("adetailer samDetectionHint 不支持：" + d.samDetectionHint
                    + "（可选 " + String.join(" / ", SAM_DETECTION_HINTS.stream().sorted().toList()) + "）");
            }
            Integer samDilation = n.optIntParam("samDilation", "sam_dilation");
            d.samDilation = samDilation == null ? 0 : samDilation;
            checkIntRange("adetailer samDilation", d.samDilation, -512, 512);
            Double samThreshold = n.optDoubleParam("samThreshold", "sam_threshold");
            d.samThreshold = samThreshold == null ? 0.93 : samThreshold;
            checkRange("adetailer samThreshold", d.samThreshold, 0, 1);
            Integer samBboxExpansion = n.optIntParam("samBboxExpansion", "sam_bbox_expansion");
            d.samBboxExpansion = samBboxExpansion == null ? 0 : samBboxExpansion;
            checkIntRange("adetailer samBboxExpansion", d.samBboxExpansion, 0, 1000);
            Double samMaskHintThreshold = n.optDoubleParam("samMaskHintThreshold", "sam_mask_hint_threshold");
            d.samMaskHintThreshold = samMaskHintThreshold == null ? 0.7 : samMaskHintThreshold;
            checkRange("adetailer samMaskHintThreshold", d.samMaskHintThreshold, 0, 1);
            String useNegative = n.optStringParam("samMaskHintUseNegative", "sam_mask_hint_use_negative");
            d.samMaskHintUseNegative = useNegative == null ? "False" : useNegative.trim();
            if (!SAM_MASK_HINT_NEGATIVES.contains(d.samMaskHintUseNegative)) {
                throw new WorkflowException("adetailer samMaskHintUseNegative 不支持：" + d.samMaskHintUseNegative
                    + "（可选 False / Small / Outter）");
            }
            // ── 收尾三项：小框过滤 / 通配词 / 循环次数 ──
            Integer dropSize = n.optIntParam("dropSize", "drop_size");
            d.dropSize = dropSize == null ? 10 : dropSize;
            checkIntRange("adetailer dropSize", d.dropSize, 1, 16384);
            String wildcard = n.optStringParam("wildcard");
            d.wildcard = wildcard == null ? "" : wildcard; // 空串而非 null：FaceDetailer 的 wildcard 要字符串
            Integer cycle = n.optIntParam("cycle");
            d.cycle = cycle == null ? 1 : cycle;
            checkIntRange("adetailer cycle", d.cycle, 1, 10);
            return d;
        }

        /** double 范围卫兵（闭区间）；!(v>=min && v<=max) 写法连 NaN 一起拦（NaN 比较恒 false）。 */
        private static void checkRange(String label, double value, double min, double max) throws WorkflowException {
            if (!(value >= min && value <= max)) {
                throw new WorkflowException(label + " 不合理：" + value + "（必须在 " + min + "–" + max + " 之间）");
            }
        }

        /** int 范围卫兵（闭区间）：整数没有 NaN 问题，直接 < / > 判断即可。 */
        private static void checkIntRange(String label, int value, int min, int max) throws WorkflowException {
            if (value < min || value > max) {
                throw new WorkflowException(label + " 不合理：" + value + "（必须在 " + min + "–" + max + " 之间）");
            }
        }

        // ------------------------------------------------------------ 生成 ComfyUI API JSON

        /**
         * 按固定顺序拼出 ComfyUI API JSON：
         *   隐式 AnimaBase（UNETLoader → LoRA 链 → CFGZeroStar；CLIPLoader → LoRA 链；VAELoader）
         *   → 正/负 CLIPTextEncode → 起点（EmptyLatentImage / LoadImage + VAEEncode）
         *   → KSampler → VAEDecode → [FaceDetailer] → [UltimateSDUpscale（SD 放大 + 重绘）]
         *   → [CR Simple Image Compare] → 启用的 SaveImage / PreviewImage。
         * 每个 add(...) 的 key 就是输出 JSON 里的节点 id，inputs 里用 ref(id, slot) 连线。
         * 核心手法：modelSource/clipSource/imageSource 三个「游标」变量记当前链尾，
         * 每接一个可选环节就把游标挪到新节点——下游永远只接游标，不用关心前面挂了几层。
         */
        Map<String, Object> buildApi() {
            Map<String, Object> api = new LinkedHashMap<>(); // 保序：JSON 里节点顺序 = 添加顺序，人读调试友好
            // ── 第 1 步：隐式底座——UNET / 文本编码器 / VAE 三个加载器，不属于用户节点。──
            add(api, "unet", "UNETLoader", inputs(
                "unet_name", unetName, "weight_dtype", "default"));
            add(api, "clip", "CLIPLoader", inputs(
                "clip_name", clipName, "type", clipType, "device", "default"));
            add(api, "vae", "VAELoader", inputs("vae_name", vaeName));

            // ── 第 2 步：LoRA 串链——每个 LoraLoader 接上一个 MODEL / CLIP，最后一个接到 CFGZeroStar 和提示词编码。──
            String modelSource = "unet"; // MODEL 游标：初始指向 UNETLoader
            String clipSource = "clip";  // CLIP 游标：初始指向 CLIPLoader
            int clipSlot = 0;            // CLIP 输出槽号：裸 CLIPLoader 是槽 0，LoraLoader 的 CLIP 输出在槽 1
            for (int i = 0; i < loras.size(); i++) {
                LoraLink link = loras.get(i);
                String id = "lora_" + (i + 1); // 节点 id 从 lora_1 起编号，与列表顺序一致
                add(api, id, "LoraLoader", inputs(
                    "lora_name", link.name(),
                    "strength_model", link.strengthModel(),
                    "strength_clip", link.strengthClip(),
                    "model", ref(modelSource, 0),      // MODEL 恒取上游槽 0
                    "clip", ref(clipSource, clipSlot))); // CLIP 槽号随上游类型变
                modelSource = id; // 游标前移：下一条 LoRA 接本条的输出
                clipSource = id;
                clipSlot = 1;     // 从此上游都是 LoraLoader：CLIP 在槽 1（槽 0 是 MODEL）
            }
            // CFGZeroStar：Anima 底模配套的 CFG 修正节点，恒挂在 MODEL 链末端（无 LoRA 时直接接 UNET）。
            add(api, "cfg_zero", "CFGZeroStar", inputs("model", ref(modelSource, 0)));
            String samplingModel = "cfg_zero"; // 采样用的 MODEL 从此固定：KSampler/FaceDetailer 都接它

            // ── 第 3 步：提示词编码——正/负各一个 CLIPTextEncode，用 LoRA 链最后的 CLIP。──
            String posId = "pos_encode";
            String negId = "neg_encode";
            add(api, posId, "CLIPTextEncode", inputs(
                "text", positiveText, "clip", ref(clipSource, clipSlot)));
            add(api, negId, "CLIPTextEncode", inputs(
                "text", negativeText, "clip", ref(clipSource, clipSlot)));

            // ── 第 4 步：起点二选一——文生图 = 空 latent；图生图 = LoadImage + VAEEncode。──
            String latentSource;
            if (starterType == NodeType.TXT2IMG) {
                add(api, "empty_latent", "EmptyLatentImage", inputs(
                    "width", width, "height", height, "batch_size", batchSize));
                latentSource = "empty_latent";
            } else {
                add(api, "load_image", "LoadImage", inputs("image", imageName));
                add(api, "vae_encode", "VAEEncode", inputs(
                    "pixels", ref("load_image", 0), "vae", ref("vae", 0))); // 像素图 → latent 才能进采样器
                latentSource = "vae_encode";
            }
            // ── 第 5 步：主采样 KSampler——四路输入（模型/正/负/latent）全用 ref 连线。──
            add(api, "ksampler", "KSampler", inputs(
                "seed", seed,
                "steps", steps,
                "cfg", cfg,
                "sampler_name", sampler,
                "scheduler", scheduler,
                "denoise", starterType == NodeType.TXT2IMG ? 1.0 : denoise, // txt2img 恒全量去噪
                "model", ref(samplingModel, 0),
                "positive", ref(posId, 0),
                "negative", ref(negId, 0),
                "latent_image", ref(latentSource, 0)));
            // ── 第 6 步：VAEDecode——latent → 像素图；IMAGE 游标从这里开始往后传。──
            add(api, "vae_decode", "VAEDecode", inputs(
                "samples", ref("ksampler", 0), "vae", ref("vae", 0)));
            String imageSource = "vae_decode";

            // ── 第 7 步（可选）：细节修复 FaceDetailer，接在解码后的图上。──
            if (adetailerNode != null) {
                DetailerSettings d = detailer;
                // 检测器 provider：YOLO 模型单独一个节点，FaceDetailer 的 bbox_detector 接它。
                add(api, "adetailer_detector", "UltralyticsDetectorProvider", inputs(
                    "model_name", d.detector));
                // 独立提示词：配了才新增编码节点，否则复用主正/负编码（少建节点少算一遍 CLIP）。
                String detailPos = posId;
                String detailNeg = negId;
                if (d.positiveText != null && !d.positiveText.isBlank()) {
                    add(api, "adetailer_pos_encode", "CLIPTextEncode", inputs(
                        "text", d.positiveText, "clip", ref(clipSource, clipSlot)));
                    detailPos = "adetailer_pos_encode";
                }
                if (d.negativeText != null && !d.negativeText.isBlank()) {
                    add(api, "adetailer_neg_encode", "CLIPTextEncode", inputs(
                        "text", d.negativeText, "clip", ref(clipSource, clipSlot)));
                    detailNeg = "adetailer_neg_encode";
                }
                // FaceDetailer 输入最多的节点：图像 + 整套模型/编码器/条件 + 三十来个解析好的参数。
                add(api, "adetailer_face_detailer", "FaceDetailer", inputs(
                    "image", ref(imageSource, 0),
                    "model", ref(samplingModel, 0),
                    "clip", ref(clipSource, clipSlot),
                    "vae", ref("vae", 0),
                    "guide_size", d.guideSize,
                    "guide_size_for", d.guideSizeFor,
                    "max_size", d.maxSize,
                    "seed", d.seed,
                    "steps", d.steps,
                    "cfg", d.cfg,
                    "sampler_name", d.sampler,
                    "scheduler", d.scheduler,
                    "positive", ref(detailPos, 0),
                    "negative", ref(detailNeg, 0),
                    "denoise", d.denoise,
                    "feather", d.feather,
                    "noise_mask", d.noiseMask,
                    "force_inpaint", d.forceInpaint,
                    "bbox_threshold", d.bboxThreshold,
                    "bbox_dilation", d.bboxDilation,
                    "bbox_crop_factor", d.bboxCropFactor,
                    "sam_detection_hint", d.samDetectionHint,
                    "sam_dilation", d.samDilation,
                    "sam_threshold", d.samThreshold,
                    "sam_bbox_expansion", d.samBboxExpansion,
                    "sam_mask_hint_threshold", d.samMaskHintThreshold,
                    "sam_mask_hint_use_negative", d.samMaskHintUseNegative,
                    "drop_size", d.dropSize,
                    "bbox_detector", ref("adetailer_detector", 0),
                    "wildcard", d.wildcard,
                    "cycle", d.cycle));
                imageSource = "adetailer_face_detailer"; // IMAGE 游标挪到修复输出（槽 0 = 修复后的图）
            }

            // ── 第 8 步（可选）：SD 放大 + 重绘——UpscaleModelLoader → UltimateSDUpscale。──
            // 先按放大模型放大，再分块做低降噪 SD 重绘补细节（纯 ImageUpscaleWithModel 只放大不重绘）。
            // 默认沿用常用 turbo 配置：2x / 4 步 / denoise 0.14；cfg、采样器、调度器跟随主采样。
            // 分块宽度/高度已按 min(1536, max(512, 原图边长)) 在 resolveUpscale 里算好。
            if (upscaleNode != null) {
                add(api, "upscale_loader", "UpscaleModelLoader", inputs(
                    "model_name", upscaleModelName));
                add(api, "upscale_apply", "UltimateSDUpscale", inputs(
                    "image", ref(imageSource, 0),        // 接当前链尾：VAEDecode 或 FaceDetailer 的输出
                    "model", ref(samplingModel, 0),      // 主模型（CFGZeroStar 之后）：重绘用的就是它
                    "positive", ref(posId, 0),           // 主正向条件
                    "negative", ref(negId, 0),           // 主负向条件
                    "vae", ref("vae", 0),
                    "upscale_by", upscaleBy,
                    "seed", seed,
                    "steps", upscaleSteps,
                    "cfg", cfg,                          // 跟随主采样（turbo 档一般是 1）
                    "sampler_name", sampler,
                    "scheduler", scheduler,
                    "denoise", upscaleDenoise,
                    "upscale_model", ref("upscale_loader", 0),
                    "mode_type", upscaleModeType,
                    "tile_width", upscaleTileWidth,
                    "tile_height", upscaleTileHeight,
                    "mask_blur", 16,                     // 以下为常用 V9 工作流的分块/接缝参数
                    "tile_padding", 64,
                    "seam_fix_mode", "Half Tile + Intersections",
                    "seam_fix_denoise", 0.42,
                    "seam_fix_width", 64,
                    "seam_fix_mask_blur", 16,
                    "seam_fix_padding", 32,
                    "force_uniform_tiles", true,
                    "tiled_decode", false));
                imageSource = "upscale_apply";
            }

            // ── 第 9 步（可选）：对比——两张图合成一张（ComfyUI 原生 ImageCompare 没有 IMAGE 输出，
            // 所以用 Comfyroll 的 CR Simple Image Compare；需要安装该扩展）。──
            if (compareNode != null) {
                // ComfyUI 原生 ImageCompare 只是前端滑杆（不产出可保存的合成图）；
                // 要得到一张可保存/下载的并排图，用 Comfyroll 的 CR Simple Image Compare：
                // 它把两张 IMAGE 合成并输出一个 IMAGE（slot 0），下面的 sink 接合成结果。
                String beforeSource;
                if (starterType == NodeType.IMG2IMG) {
                    beforeSource = "load_image";     // 图生图：原图 vs 最终结果
                } else {
                    beforeSource = "vae_decode";     // 文生图：细节修复 / 放大之前 vs 之后
                }
                // 标签跟着语义走：img2img+source_vs_result 才是 SOURCE/RESULT，其余都是 BEFORE/AFTER。
                boolean sourceMode = starterType == NodeType.IMG2IMG && "source_vs_result".equals(compareMode);
                String labelA = sourceMode ? "SOURCE" : "BEFORE";
                String labelB = sourceMode ? "RESULT" : "AFTER";
                add(api, "compare_side_by_side", "CR Simple Image Compare", inputs(
                    "text1", labelA,
                    "text2", labelB,
                    "footer_height", 100,                    // 以下排版参数写死：课程项目不做界面配置
                    "font_name", "Roboto-Regular.ttf",
                    "font_size", 50,
                    "mode", "dark",
                    "border_thickness", 20,
                    "image1", ref(beforeSource, 0),
                    "image2", ref(imageSource, 0)));
                imageSource = "compare_side_by_side"; // 之后 save/preview 拿到的是并排合成图
            }

            // ── 第 10 步：输出——保存 / 预览都接最后一张图（可能经过放大 / 细节 / 对比）。──
            if (saveNode != null) {
                add(api, "save_image", "SaveImage", inputs(
                    "filename_prefix", filenamePrefix,
                    "images", ref(imageSource, 0)));
            }
            if (previewNode != null) {
                add(api, "preview_image", "PreviewImage", inputs(
                    "images", ref(imageSource, 0)));
            }
            return api;
        }

        /**
         * 往 API Map 里登记一个节点：{class_type, inputs} 两层结构。
         * LinkedHashMap 保证 class_type 排在 inputs 前——与 ComfyUI 导出格式一致，diff 好看。
         */
        private static void add(Map<String, Object> api, String id, String classType,
                                Map<String, Object> inputs) {
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("class_type", classType);
            node.put("inputs", inputs);
            api.put(id, node);
        }

        /**
         * 变长参数拼 inputs Map：调用形如 inputs("k1", v1, "k2", v2)。
         * 步进 2 取键值对；i+1 < length 保证奇数个参数时最后一个落单键被忽略（调用方笔误不炸）。
         */
        private static Map<String, Object> inputs(Object... pairs) {
            Map<String, Object> map = new LinkedHashMap<>(); // 保序：inputs 键顺序与代码书写顺序一致
            for (int i = 0; i + 1 < pairs.length; i += 2) {
                map.put((String) pairs[i], pairs[i + 1]); // 键必须是 String，写错类型这里 ClassCastException
            }
            return map;
        }

        /**
         * ComfyUI 的连线表示法：["上游节点id", 输出槽号] 二元数组。
         * 序列化后就是 JSON 里的 ["unet", 0]；Integer.valueOf 显式装箱确保槽号是数字不是字符串。
         */
        private static List<Object> ref(String id, int slot) {
            return List.of(id, Integer.valueOf(slot));
        }
    }
}
