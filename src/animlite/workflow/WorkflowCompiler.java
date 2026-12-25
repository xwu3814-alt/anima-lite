package animlite.workflow;

import animlite.model.LoraSpec;
import animlite.util.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 把 {@link WorkflowGraph} 编译成 ComfyUI API JSON（Map），交给 ComfyUIBackend 提交。
 *
 * <p>固定槽位：隐式 AnimaBase（UNETLoader→[LoraLoader 链]→CFGZeroStar；CLIPLoader→[LoraLoader 链]；
 * VAELoader）→ 提示词 CLIPTextEncode → KSampler → VAEDecode → [FaceDetailer] → [ImageUpscaleWithModel]
 * → [CR Simple Image Compare] → 启用的输出节点。preview_image → PreviewImage，save_image → SaveImage；
 * compare_image 编译成 ComfyUI 的 CR Simple Image Compare（并排合成 IMAGE，再接 save/preview）。</p>
 *
 * <p>输入值优先级：CompileContext 显式设置 &gt; 启用节点 params &gt; 默认值；模型名必须由上下文提供，
 * 空白直接抛中文 {@link WorkflowException}。seed &lt; 0 时在 [0, 1_000_000_000) 内随机（同 GenParams.effectiveSeed）。</p>
 */
public final class WorkflowCompiler {

    private static final Set<String> SAM_DETECTION_HINTS = Set.of(
        "center-1", "horizontal-2", "vertical-2", "rect-4", "diamond-4",
        "mask-area", "mask-points", "mask-point-bbox", "none");
    private static final Set<String> SAM_MASK_HINT_NEGATIVES = Set.of("False", "Small", "Outter");

    private WorkflowCompiler() {
    }

    /** 默认上下文的快捷写法；模型名未提供时仍会抛中文 WorkflowException。 */
    public static Map<String, Object> compile(WorkflowGraph graph) throws WorkflowException {
        return compile(graph, new CompileContext());
    }

    /**
     * 编译工作流。返回纯 ComfyUI API JSON 结构：{@code Map<节点 id, {class_type, inputs}>}，
     * 可直接用 {@code Json.stringify(compile(...))} 或 {@link #toJson(Map)} 序列化。
     */
    public static Map<String, Object> compile(WorkflowGraph graph, CompileContext ctx) throws WorkflowException {
        if (graph == null) {
            throw new WorkflowException("工作流为空（graph 为 null）");
        }
        CompileContext realCtx = ctx == null ? new CompileContext() : ctx;
        WorkflowValidator.validateStructure(graph);
        Plan plan = new Plan(graph, realCtx);
        plan.resolve();
        return plan.buildApi();
    }

    /** 序列化编译结果；不传 Map 的便捷入口见 {@link #compileToJson}。 */
    public static String toJson(Map<String, Object> api) {
        return Json.stringify(api);
    }

    /** 编译并直接返回 ComfyUI API JSON 文本。 */
    public static String compileToJson(WorkflowGraph graph, CompileContext ctx) throws WorkflowException {
        return toJson(compile(graph, ctx));
    }

    static void resolveForValidation(WorkflowGraph graph, CompileContext ctx) throws WorkflowException {
        new Plan(graph, ctx == null ? new CompileContext() : ctx).resolve();
    }

    private record LoraLink(String name, double strengthModel, double strengthClip) {
    }

    private static final class DetailerSettings {
        String detector;
        String positiveText;
        String negativeText;
        double denoise = 0.5;
        long seed;
        int steps;
        double cfg;
        String sampler;
        String scheduler;
        double guideSize = 512.0;
        boolean guideSizeFor = true;
        double maxSize = 1024.0;
        int feather = 5;
        boolean noiseMask = true;
        boolean forceInpaint = true;
        double bboxThreshold = 0.5;
        int bboxDilation = 10;
        double bboxCropFactor = 3.0;
        String samDetectionHint = "center-1";
        int samDilation = 0;
        double samThreshold = 0.93;
        int samBboxExpansion = 0;
        double samMaskHintThreshold = 0.7;
        String samMaskHintUseNegative = "False";
        int dropSize = 10;
        String wildcard = "";
        int cycle = 1;
    }

    // ---------------------------------------------------------------- 解析 & 校验

    /**
     * 一次编译的工作区：先把启用的节点找出来（固定槽位：正/负提示词、LoRA、起点、
     * 细节修复、放大、预览、保存、对比），再把 CompileContext 里的参数和节点 params
     * 解析成最终值。resolve() 只做解析和校验，不生成 JSON。
     */
    private static final class Plan {
        private final WorkflowGraph graph;
        private final CompileContext ctx;

        private WorkflowNode posNode;
        private WorkflowNode negNode;
        private WorkflowNode loraNode;
        private WorkflowNode starterNode;
        private NodeType starterType;
        private WorkflowNode adetailerNode;
        private WorkflowNode upscaleNode;
        private WorkflowNode previewNode;
        private WorkflowNode saveNode;
        private WorkflowNode compareNode;

        private String positiveText;
        private String negativeText;
        private int width;
        private int height;
        private int steps;
        private double cfg;
        private long seed;
        private String sampler;
        private String scheduler;
        private int batchSize;
        private List<LoraLink> loras = List.of();
        private String unetName;
        private String clipName;
        private String clipType;
        private String vaeName;
        private String imageName;
        private double denoise;
        private String upscaleModelName;
        private String filenamePrefix;
        private String compareMode;
        private DetailerSettings detailer;

        Plan(WorkflowGraph graph, CompileContext ctx) {
            this.graph = graph;
            this.ctx = ctx;
        }

        /**
         * 解析顺序（越靠前越基础）：
         *   找固定槽位 → 提示词 → 生成参数 → LoRA 链 → 模型名 → 起点附加项
         *   → 放大 → 细节修复 → 文件名前缀 → 对比模式。
         * 每一步都可能抛中文 WorkflowException（缺节点 / 值越界 / 缺模型名）。
         */
        void resolve() throws WorkflowException {
            posNode = required(NodeType.PROMPT_POSITIVE);
            negNode = required(NodeType.PROMPT_NEGATIVE);
            loraNode = optional(NodeType.LORA_LOADER);
            starterNode = starter();
            starterType = starterNode.getType();
            adetailerNode = optional(NodeType.ADETAILER);
            upscaleNode = optional(NodeType.UPSCALE_MODEL);
            previewNode = optional(NodeType.PREVIEW_IMAGE);
            saveNode = optional(NodeType.SAVE_IMAGE);
            compareNode = optional(NodeType.COMPARE_IMAGE);

            resolvePrompts();
            resolveGeneration();
            resolveLoras();
            resolveModels();
            resolveStarterExtras();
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

        private WorkflowNode required(NodeType type) throws WorkflowException {
            WorkflowNode node = optional(type);
            if (node == null) {
                throw new WorkflowException("缺少启用的 " + type.getId() + " 节点（" + type.getDisplayName() + "）");
            }
            return node;
        }

        private WorkflowNode optional(NodeType type) throws WorkflowException {
            List<WorkflowNode> list = graph.nodesOfType(type, true);
            if (list.size() > 1) {
                throw new WorkflowException("第一版固定槽位只允许启用一个 " + type.getId() + " 节点");
            }
            return list.isEmpty() ? null : list.get(0);
        }

        private WorkflowNode starter() throws WorkflowException {
            List<WorkflowNode> list = new ArrayList<>(graph.nodesOfType(NodeType.TXT2IMG, true));
            list.addAll(graph.nodesOfType(NodeType.IMG2IMG, true));
            if (list.size() != 1) {
                throw new WorkflowException(list.isEmpty()
                    ? "缺少起始节点：请启用一个 txt2img（文生图）或 img2img（图生图）节点"
                    : "第一版只允许启用一个起始节点（txt2img 或 img2img）");
            }
            return list.get(0);
        }

        // ------------------------------------------------------------ 提示词、生成参数、LoRA

        private void resolvePrompts() throws WorkflowException {
            positiveText = ctx.hasPositiveOverride() ? ctx.getPositive() : posNode.optStringParam("text");
            if (positiveText == null || positiveText.isBlank()) {
                throw new WorkflowException("正面提示词不能为空：请填写 prompt_positive 节点的 text，或设置 CompileContext.positive");
            }
            String negative = ctx.hasNegativeOverride() ? ctx.getNegative() : negNode.optStringParam("text");
            negativeText = negative == null ? "" : negative;
        }

        private void resolveGeneration() throws WorkflowException {
            Integer nodeWidth = starterNode.optIntParam("width");
            width = ctx.hasWidthOverride() ? ctx.getWidth()
                : (nodeWidth == null ? CompileContext.DEFAULT_WIDTH : nodeWidth);
            if (width < 16 || width > 16384 || width % 8 != 0) {
                throw new WorkflowException("生成宽度（width）不合理：" + width
                    + "（必须是 16–16384 之间且为 8 的倍数）");
            }
            Integer nodeHeight = starterNode.optIntParam("height");
            height = ctx.hasHeightOverride() ? ctx.getHeight()
                : (nodeHeight == null ? CompileContext.DEFAULT_HEIGHT : nodeHeight);
            if (height < 16 || height > 16384 || height % 8 != 0) {
                throw new WorkflowException("生成高度（height）不合理：" + height
                    + "（必须是 16–16384 之间且为 8 的倍数）");
            }
            Integer nodeSteps = starterNode.optIntParam("steps");
            steps = ctx.hasStepsOverride() ? ctx.getSteps()
                : (nodeSteps == null ? CompileContext.DEFAULT_STEPS : nodeSteps);
            if (steps < 1 || steps > 100) {
                throw new WorkflowException("采样步数（steps）不合理：" + steps + "（必须在 1–100 之间）");
            }
            Double nodeCfg = starterNode.optDoubleParam("cfg");
            cfg = ctx.hasCfgOverride() ? ctx.getCfg()
                : (nodeCfg == null ? CompileContext.DEFAULT_CFG : nodeCfg);
            if (!(cfg >= 0 && cfg <= 30)) {
                throw new WorkflowException("CFG（cfg）不合理：" + cfg + "（必须在 0–30 之间）");
            }
            Long nodeSeed = starterNode.optLongParam("seed");
            long rawSeed = ctx.hasSeedOverride() ? ctx.getSeed()
                : (nodeSeed == null ? CompileContext.DEFAULT_SEED : nodeSeed);
            seed = rawSeed >= 0 ? rawSeed : CompileContext.randomSeed();
            String nodeSampler = starterNode.optStringParam("sampler", "samplerName");
            sampler = ctx.hasSamplerOverride() ? ctx.getSampler()
                : (nodeSampler == null ? CompileContext.DEFAULT_SAMPLER : nodeSampler);
            if (sampler == null || sampler.isBlank()) {
                throw new WorkflowException("采样器名称（sampler）不能为空");
            }
            sampler = sampler.trim();
            String nodeScheduler = starterNode.optStringParam("scheduler");
            scheduler = ctx.hasSchedulerOverride() ? ctx.getScheduler()
                : (nodeScheduler == null ? CompileContext.DEFAULT_SCHEDULER : nodeScheduler);
            if (scheduler == null || scheduler.isBlank()) {
                throw new WorkflowException("调度器名称（scheduler）不能为空");
            }
            scheduler = scheduler.trim();
            Integer nodeBatch = starterNode.optIntParam("batchSize", "batch_size");
            batchSize = nodeBatch == null ? 1 : nodeBatch;
            if (batchSize < 1 || batchSize > 4096) {
                throw new WorkflowException("批次大小（batchSize）不合理：" + batchSize + "（必须在 1–4096 之间）");
            }
        }

        private void resolveLoras() throws WorkflowException {
            List<LoraLink> links = new ArrayList<>();
            if (loraNode != null) {
                if (ctx.hasLorasOverride()) {
                    int index = 0;
                    for (LoraSpec spec : ctx.getLoras()) {
                        index++;
                        if (spec == null) {
                            throw new WorkflowException("CompileContext.loras 第 " + index + " 项为空");
                        }
                        String name = requireLoraName(spec.getName(), "CompileContext.loras 第 " + index + " 项");
                        links.add(new LoraLink(name, spec.getStrength(), spec.getStrength()));
                    }
                } else {
                    Object raw = loraNode.getParam("loras");
                    if (raw != null) {
                        if (!(raw instanceof List<?> list)) {
                            throw new WorkflowException("节点 " + loraNode.getId() + " 的 loras 必须是数组");
                        }
                        int index = 0;
                        for (Object item : list) {
                            index++;
                            links.add(parseLoraItem(item, index));
                        }
                    }
                }
                for (LoraLink link : links) {
                    validateLoraStrength(link);
                }
            }
            loras = List.copyOf(links);
        }

        private String requireLoraName(String value, String where) throws WorkflowException {
            if (value == null || value.isBlank()) {
                throw new WorkflowException(where + " 的 LoRA 名不能为空");
            }
            return value.trim();
        }

        private LoraLink parseLoraItem(Object item, int index) throws WorkflowException {
            String where = "节点 " + loraNode.getId() + " 的 loras 第 " + index + " 项";
            if (item instanceof String s) {
                return new LoraLink(requireLoraName(s, where), 1.0, 1.0);
            }
            if (item instanceof Map<?, ?>) {
                Map<String, Object> map = Json.asObject(item);
                Object nameRaw = map.get("name");
                if (!(nameRaw instanceof String name)) {
                    throw new WorkflowException(where + " 缺少字符串 name");
                }
                String cleanName = requireLoraName(name, where);
                Double common = optionalMapDouble(map, "strength", where);
                Double model = optionalMapDouble(map, "strengthModel", where);
                Double clip = optionalMapDouble(map, "strengthClip", where);
                double sm = model != null ? model : (common != null ? common : 1.0);
                double sc = clip != null ? clip : (common != null ? common : 1.0);
                return new LoraLink(cleanName, sm, sc);
            }
            throw new WorkflowException(where + " 必须是 LoRA 名字字符串或 {name, strength} 对象");
        }

        private Double optionalMapDouble(Map<String, Object> map, String key, String where)
            throws WorkflowException {
            Object value = map.get(key);
            if (value == null) {
                return null;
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
            throw new WorkflowException(where + " 的 " + key + " 不是有效数字：" + value);
        }

        private void validateLoraStrength(LoraLink link) throws WorkflowException {
            if (!(link.strengthModel() >= -100 && link.strengthModel() <= 100)
                || !(link.strengthClip() >= -100 && link.strengthClip() <= 100)) {
                throw new WorkflowException("LoRA 强度不合理：" + link.name()
                    + "（strengthModel=" + link.strengthModel() + "，strengthClip=" + link.strengthClip()
                    + "；允许 -100–100）");
            }
        }

        private void resolveModels() throws WorkflowException {
            unetName = requireName(ctx.getUnetName(), "UNet 模型名（unetName，来自本地扫描）");
            clipName = requireName(ctx.getClipName(), "CLIP 模型名（clipName，来自本地扫描）");
            clipType = requireName(ctx.getClipType(), "CLIP 类型（clipType）");
            vaeName = requireName(ctx.getVaeName(), "VAE 模型名（vaeName，来自本地扫描）");
        }

        private String requireName(String value, String what) throws WorkflowException {
            if (value == null || value.isBlank()) {
                throw new WorkflowException(what + " 不能为空：请通过 CompileContext 设置（不能使用占位符）");
            }
            return value.trim();
        }

        // ------------------------------------------------------------ 扩展节点

        private void resolveStarterExtras() throws WorkflowException {
            if (starterType == NodeType.IMG2IMG) {
                String image = ctx.hasImageNameOverride() ? ctx.getImageName()
                    : starterNode.optStringParam("image", "imageName");
                if (image == null || image.isBlank()) {
                    throw new WorkflowException("图生图缺少输入图片：请设置 img2img 节点的 image（ComfyUI input 下的文件名）"
                        + "或 CompileContext.imageName");
                }
                imageName = image.trim();
                Double nodeDenoise = starterNode.optDoubleParam("denoise");
                denoise = ctx.hasDenoiseOverride() ? ctx.getDenoise()
                    : (nodeDenoise == null ? CompileContext.DEFAULT_DENOISE : nodeDenoise);
                checkRange("图生图 denoise", denoise, 0, 1);
            } else {
                denoise = 1.0;
            }
        }

        private void resolveUpscale() throws WorkflowException {
            String model = ctx.hasUpscaleModelNameOverride() ? ctx.getUpscaleModelName()
                : upscaleNode.optStringParam("model", "modelName", "upscaleModel");
            if (model == null || model.isBlank()) {
                throw new WorkflowException("放大模型名为空：请设置 upscale_model 节点的 model"
                    + "（例如 4x-AnimeSharp.safetensors）或 CompileContext.upscaleModelName");
            }
            upscaleModelName = model.trim();
        }

        private void resolveFilenamePrefix() throws WorkflowException {
            String prefix = ctx.hasFilenamePrefixOverride() ? ctx.getFilenamePrefix()
                : saveNode.optStringParam("filenamePrefix", "filename_prefix");
            if (prefix == null) {
                prefix = "AnimaLite";
            }
            filenamePrefix = prefix.trim();
            if (filenamePrefix.isEmpty()) {
                throw new WorkflowException("save_image 节点的 filenamePrefix 不能为空");
            }
        }

        private void resolveCompareMode() throws WorkflowException {
            String mode = compareNode.optStringParam("mode");
            compareMode = mode == null || mode.isBlank() ? "source_vs_result" : mode.trim();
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

        private DetailerSettings resolveDetailer() throws WorkflowException {
            DetailerSettings d = new DetailerSettings();
            WorkflowNode n = adetailerNode;
            String detector = ctx.hasDetectorModelNameOverride() ? ctx.getDetectorModelName()
                : n.optStringParam("detector", "bboxDetector", "bbox_detector", "detectorModel");
            if (detector == null || detector.isBlank()) {
                throw new WorkflowException("adetailer 缺少检测模型：请设置节点 " + n.getId()
                    + " 的 detector（例如 bbox/face_yolov8m.pt）或 CompileContext.detectorModelName");
            }
            d.detector = detector.trim();
            d.positiveText = n.optStringParam("positive");
            d.negativeText = n.optStringParam("negative");

            Double value = n.optDoubleParam("denoise");
            d.denoise = value == null ? 0.5 : value;
            if (!(d.denoise > 0 && d.denoise <= 1)) {
                throw new WorkflowException("adetailer denoise 不合理：" + d.denoise + "（必须大于 0 且不超过 1）");
            }
            Long seedValue = n.optLongParam("seed");
            long rawSeed = seedValue == null ? seed : seedValue;
            d.seed = rawSeed >= 0 ? rawSeed : CompileContext.randomSeed();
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

            Double guideSize = n.optDoubleParam("guideSize", "guide_size");
            d.guideSize = guideSize == null ? 512.0 : guideSize;
            checkRange("adetailer guideSize", d.guideSize, 64, 16384);
            Boolean guideSizeFor = n.optBooleanParam("guideSizeFor", "guide_size_for");
            d.guideSizeFor = guideSizeFor == null || guideSizeFor;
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

            Double bboxThreshold = n.optDoubleParam("bboxThreshold", "bbox_threshold");
            d.bboxThreshold = bboxThreshold == null ? 0.5 : bboxThreshold;
            checkRange("adetailer bboxThreshold", d.bboxThreshold, 0, 1);
            Integer bboxDilation = n.optIntParam("bboxDilation", "bbox_dilation");
            d.bboxDilation = bboxDilation == null ? 10 : bboxDilation;
            checkIntRange("adetailer bboxDilation", d.bboxDilation, -512, 512);
            Double bboxCropFactor = n.optDoubleParam("bboxCropFactor", "bbox_crop_factor");
            d.bboxCropFactor = bboxCropFactor == null ? 3.0 : bboxCropFactor;
            checkRange("adetailer bboxCropFactor", d.bboxCropFactor, 1, 10);

            String hint = n.optStringParam("samDetectionHint", "sam_detection_hint");
            d.samDetectionHint = hint == null ? "center-1" : hint.trim();
            if (!SAM_DETECTION_HINTS.contains(d.samDetectionHint)) {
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
            Integer dropSize = n.optIntParam("dropSize", "drop_size");
            d.dropSize = dropSize == null ? 10 : dropSize;
            checkIntRange("adetailer dropSize", d.dropSize, 1, 16384);
            String wildcard = n.optStringParam("wildcard");
            d.wildcard = wildcard == null ? "" : wildcard;
            Integer cycle = n.optIntParam("cycle");
            d.cycle = cycle == null ? 1 : cycle;
            checkIntRange("adetailer cycle", d.cycle, 1, 10);
            return d;
        }

        private static void checkRange(String label, double value, double min, double max) throws WorkflowException {
            if (!(value >= min && value <= max)) {
                throw new WorkflowException(label + " 不合理：" + value + "（必须在 " + min + "–" + max + " 之间）");
            }
        }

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
         *   → KSampler → VAEDecode → [FaceDetailer] → [ImageUpscaleWithModel]
         *   → [CR Simple Image Compare] → 启用的 SaveImage / PreviewImage。
         * 每个 add(...) 的 key 就是输出 JSON 里的节点 id，inputs 里用 ref(id, slot) 连线。
         */
        Map<String, Object> buildApi() {
            Map<String, Object> api = new LinkedHashMap<>();
            // 隐式底座：UNET / 文本编码器 / VAE 三个加载器，不属于用户节点。
            add(api, "unet", "UNETLoader", inputs(
                "unet_name", unetName, "weight_dtype", "default"));
            add(api, "clip", "CLIPLoader", inputs(
                "clip_name", clipName, "type", clipType, "device", "default"));
            add(api, "vae", "VAELoader", inputs("vae_name", vaeName));

            String modelSource = "unet";
            String clipSource = "clip";
            int clipSlot = 0;
            // LoRA 串链：每个 LoraLoader 接上一个 MODEL / CLIP，最后一个接到 CFGZeroStar 和提示词编码。
            for (int i = 0; i < loras.size(); i++) {
                LoraLink link = loras.get(i);
                String id = "lora_" + (i + 1);
                add(api, id, "LoraLoader", inputs(
                    "lora_name", link.name(),
                    "strength_model", link.strengthModel(),
                    "strength_clip", link.strengthClip(),
                    "model", ref(modelSource, 0),
                    "clip", ref(clipSource, clipSlot)));
                modelSource = id;
                clipSource = id;
                clipSlot = 1;
            }
            add(api, "cfg_zero", "CFGZeroStar", inputs("model", ref(modelSource, 0)));
            String samplingModel = "cfg_zero";

            // 提示词编码：用 LoRA 链最后的 CLIP。
            String posId = "pos_encode";
            String negId = "neg_encode";
            add(api, posId, "CLIPTextEncode", inputs(
                "text", positiveText, "clip", ref(clipSource, clipSlot)));
            add(api, negId, "CLIPTextEncode", inputs(
                "text", negativeText, "clip", ref(clipSource, clipSlot)));

            String latentSource;
            // 起点二选一：文生图 = 空 latent；图生图 = LoadImage + VAEEncode。
            if (starterType == NodeType.TXT2IMG) {
                add(api, "empty_latent", "EmptyLatentImage", inputs(
                    "width", width, "height", height, "batch_size", batchSize));
                latentSource = "empty_latent";
            } else {
                add(api, "load_image", "LoadImage", inputs("image", imageName));
                add(api, "vae_encode", "VAEEncode", inputs(
                    "pixels", ref("load_image", 0), "vae", ref("vae", 0)));
                latentSource = "vae_encode";
            }
            add(api, "ksampler", "KSampler", inputs(
                "seed", seed,
                "steps", steps,
                "cfg", cfg,
                "sampler_name", sampler,
                "scheduler", scheduler,
                "denoise", starterType == NodeType.TXT2IMG ? 1.0 : denoise,
                "model", ref(samplingModel, 0),
                "positive", ref(posId, 0),
                "negative", ref(negId, 0),
                "latent_image", ref(latentSource, 0)));
            add(api, "vae_decode", "VAEDecode", inputs(
                "samples", ref("ksampler", 0), "vae", ref("vae", 0)));
            String imageSource = "vae_decode";

            // 可选的细节修复（FaceDetailer），接在解码后的图上。
            if (adetailerNode != null) {
                DetailerSettings d = detailer;
                add(api, "adetailer_detector", "UltralyticsDetectorProvider", inputs(
                    "model_name", d.detector));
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
                imageSource = "adetailer_face_detailer";
            }

            // 可选的放大：UpscaleModelLoader → ImageUpscaleWithModel。
            if (upscaleNode != null) {
                add(api, "upscale_loader", "UpscaleModelLoader", inputs(
                    "model_name", upscaleModelName));
                add(api, "upscale_apply", "ImageUpscaleWithModel", inputs(
                    "upscale_model", ref("upscale_loader", 0),
                    "image", ref(imageSource, 0)));
                imageSource = "upscale_apply";
            }

            // 可选的对比：两张图合成一张（ComfyUI 原生 ImageCompare 没有 IMAGE 输出，
            // 所以用 Comfyroll 的 CR Simple Image Compare；需要安装该扩展）。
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
                boolean sourceMode = starterType == NodeType.IMG2IMG && "source_vs_result".equals(compareMode);
                String labelA = sourceMode ? "SOURCE" : "BEFORE";
                String labelB = sourceMode ? "RESULT" : "AFTER";
                add(api, "compare_side_by_side", "CR Simple Image Compare", inputs(
                    "text1", labelA,
                    "text2", labelB,
                    "footer_height", 100,
                    "font_name", "Roboto-Regular.ttf",
                    "font_size", 50,
                    "mode", "dark",
                    "border_thickness", 20,
                    "image1", ref(beforeSource, 0),
                    "image2", ref(imageSource, 0)));
                imageSource = "compare_side_by_side";
            }

            // 输出：保存 / 预览都接最后一张图（可能经过放大 / 细节 / 对比）。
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

        private static void add(Map<String, Object> api, String id, String classType,
                                Map<String, Object> inputs) {
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("class_type", classType);
            node.put("inputs", inputs);
            api.put(id, node);
        }

        private static Map<String, Object> inputs(Object... pairs) {
            Map<String, Object> map = new LinkedHashMap<>();
            for (int i = 0; i + 1 < pairs.length; i += 2) {
                map.put((String) pairs[i], pairs[i + 1]);
            }
            return map;
        }

        private static List<Object> ref(String id, int slot) {
            return List.of(id, Integer.valueOf(slot));
        }
    }
}
