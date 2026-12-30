package animlite.workflow;

import animlite.model.LoraSpec;
import animlite.util.Json;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ═══ 模块 7 · 节点工作流编译 ═══
 *
 * 【一句话】工作流内核的离线自测：不联网、不提交 ComfyUI，用三十组测试把
 *           「加载 → 校验 → 编译 → API JSON」全链路的正确性和中文报错逐条钉死。
 * 【主流程位置】上游：TestAll（总自检）调 runTests() 汇总失败数；也可单独
 *              {@code java -cp build animlite.workflow.WorkflowSelfTest} 运行（main 入口）。
 *              被测对象：WorkflowGraph / WorkflowValidator / WorkflowCompiler / CompileContext，
 *              数据来自 data/workflow_defs/anima_default.json 与旧模板 data/workflows/anima_basic.json。
 * 【课程知识点】手写轻量测试框架（函数式接口 + 方法引用当用例）、断言封装、
 *              「期望抛异常」的反向断言模式、JSON 往返稳定性测试、递归规范化做结构同构比对。
 * 【建议读法】runTests()（用例清单即测试地图）→ test()（框架怎么跑一组）
 *              → testDefaultCompile()（正向断言的代表）→ testSinks()（反向断言的代表）
 *              → helpers 区（expectRef/canonical 两个核心工具）。
 *
 * <p>工作流内核离线自测（不联网、不提交 ComfyUI）。
 * 用法：从仓库根目录运行 {@code animlite.workflow.WorkflowSelfTest}，或由 TestAll 调 runTests()。</p>
 *
 * <p>测试分六大组：①默认图加载与编译基线（含与旧模板等价性）②JSON/edges 往返
 * ③取值优先级与 seed ④LoRA 链 ⑤输出开关与 compare ⑥各扩展节点（img2img/upscale/adetailer）
 * 及全部中文报错路径。每组既验「对的时候产出对」也验「错的时候报中文错」。</p>
 */
public final class WorkflowSelfTest {

    // ── 测试固定用的三个模型名：与真实环境无关，只验证「ctx 给什么就编进什么」。──
    private static final String UNET = "anima_turboV11.safetensors";
    private static final String CLIP = "qwen_3_06b_base.safetensors";
    private static final String VAE = "qwen_image_vae.safetensors";

    // ── 计数器与仓库根：静态字段因为整个类都是静态方法（单进程顺序跑，无并发问题）。──
    private static int passed;   // 通过组数
    private static int failed;   // 失败组数（runTests 的返回值，TestAll 据此判整体成败）
    private static Path repoRoot; // 仓库根目录：defaultGraph/legacyApi 靠它定位数据文件

    private WorkflowSelfTest() {
        // 私有构造：纯静态测试类，不允许实例化。
    }

    /**
     * 一组测试的函数式接口：允许抛受检异常（比 Runnable 宽），
     * 这样用例里可以直接调 throws WorkflowException 的编译方法而不用套 try。
     */
    @FunctionalInterface
    private interface Body {
        void run() throws Exception;
    }

    /** 独立运行入口：跑全部测试，有失败则退出码 1（方便脚本/CI 判断）。 */
    public static void main(String[] args) {
        int failures = runTests();
        if (failures > 0) {
            System.exit(1);
        }
    }

    /**
     * 跑全部测试组，返回失败组数。调用方：main、TestAll。
     * 每组用 test(name, 方法引用) 登记：名字是给人看的中文说明，Body 是真正断言的方法。
     * 找不到仓库根直接记 1 个失败返回——数据文件都没有，后面全部没法跑。
     */
    public static int runTests() {
        passed = 0; // 每次运行清零：TestAll 可能多次调用
        failed = 0;
        System.out.println("== Workflow 内核自测（离线） ==");
        try {
            repoRoot = findRepoRoot();
        } catch (RuntimeException e) {
            System.out.println("[FAIL] 定位仓库根目录：" + e.getMessage());
            return 1;
        }

        // ── 组① 基线：默认图长什么样、编译出什么、与旧模板是否等价 ──
        test("默认图加载：schema、节点与启停状态", WorkflowSelfTest::testDefaultLoad);
        test("默认编译：核心类节点、参数与连线", WorkflowSelfTest::testDefaultCompile);
        test("默认编译：与旧 anima_basic 模板 SaveImage 链等价", WorkflowSelfTest::testLegacyEquivalence);
        // ── 组② 序列化：图和 edges 的 JSON 往返、schema/端口/环校验 ──
        test("默认图 JSON 往返（含 schema 错误提示）", WorkflowSelfTest::testJsonRoundTrip);
        test("edges JSON 往返、端口类型错误与环检测", WorkflowSelfTest::testEdges);
        // ── 组③ 取值规则：三级优先级、seed 随机与复现 ──
        test("CompileContext 默认值与显式覆盖", WorkflowSelfTest::testContextDefaultsAndOverride);
        test("seed<0 随机、固定 seed 可复现", WorkflowSelfTest::testSeed);
        // ── 组④ LoRA：串链重接、开关语义、参数回退、非法报错 ──
        test("LoRA：两条 LoraLoader 链与下游引用重接", WorkflowSelfTest::testLoraChain);
        test("LoRA：lora_loader 关闭或列表为空时不产出 LoraLoader", WorkflowSelfTest::testLoraDisabled);
        test("LoRA：节点参数回退（strengthModel/strengthClip）与 ctx 覆盖", WorkflowSelfTest::testLoraNodeParams);
        test("LoRA：空白名字与非法强度报中文错误", WorkflowSelfTest::testLoraBadParams);
        // ── 组⑤ 输出与对比：sink 开关、compare 前提与合成节点 ──
        test("输出开关：关闭 preview 后不产出 PreviewImage", WorkflowSelfTest::testPreviewOff);
        test("输出开关：关闭 save 后只产出 PreviewImage", WorkflowSelfTest::testSaveOff);
        test("输出开关：全部关闭报错；compare 需接输出且有前后差异；合成走 ComfyUI 节点", WorkflowSelfTest::testSinks);
        test("compare：img2img 源图 vs 结果，CR Simple Image Compare 合成", WorkflowSelfTest::testCompareImg2Img);
        // ── 组⑥ 校验报错路径：起点数量、未知类型、重复 id、数值越界、提示词/模型缺失 ──
        test("校验：没有任何起始节点报错", WorkflowSelfTest::testNoStarter);
        test("校验：txt2img 与 img2img 同时启用报错", WorkflowSelfTest::testDualStarter);
        test("校验：未知节点类型报错", WorkflowSelfTest::testUnknownType);
        test("校验：重复节点 id 报错", WorkflowSelfTest::testDuplicateId);
        test("校验：生成数值不合理报错", WorkflowSelfTest::testBadNumbers);
        test("校验：正面提示词为空报错、ctx 可覆盖", WorkflowSelfTest::testPromptRequired);
        test("编译：模型名缺失/空白报错（不输出占位符）", WorkflowSelfTest::testMissingModels);
        test("编译结果可 JSON 序列化/解析，且无旧模板占位符", WorkflowSelfTest::testApiJson);
        // ── 组⑦ 扩展节点：img2img / upscale / adetailer 的正向接线与报错，及串联顺序 ──
        test("img2img：LoadImage → VAEEncode → KSampler(denoise) → VAEDecode", WorkflowSelfTest::testImg2Img);
        test("img2img：ctx 覆盖 imageName/denoise，缺图与非法 denoise 报错", WorkflowSelfTest::testImg2ImgErrors);
        test("upscale_model：UpscaleModelLoader → UltimateSDUpscale（SD 放大+重绘）→ sinks", WorkflowSelfTest::testUpscale);
        test("upscale_model：ctx 覆盖模型名、缺模型名报错", WorkflowSelfTest::testUpscaleErrors);
        test("upscale_model：倍率/步数/降噪/分块参数覆盖与越界报错", WorkflowSelfTest::testUpscaleParams);
        test("adetailer：FaceDetailer 真实必需输入与接线", WorkflowSelfTest::testAdetailer);
        test("adetailer：可选独立 positive 提示词编码", WorkflowSelfTest::testAdetailerPrompts);
        test("adetailer：检测模型来自节点或 ctx，缺失报错", WorkflowSelfTest::testAdetailerModel);
        test("adetailer + upscale：图像按 FaceDetailer → Upscale → sinks 串联", WorkflowSelfTest::testDetailerThenUpscale);

        System.out.println();
        System.out.println("Workflow: " + passed + " passed, " + failed + " failed");
        return failed;
    }

    // =====================================================================================

    /**
     * 测试框架核心：跑一组 Body，没抛任何异常算 PASS，抛了算 FAIL。
     * 失败只打印消息不中断后续组（一次跑完看全貌）；AssertionError/WorkflowException
     * 是「预期内的失败形态」不打堆栈，其它异常（NPE 等编程错误）打堆栈帮定位。
     */
    private static void test(String name, Body body) {
        try {
            body.run();
            passed++;
            System.out.println("[PASS] " + name);
        } catch (Throwable t) { // 捕 Throwable：连 AssertionError 也接住，一组失败不拖垮整轮
            failed++;
            String message = t.getMessage();
            if (message == null || message.isBlank()) {
                message = t.getClass().getSimpleName(); // 没消息的异常（如裸 NPE）用类名兜底
            }
            System.out.println("[FAIL] " + name + "：" + message.replace('\n', ' ')); // 换行压平，一行一组好扫读
            if (!(t instanceof AssertionError) && !(t instanceof WorkflowException)) {
                t.printStackTrace(System.out);
            }
        }
    }

    /**
     * 组①-1：默认图加载基线。验证 anima_default.json 读进来后：schema/id 正确、
     * 恰好 10 个节点、各节点类型与默认启停状态符合设计（gen/preview/save 开，其余关）、
     * edges 为空（第一版靠固定槽位自动连线），且能通过结构校验和带 ctx 的完整校验。
     */
    private static void testDefaultLoad() throws Exception {
        WorkflowGraph g = defaultGraph();
        expect(WorkflowGraph.SCHEMA.equals(g.getSchema()), "schema 应为 animlite.workflow.v1");
        expect("anima_default".equals(g.getId()), "id 应为 anima_default");
        expect(g.getNodes().size() == 10, "默认图应有 10 个节点（含默认关闭的 img2img），实际 " + g.getNodes().size());
        // 逐节点核对「类型 + 默认开关」：这是出厂配置契约，改默认图必须同步改这里。
        expect(g.findNode("lora").getType() == NodeType.LORA_LOADER && !g.findNode("lora").isEnabled(),
            "lora_loader 应存在且默认关闭");
        expect(g.findNode("gen").getType() == NodeType.TXT2IMG && g.findNode("gen").isEnabled(),
            "txt2img 应存在且启用");
        expect(g.findNode("img2img").getType() == NodeType.IMG2IMG && !g.findNode("img2img").isEnabled(),
            "img2img 应存在且默认关闭（启动时是文生图）");
        expect(g.findNode("detail").getType() == NodeType.ADETAILER && !g.findNode("detail").isEnabled(),
            "adetailer 应存在且默认关闭");
        expect(g.findNode("upscale").getType() == NodeType.UPSCALE_MODEL && !g.findNode("upscale").isEnabled(),
            "upscale_model 应存在且默认关闭");
        expect(g.findNode("preview").isEnabled() && g.findNode("save").isEnabled(), "preview/save 应默认启用");
        expect(g.findNode("compare").getType() == NodeType.COMPARE_IMAGE && !g.findNode("compare").isEnabled(),
            "compare_image 应存在且默认关闭");
        expect(g.getEdges().isEmpty(), "默认图由固定槽位自动连线，edges 应为空");
        WorkflowValidator.validate(g);              // 结构级校验（不带 ctx）
        WorkflowValidator.validate(g, baseCtx());   // 带 ctx 的完整校验（内部走 resolveForValidation）
    }

    /**
     * 组①-2：默认编译基线（本文件最核心的正向用例）。默认图 + baseCtx 应编出 11 个节点：
     * 三个加载器 + CFGZeroStar + 两个 CLIPTextEncode + EmptyLatentImage + KSampler
     * + VAEDecode + SaveImage + PreviewImage。逐节点核对参数值和每一条 ref 连线，
     * 相当于把「默认 API JSON 应该长什么样」整个钉死。
     */
    private static void testDefaultCompile() throws Exception {
        WorkflowGraph g = defaultGraph();
        CompileContext ctx = baseCtx();
        Map<String, Object> api = WorkflowCompiler.compile(g, ctx);
        expect(api.size() == 11, "默认编译应有 11 个 ComfyUI 节点，实际 " + api.size());
        // 九种核心类各恰一个（CLIPTextEncode 例外，下面单独验两个）。
        for (String cls : List.of("UNETLoader", "CLIPLoader", "VAELoader", "CFGZeroStar",
            "EmptyLatentImage", "KSampler", "VAEDecode", "SaveImage", "PreviewImage")) {
            expect(classNodes(api, cls).size() == 1, "期望 1 个 " + cls + "，实际 " + classNodes(api, cls).size());
        }
        expect(classNodes(api, "CLIPTextEncode").size() == 2, "应有两个 CLIPTextEncode");
        expect(classNodes(api, "LoraLoader").isEmpty(), "关闭 lora_loader 时不应有 LoraLoader");

        // ── 三个加载器的参数：模型名来自 ctx，dtype/device/type 是写死的合理默认 ──
        Map<String, Object> unet = inputs(api, "unet");
        expect(UNET.equals(unet.get("unet_name")), "unet_name 应来自 ctx");
        expect("default".equals(unet.get("weight_dtype")), "weight_dtype 应为 default");
        Map<String, Object> clip = inputs(api, "clip");
        expect(CLIP.equals(clip.get("clip_name")), "clip_name 应来自 ctx");
        expect("stable_diffusion".equals(clip.get("type")), "clipType 默认 stable_diffusion");
        expect("default".equals(clip.get("device")), "CLIPLoader device 应为 default");
        expect(VAE.equals(inputs(api, "vae").get("vae_name")), "vae_name 应来自 ctx");

        // ── 无 LoRA 时的直连：CFGZeroStar 接 UNET，正/负编码接裸 CLIP（槽 0）──
        expectRef(inputs(api, "cfg_zero").get("model"), "unet", 0, "CFGZeroStar.model");
        expectRef(inputs(api, "pos_encode").get("clip"), "clip", 0, "正面 CLIPTextEncode.clip");
        expectRef(inputs(api, "neg_encode").get("clip"), "clip", 0, "负面 CLIPTextEncode.clip");
        expect("1girl, solo".equals(inputs(api, "pos_encode").get("text")),
            "正面提示词应来自节点 params（不写画质空话）");
        expect("lowres, worst quality, low quality, bad anatomy, blurry".equals(inputs(api, "neg_encode").get("text")),
            "负面提示词应来自节点 params");

        // ── 空 latent 的尺寸/批次：来自默认图 gen 节点 params ──
        Map<String, Object> latent = inputs(api, "empty_latent");
        expectInt(latent.get("width"), 832, "EmptyLatentImage.width");
        expectInt(latent.get("height"), 1216, "EmptyLatentImage.height");
        expectInt(latent.get("batch_size"), 1, "EmptyLatentImage.batch_size");

        // ── KSampler：采样参数逐个对值 + 四路输入连线逐条对 ref ──
        Map<String, Object> ks = inputs(api, "ksampler");
        expectInt(ks.get("seed"), 42, "KSampler.seed"); // baseCtx 固定 seed=42，保证可复现
        expectInt(ks.get("steps"), 10, "KSampler.steps");
        expectDouble(ks.get("cfg"), 1.0, "KSampler.cfg");
        expect("er_sde".equals(ks.get("sampler_name")), "sampler_name 应为 er_sde");
        expect("simple".equals(ks.get("scheduler")), "scheduler 应为 simple");
        expectDouble(ks.get("denoise"), 1.0, "txt2img KSampler.denoise");
        expectRef(ks.get("model"), "cfg_zero", 0, "KSampler.model");
        expectRef(ks.get("positive"), "pos_encode", 0, "KSampler.positive");
        expectRef(ks.get("negative"), "neg_encode", 0, "KSampler.negative");
        expectRef(ks.get("latent_image"), "empty_latent", 0, "KSampler.latent_image");

        // ── 解码与双输出：都接 VAEDecode，保存前缀是兜底的 AnimaLite ──
        expectRef(inputs(api, "vae_decode").get("samples"), "ksampler", 0, "VAEDecode.samples");
        expectRef(inputs(api, "vae_decode").get("vae"), "vae", 0, "VAEDecode.vae");
        expect("AnimaLite".equals(inputs(api, "save_image").get("filename_prefix")), "SaveImage.filename_prefix");
        expectRef(inputs(api, "save_image").get("images"), "vae_decode", 0, "SaveImage.images");
        expectRef(inputs(api, "preview_image").get("images"), "vae_decode", 0, "PreviewImage.images");
    }

    /**
     * 组①-3：新旧等价性（重构安全网）。把旧模板 anima_basic.json 的占位符填成与 ctx
     * 相同的值，再从各自的 SaveImage 出发做递归规范化（canonical），两条链的字符串
     * 必须完全相等——证明「节点图编译器」没有悄悄改变默认出图行为。
     */
    private static void testLegacyEquivalence() throws Exception {
        WorkflowGraph g = defaultGraph();
        CompileContext ctx = baseCtx();
        Map<String, Object> api = WorkflowCompiler.compile(g, ctx);
        String positive = String.valueOf(inputs(api, "pos_encode").get("text"));
        String negative = String.valueOf(inputs(api, "neg_encode").get("text"));
        Map<String, Object> legacy = legacyApi(ctx, positive, negative); // 旧模板填值（只改内存不改磁盘）
        // 以 SaveImage 为根规范化：忽略节点 id 命名差异，只比结构与参数。
        String oldChain = canonical(legacy, idOfClass(legacy, "SaveImage"));
        String newChain = canonical(api, idOfClass(api, "SaveImage"));
        expect(oldChain.equals(newChain), "默认编译的 SaveImage 链应与替换后的 anima_basic 完全同构\n  old="
            + oldChain + "\n  new=" + newChain);
    }

    /**
     * 组②-1：图的 JSON 往返稳定性。toJson → fromJson → toJson 三段必须逐字节一致，
     * 节点数/params/loras 数组/禁用节点类型都不能丢；再验两条报错路径：
     * schema 版本不对、JSON 本身非法，都要抛含关键词的中文 WorkflowException。
     */
    private static void testJsonRoundTrip() throws Exception {
        WorkflowGraph g = defaultGraph();
        String json = g.toJson();
        WorkflowGraph again = WorkflowGraph.fromJson(json);
        expect(json.equals(again.toJson()), "toJson → fromJson → toJson 应稳定");
        expect(again.getNodes().size() == g.getNodes().size(), "节点数应往返一致");
        expect(again.findNode("gen").getParams().equals(g.findNode("gen").getParams()), "节点 params 应往返一致");
        expect(again.findNode("lora").getParams().get("loras") instanceof List, "loras 数组应保留");
        expect(again.findNode("detail").getType() == NodeType.ADETAILER, "禁用节点的类型应保留");
        WorkflowValidator.validate(again);

        // 反向①：把 schema 改成不存在的 v9，加载必须拒绝且消息提到 schema。
        String badSchema = json.replace("animlite.workflow.v1", "animlite.workflow.v9");
        WorkflowException ex = expectWorkflowError("不支持的 schema 应报错", () -> WorkflowGraph.fromJson(badSchema));
        expect(ex.getMessage().contains("schema"), "schema 错误信息应提到 schema：" + ex.getMessage());
        // 反向②：喂一段坏 JSON，报错必须是中文说明而不是裸解析异常。
        WorkflowException broken = expectWorkflowError("非法 JSON 应报错", () -> WorkflowGraph.fromJson("{not json"));
        expect(broken.getMessage().contains("JSON"), "非法 JSON 错误应为中文说明：" + broken.getMessage());
    }

    /**
     * 组②-2：显式连线（edges）的往返与校验。两条合法边往返后四个字段原样保留；
     * 端口类型不匹配（conditioning 接 model 口）和自环（lora 连自己）都必须被
     * 校验器拦下并报含关键词的中文错误。
     */
    private static void testEdges() throws Exception {
        WorkflowGraph g = defaultGraph();
        g.addEdge(new WorkflowEdge("pos", "conditioning", "gen", "positive"));
        g.addEdge(new WorkflowEdge("gen", "image", "save", "image"));
        WorkflowGraph again = WorkflowGraph.fromJson(g.toJson());
        expect(again.getEdges().size() == 2, "两条 edges 应往返");
        WorkflowEdge edge = again.getEdges().get(0);
        expect("pos".equals(edge.getFromNode()) && "conditioning".equals(edge.getFromPort())
            && "gen".equals(edge.getToNode()) && "positive".equals(edge.getToPort()), "edge 四个字段应保留");
        WorkflowValidator.validate(again, baseCtx());

        // 反向①：CONDITIONING 输出接到 MODEL 输入——端口类型不匹配。
        WorkflowGraph mismatch = defaultGraph();
        mismatch.addEdge(new WorkflowEdge("pos", "conditioning", "gen", "model"));
        WorkflowException ex = expectWorkflowError("端口类型不匹配应报错",
            () -> WorkflowValidator.validate(mismatch));
        expect(ex.getMessage().contains("类型不匹配"), "应中文提示端口类型不匹配：" + ex.getMessage());

        // 反向②：lora 的输出接回自己的输入——最简单的环。
        WorkflowGraph cycle = defaultGraph();
        cycle.addEdge(new WorkflowEdge("lora", "model", "lora", "model"));
        WorkflowException cyc = expectWorkflowError("连线成环应报错", () -> WorkflowValidator.validate(cycle));
        expect(cyc.getMessage().contains("环"), "应中文提示存在环：" + cyc.getMessage());
    }

    /**
     * 组③-1：CompileContext 的默认值契约 + 三级优先级。先逐项核对空 ctx 的内置默认
     * （832x1216/10 步/cfg1.0/seed-1/er_sde/simple/stable_diffusion/denoise0.55），
     * 再验证「未设置不算覆盖」；然后全字段显式覆盖编译，每个值都必须压过节点 params；
     * 最后单独改节点 params.width，验证「ctx 未覆盖时节点值生效」这半边。
     */
    private static void testContextDefaultsAndOverride() throws Exception {
        CompileContext defaults = new CompileContext();
        expect(defaults.getWidth() == 832 && defaults.getHeight() == 1216, "默认尺寸应为 832x1216");
        expect(defaults.getSteps() == 10, "默认 steps 应为 10");
        expect(defaults.getCfg() == 1.0, "默认 cfg 应为 1.0");
        expect(defaults.getSeed() == -1L, "默认 seed 应为 -1");
        expect("er_sde".equals(defaults.getSampler()), "默认 sampler 应为 er_sde");
        expect("simple".equals(defaults.getScheduler()), "默认 scheduler 应为 simple");
        expect("stable_diffusion".equals(defaults.getClipType()), "默认 clipType 应为 stable_diffusion");
        expect(defaults.getDenoise() == 0.55, "默认 img2img denoise 应为 0.55");
        // null 语义：没 set 过的字段 hasXxxOverride 必须是 false（否则会误压节点 params）。
        expect(defaults.getPositive() == null && !defaults.hasPositiveOverride(), "未设置 positive 不应覆盖节点");
        expect(defaults.getLoras().isEmpty() && !defaults.hasLorasOverride(), "未设置 loras 不应覆盖节点");
        long random = defaults.effectiveSeed();
        expect(random >= 0 && random < 1_000_000_000L, "effectiveSeed() 应落在 [0,1e9)：" + random);

        // 全字段显式覆盖：编译产物里每一项都应是 ctx 的值而非节点/默认值。
        WorkflowGraph g = defaultGraph();
        CompileContext ctx = baseCtx()
            .setPositive("ctx positive")
            .setNegative("ctx negative")
            .setWidth(512).setHeight(768).setSteps(12).setCfg(4.5).setSeed(777)
            .setSampler("euler").setScheduler("normal").setClipType("qwen_image");
        Map<String, Object> api = WorkflowCompiler.compile(g, ctx);
        expect("ctx positive".equals(inputs(api, "pos_encode").get("text")), "ctx.positive 应覆盖节点 text");
        expect("ctx negative".equals(inputs(api, "neg_encode").get("text")), "ctx.negative 应覆盖节点 text");
        expectInt(inputs(api, "empty_latent").get("width"), 512, "ctx.width");
        expectInt(inputs(api, "empty_latent").get("height"), 768, "ctx.height");
        Map<String, Object> ks = inputs(api, "ksampler");
        expectInt(ks.get("steps"), 12, "ctx.steps");
        expectDouble(ks.get("cfg"), 4.5, "ctx.cfg");
        expectInt(ks.get("seed"), 777, "ctx.seed");
        expect("euler".equals(ks.get("sampler_name")), "ctx.sampler");
        expect("normal".equals(ks.get("scheduler")), "ctx.scheduler");
        expect("qwen_image".equals(inputs(api, "clip").get("type")), "ctx.clipType");

        // 优先级的另一半：ctx 不覆盖 width 时，节点 params 里改的 640 应生效（第二优先级）。
        WorkflowGraph g2 = defaultGraph();
        g2.findNode("gen").getParams().put("width", 640);
        Map<String, Object> api2 = WorkflowCompiler.compile(g2, baseCtx());
        expectInt(inputs(api2, "empty_latent").get("width"), 640, "未覆盖时使用节点 params.width");
    }

    /**
     * 组③-2：seed 语义三条。①ctx 显式 -1 → 随机化到 [0,1e9)；②ctx 完全不设 seed
     * 且节点 params.seed=-1 → 同样随机化（哨兵在节点层也认）；③固定正 seed →
     * 两次编译产物相同（可复现性，重跑同一张图的依据）。
     */
    private static void testSeed() throws Exception {
        WorkflowGraph g = defaultGraph();
        Map<String, Object> randomApi = WorkflowCompiler.compile(g, baseCtx().setSeed(-1));
        long random = (long) number(inputs(randomApi, "ksampler").get("seed"), "随机 seed");
        expect(random >= 0 && random < 1_000_000_000L, "seed<0 应随机化为 [0,1e9)：" + random);

        // 全新 ctx 只给模型名不给 seed：回落节点 params.seed=-1，仍应随机。
        CompileContext fresh = new CompileContext().setUnetName(UNET).setClipName(CLIP).setVaeName(VAE);
        Map<String, Object> nodeSeedApi = WorkflowCompiler.compile(g, fresh);
        long nodeRandom = (long) number(inputs(nodeSeedApi, "ksampler").get("seed"), "节点 seed=-1 随机");
        expect(nodeRandom >= 0 && nodeRandom < 1_000_000_000L,
            "节点 params.seed=-1 且 ctx 未覆盖时应随机化：" + nodeRandom);

        // 固定 seed 编译两次：值必须一模一样（确定性编译，无隐藏随机源）。
        Map<String, Object> fixed1 = WorkflowCompiler.compile(g, baseCtx().setSeed(98765));
        Map<String, Object> fixed2 = WorkflowCompiler.compile(g, baseCtx().setSeed(98765));
        expectInt(inputs(fixed1, "ksampler").get("seed"), 98765, "固定 seed");
        expectInt(inputs(fixed2, "ksampler").get("seed"), 98765, "固定 seed 应可复现");
    }

    /**
     * 组④-1：LoRA 串链（编译器最难的一段，重点用例）。挂两条 LoRA 后验证：
     * 第一条接裸 UNET/CLIP（槽 0），第二条接第一条的 MODEL 槽 0 / CLIP 槽 1，
     * CFGZeroStar 和正/负编码全部改接最后一条；再用 countRefs 数引用次数，
     * 证明没有「悬空引用旧源头」的漏接（每个输出恰好被该接的人接走）。
     */
    private static void testLoraChain() throws Exception {
        WorkflowGraph g = defaultGraph();
        g.findNode("lora").setEnabled(true); // 总开关：必须先启用节点
        CompileContext ctx = baseCtx().setLoras(List.of(
            new LoraSpec("styleA.safetensors", 0.7),
            new LoraSpec("charB.safetensors", 1.0)));
        Map<String, Object> api = WorkflowCompiler.compile(g, ctx);
        List<String> ids = idsOfClass(api, "LoraLoader");
        expect(ids.size() == 2, "应产出 2 个 LoraLoader，实际 " + ids.size());
        String l1 = ids.get(0);
        String l2 = ids.get(1);
        Map<String, Object> in1 = inputs(api, l1);
        Map<String, Object> in2 = inputs(api, l2);
        // 第一条：名字/两侧强度对值，输入接裸加载器。
        expect("styleA.safetensors".equals(in1.get("lora_name")), "第一条 LoRA 名字");
        expectDouble(in1.get("strength_model"), 0.7, "第一条 strength_model");
        expectDouble(in1.get("strength_clip"), 0.7, "第一条 strength_clip");
        expectRef(in1.get("model"), "unet", 0, "第一条 LoraLoader.model 应接 UNETLoader");
        expectRef(in1.get("clip"), "clip", 0, "第一条 LoraLoader.clip 应接 CLIPLoader");
        // 第二条：接上一条的输出——MODEL 槽 0、CLIP 槽 1（LoraLoader 双输出的槽位约定）。
        expect("charB.safetensors".equals(in2.get("lora_name")), "第二条 LoRA 名字");
        expectDouble(in2.get("strength_model"), 1.0, "第二条 strength_model");
        expectDouble(in2.get("strength_clip"), 1.0, "第二条 strength_clip");
        expectRef(in2.get("model"), l1, 0, "第二条 LoraLoader.model 应接上一条");
        expectRef(in2.get("clip"), l1, 1, "第二条 LoraLoader.clip 应接上一条的 CLIP 输出槽 1");

        // 下游重接：链尾变了，所有消费 MODEL/CLIP 的节点都要跟着改指向。
        expectRef(inputs(api, "cfg_zero").get("model"), l2, 0, "CFGZeroStar.model 应改接最后一条 LoRA");
        expectRef(inputs(api, "pos_encode").get("clip"), l2, 1, "正面 encode.clip 应改接最后一条 LoRA");
        expectRef(inputs(api, "neg_encode").get("clip"), l2, 1, "负面 encode.clip 应改接最后一条 LoRA");
        expectRef(inputs(api, "ksampler").get("model"), "cfg_zero", 0, "KSampler.model 仍接 CFGZeroStar");
        expectRef(inputs(api, "vae_decode").get("vae"), "vae", 0, "VAE 不应被 LoRA 改动");

        // 引用计数兜底：防止「改了下游但旧引用还挂着」的半截重接。
        expect(countRefs(api, "unet", 0) == 1, "UNETLoader 应只被第一条 LoraLoader.model 引用");
        expect(countRefs(api, "clip", 0) == 1, "CLIPLoader 应只被第一条 LoraLoader.clip 引用");
        expect(countRefs(api, l1, 0) == 1 && countRefs(api, l1, 1) == 1, "第一条 LoRA 的输出应各被第二条引用一次");
        expect(countRefs(api, l2, 0) == 1, "最后一条 LoRA 的 MODEL 应只被 CFGZeroStar 引用");
        expect(countRefs(api, l2, 1) == 2, "最后一条 LoRA 的 CLIP 应被正/负 CLIPTextEncode 各引用一次");
    }

    /**
     * 组④-2：LoRA 开关语义两条。①节点关闭时 ctx.loras 非空也整体忽略（节点是总开关），
     * 下游直连裸加载器；②节点启用但 ctx 给空列表 = 明确不挂（无操作），同样直连。
     */
    private static void testLoraDisabled() throws Exception {
        WorkflowGraph g = defaultGraph(); // lora_loader 默认关闭
        CompileContext ctx = baseCtx().setLoras(List.of(new LoraSpec("ignored.safetensors", 1.0)));
        Map<String, Object> api = WorkflowCompiler.compile(g, ctx);
        expect(classNodes(api, "LoraLoader").isEmpty(), "lora_loader 关闭时即使 ctx.loras 非空也不应产出 LoraLoader");
        expectRef(inputs(api, "cfg_zero").get("model"), "unet", 0, "关闭 LoRA 时 CFGZeroStar 直接接 UNET");
        expectRef(inputs(api, "pos_encode").get("clip"), "clip", 0, "关闭 LoRA 时提示词直接接 CLIP");

        // 启用 + 空列表：hasLorasOverride 为 true 但列表空，for 循环零次 = 无操作。
        g.findNode("lora").setEnabled(true);
        Map<String, Object> empty = WorkflowCompiler.compile(g, baseCtx().setLoras(List.of()));
        expect(classNodes(empty, "LoraLoader").isEmpty(), "lora_loader 启用但 loras 为空应是无操作");
        expectRef(inputs(empty, "cfg_zero").get("model"), "unet", 0, "空 LoRA 列表不重接 model");
    }

    /**
     * 组④-3：节点 params.loras 的对象形态解析。第一条只给通用 strength（两侧同值 0.8），
     * 第二条分别给 strengthModel/strengthClip（0.6/0.9）——验证专属键优先于通用键；
     * 最后 ctx.setLoras 一条覆盖，节点里的两条必须整体让位（ctx > 节点 params）。
     */
    private static void testLoraNodeParams() throws Exception {
        WorkflowGraph g = defaultGraph();
        g.findNode("lora").setEnabled(true);
        List<Map<String, Object>> params = List.of(
            mapOf("name", "nodeA.safetensors", "strength", 0.8),
            mapOf("name", "nodeB.safetensors", "strengthModel", 0.6, "strengthClip", 0.9));
        g.findNode("lora").setParam("loras", params);
        Map<String, Object> api = WorkflowCompiler.compile(g, baseCtx()); // ctx 不设 loras → 走节点 params
        List<String> ids = idsOfClass(api, "LoraLoader");
        expect(ids.size() == 2, "节点 params.loras 应能挂 2 条 LoRA");
        Map<String, Object> in1 = inputs(api, ids.get(0));
        Map<String, Object> in2 = inputs(api, ids.get(1));
        expect("nodeA.safetensors".equals(in1.get("lora_name")), "node params 第一条 LoRA 名字");
        expectDouble(in1.get("strength_model"), 0.8, "node params 第一条 strength_model");
        expectDouble(in1.get("strength_clip"), 0.8, "node params 第一条 strength_clip");
        expect("nodeB.safetensors".equals(in2.get("lora_name")), "node params 第二条 LoRA 名字");
        expectDouble(in2.get("strength_model"), 0.6, "node params 第二条 strength_model");
        expectDouble(in2.get("strength_clip"), 0.9, "node params 第二条 strength_clip");

        // ctx 覆盖：一条顶掉节点两条（覆盖是整表替换，不是合并）。
        CompileContext override = baseCtx().setLoras(List.of(new LoraSpec("override.safetensors", 0.5)));
        Map<String, Object> overridden = WorkflowCompiler.compile(g, override);
        List<String> overriddenIds = idsOfClass(overridden, "LoraLoader");
        expect(overriddenIds.size() == 1, "ctx.loras 非 null 时应覆盖节点 params.loras");
        expect("override.safetensors".equals(inputs(overridden, overriddenIds.get(0)).get("lora_name")),
            "ctx 的 LoRA 名字应生效");
    }

    /**
     * 组④-4：LoRA 非法参数的中文报错。空白名字（"  "）和越界强度（200）都必须
     * 抛 WorkflowException，且消息里能定位到「LoRA 名」/「LoRA 强度」。
     */
    private static void testLoraBadParams() throws Exception {
        WorkflowGraph g = defaultGraph();
        g.findNode("lora").setEnabled(true);
        g.findNode("lora").setParam("loras", List.of(mapOf("name", "  ", "strength", 1.0)));
        WorkflowException ex = expectWorkflowError("空白 LoRA 名应报错", () -> WorkflowCompiler.compile(g, baseCtx()));
        expect(ex.getMessage().contains("LoRA") && ex.getMessage().contains("名"),
            "应提示 LoRA 名为空：" + ex.getMessage());

        WorkflowGraph g2 = defaultGraph();
        g2.findNode("lora").setEnabled(true);
        g2.findNode("lora").setParam("loras", List.of(mapOf("name", "bad.safetensors", "strength", 200.0)));
        WorkflowException ex2 = expectWorkflowError("非法 LoRA 强度应报错",
            () -> WorkflowCompiler.compile(g2, baseCtx()));
        expect(ex2.getMessage().contains("LoRA 强度"), "应提示 LoRA 强度不合理：" + ex2.getMessage());
    }

    /** 组⑤-1：关掉 preview 只影响 PreviewImage——save 照常产出且仍接 VAEDecode。 */
    private static void testPreviewOff() throws Exception {
        WorkflowGraph g = defaultGraph();
        g.findNode("preview").setEnabled(false);
        Map<String, Object> api = WorkflowCompiler.compile(g, baseCtx());
        expect(classNodes(api, "PreviewImage").isEmpty(), "preview 关闭时不应产出 PreviewImage");
        expect(classNodes(api, "SaveImage").size() == 1, "save 仍应产出 SaveImage");
        expectRef(inputs(api, "save_image").get("images"), "vae_decode", 0, "SaveImage 仍接 VAEDecode");
    }

    /** 组⑤-2：关掉 save 的镜像用例——只剩 PreviewImage，接线不变。 */
    private static void testSaveOff() throws Exception {
        WorkflowGraph g = defaultGraph();
        g.findNode("save").setEnabled(false);
        Map<String, Object> api = WorkflowCompiler.compile(g, baseCtx());
        expect(classNodes(api, "SaveImage").isEmpty(), "save 关闭时不应产出 SaveImage");
        expect(classNodes(api, "PreviewImage").size() == 1, "preview 仍应产出 PreviewImage");
        expectRef(inputs(api, "preview_image").get("images"), "vae_decode", 0, "PreviewImage 仍接 VAEDecode");
    }

    /**
     * 组⑤-3：输出与对比的综合组（四条反向 + 一条正向 + 一条反向）。
     * ①两个 sink 全关 → 报「没有输出节点」；②只开 compare 不开 sink → 合成图没人接，报错；
     * ③纯 txt2img 开 compare → 无前后差异，报错；④txt2img+upscale+compare 正向：
     * 14 节点、CR Simple Image Compare 合成、BEFORE/AFTER 标签、sink 接合成图；
     * ⑤mode 乱写 → 报不支持。
     */
    private static void testSinks() throws Exception {
        // 反向①：预览和保存都关，图没有出口。
        WorkflowGraph none = defaultGraph();
        none.findNode("preview").setEnabled(false);
        none.findNode("save").setEnabled(false);
        WorkflowException ex = expectWorkflowError("没有任何启用的输出 sink 应报错",
            () -> WorkflowCompiler.compile(none, baseCtx()));
        expect(ex.getMessage().contains("输出节点"), "应提示没有启用的输出节点：" + ex.getMessage());

        // 反向②：compare 不是 sink——它产图但仍需 preview/save 接住落地。
        WorkflowGraph compareOnly = defaultGraph();
        compareOnly.findNode("preview").setEnabled(false);
        compareOnly.findNode("save").setEnabled(false);
        compareOnly.findNode("compare").setEnabled(true);
        WorkflowException ex2 = expectWorkflowError("仅 compare 应报错",
            () -> WorkflowCompiler.compile(compareOnly, baseCtx()));
        expect(ex2.getMessage().contains("compare_image") && ex2.getMessage().contains("preview_image"),
            "应说明 compare 合成的图还需 preview/save 接住：" + ex2.getMessage());

        // 默认 txt2img 没有前后差异：直接开 compare 应报中文错
        WorkflowGraph noDiff = defaultGraph();
        noDiff.findNode("compare").setEnabled(true);
        WorkflowException ex4 = expectWorkflowError("txt2img 无前后差异时 compare 应报错",
            () -> WorkflowCompiler.compile(noDiff, baseCtx()));
        expect(ex4.getMessage().contains("前后差异"), "应说明 compare 需要 img2img/放大/细节修复：" + ex4.getMessage());

        // 文生图 + 放大 + 对比：CR Simple Image Compare 合成并接到 sinks
        WorkflowGraph withCompare = defaultGraph();
        withCompare.findNode("upscale").setEnabled(true);
        withCompare.findNode("upscale").setParam("model", "2x-AnimeSharpV4_RCAN.safetensors");
        withCompare.findNode("compare").setEnabled(true);
        withCompare.findNode("compare").setParam("mode", "before_vs_after");
        WorkflowValidator.validate(withCompare, baseCtx());
        Map<String, Object> api = WorkflowCompiler.compile(withCompare, baseCtx());
        expect(api.size() == 14, "默认 11 节点 + upscale 2 + compare 1 = 14，实际 " + api.size());
        expect(Json.stringify(api).contains("CR Simple Image Compare"),
            "对比合成应编译为 CR Simple Image Compare 节点");
        Map<String, Object> cmp = inputs(api, "compare_side_by_side");
        expectRef(cmp.get("image1"), "vae_decode", 0, "compare.image1 = 放大前的 VAEDecode");
        expectRef(cmp.get("image2"), "upscale_apply", 0, "compare.image2 = 放大后结果");
        expect("BEFORE".equals(cmp.get("text1")) && "AFTER".equals(cmp.get("text2")), "before_vs_after 标签");
        expectRef(inputs(api, "save_image").get("images"), "compare_side_by_side", 0, "save 接合成结果");
        expectRef(inputs(api, "preview_image").get("images"), "compare_side_by_side", 0, "preview 接合成结果");

        // 反向③：mode 写成不存在的 diagonal。
        WorkflowGraph badMode = defaultGraph();
        badMode.findNode("upscale").setEnabled(true);
        badMode.findNode("upscale").setParam("model", "2x-AnimeSharpV4_RCAN.safetensors");
        badMode.findNode("compare").setEnabled(true);
        badMode.findNode("compare").setParam("mode", "diagonal");
        WorkflowException ex3 = expectWorkflowError("compare mode 非法应报错",
            () -> WorkflowCompiler.compile(badMode, baseCtx()));
        expect(ex3.getMessage().contains("mode"), "应提示 compare mode 不支持：" + ex3.getMessage());
    }

    /**
     * 组⑤-4：img2img 的 source_vs_result 对比。image1 接 LoadImage 源图、
     * image2 接结果，标签 SOURCE/RESULT，合成节点同样是 CR Simple Image Compare。
     */
    private static void testCompareImg2Img() throws Exception {
        WorkflowGraph g = disableTxt2Img(); // 换成 img2img 起点（自带 source.png）
        g.findNode("compare").setEnabled(true);
        g.findNode("compare").setParam("mode", "source_vs_result");
        Map<String, Object> api = WorkflowCompiler.compile(g, baseCtx());
        Map<String, Object> cmp = inputs(api, "compare_side_by_side");
        expectRef(cmp.get("image1"), "load_image", 0, "img2img compare.image1 = LoadImage 源图");
        expectRef(cmp.get("image2"), "vae_decode", 0, "img2img compare.image2 = 结果");
        expect("SOURCE".equals(cmp.get("text1")) && "RESULT".equals(cmp.get("text2")), "source_vs_result 标签");
        expect("CR Simple Image Compare".equals(((Map<?, ?>) api.get("compare_side_by_side")).get("class_type")),
            "img2img 对比合成同样用 CR Simple Image Compare");
    }

    /** 组⑥-1：双起点报错——默认 gen(txt2img) 之外再加一个启用的 img2img，必须拦「只允许一个」。 */
    private static void testDualStarter() throws Exception {
        WorkflowGraph g = defaultGraph();
        g.addNode(new WorkflowNode("img", NodeType.IMG2IMG, mapOf("image", "source.png")));
        WorkflowException ex = expectWorkflowError("txt2img 与 img2img 同时启用应报错",
            () -> WorkflowCompiler.compile(g, baseCtx()));
        expect(ex.getMessage().contains("起始节点"), "应提示起始节点数量错误：" + ex.getMessage());
        expect(ex.getMessage().contains("只允许启用一个"), "应明确第一版只允许一个起始节点：" + ex.getMessage());
    }

    /** 组⑥-2：零起点报错——关掉唯一的 gen，消息要说「缺少」并列出两种可选类型。 */
    private static void testNoStarter() throws Exception {
        WorkflowGraph g = defaultGraph();
        g.findNode("gen").setEnabled(false);
        WorkflowException ex = expectWorkflowError("没有起始节点应报错",
            () -> WorkflowCompiler.compile(g, baseCtx()));
        expect(ex.getMessage().contains("缺少起始节点"), "应提示缺少起始节点：" + ex.getMessage());
        expect(ex.getMessage().contains("txt2img") && ex.getMessage().contains("img2img"),
            "应说明可用的起始节点类型：" + ex.getMessage());
    }

    /**
     * 组⑥-3：未知节点类型。ofRawType 故意造一个注册表里没有的类型：
     * 直接校验要报错，JSON 往返一圈后再校验仍要报错（未知类型信息不能在序列化中丢失）。
     */
    private static void testUnknownType() throws Exception {
        WorkflowGraph g = defaultGraph();
        g.addNode(WorkflowNode.ofRawType("mystery", "totally_unknown_type"));
        WorkflowException ex = expectWorkflowError("未知节点类型应报错", () -> WorkflowValidator.validate(g));
        expect(ex.getMessage().contains("未知节点类型") && ex.getMessage().contains("totally_unknown_type"),
            "应中文提示未知节点类型：" + ex.getMessage());

        WorkflowException loaded = expectWorkflowError("未知节点类型从 JSON 加载后也应校验失败", () -> {
            WorkflowGraph fromJson = WorkflowGraph.fromJson(g.toJson());
            WorkflowValidator.validate(fromJson);
        });
        expect(loaded.getMessage().contains("未知节点类型"), "JSON 往返后仍应报未知节点类型：" + loaded.getMessage());
    }

    /** 组⑥-4：重复节点 id——再加一个叫 pos 的节点，校验器必须点名冲突 id。 */
    private static void testDuplicateId() throws Exception {
        WorkflowGraph g = defaultGraph();
        g.addNode(new WorkflowNode("pos", NodeType.PROMPT_POSITIVE, mapOf("text", "duplicate")));
        WorkflowException ex = expectWorkflowError("重复节点 id 应报错", () -> WorkflowValidator.validate(g));
        expect(ex.getMessage().contains("重复") && ex.getMessage().contains("pos"),
            "应中文提示重复 id：" + ex.getMessage());
    }

    /**
     * 组⑥-5：数值越界表驱动测试。八组 {参数名, 非法值, 消息关键词}：
     * 宽 0/非 8 倍数、高负数、步数 0/101、CFG -1/31、批次 0。
     * 每组独立建图改参编译，验证必抛错且消息含对应中文关键词（表驱动：加用例只添一行）。
     */
    private static void testBadNumbers() throws Exception {
        Object[][] cases = {
            {"width", 0, "宽度"},
            {"width", 100, "宽度"},      // 100 不是 8 的倍数
            {"height", -8, "高度"},
            {"steps", 0, "步数"},
            {"steps", 101, "步数"},
            {"cfg", -1.0, "CFG"},
            {"cfg", 31.0, "CFG"},
            {"batchSize", 0, "batchSize"}
        };
        for (Object[] c : cases) {
            WorkflowGraph g = defaultGraph(); // 每组新图：互不污染
            g.findNode("gen").setParam((String) c[0], c[1]);
            WorkflowException ex = expectWorkflowError("非法 " + c[0] + "=" + c[1] + " 应报错",
                () -> WorkflowCompiler.compile(g, baseCtx()));
            expect(ex.getMessage().contains((String) c[2]),
                "错误信息应包含「" + c[2] + "」，实际：" + ex.getMessage());
        }
    }

    /**
     * 组⑥-6：正面提示词必填。节点 text 全空格 → 报错；但同一张图配上 ctx.positive
     * 就能编译通过——证明覆盖优先级高于节点空值（空白节点不挡 ctx 供词）。
     */
    private static void testPromptRequired() throws Exception {
        WorkflowGraph g = defaultGraph();
        g.findNode("pos").setParam("text", "   ");
        WorkflowException ex = expectWorkflowError("空白正面提示词应报错",
            () -> WorkflowCompiler.compile(g, baseCtx()));
        expect(ex.getMessage().contains("正面提示词"), "应提示正面提示词不能为空：" + ex.getMessage());

        CompileContext ctx = baseCtx().setPositive("ctx supplied positive");
        Map<String, Object> api = WorkflowCompiler.compile(g, ctx);
        expect("ctx supplied positive".equals(inputs(api, "pos_encode").get("text")),
            "节点 text 为空时 ctx.positive 仍可提供提示词");
    }

    /**
     * 组⑥-7：模型名缺失/空白。①完全空 ctx → 先报 UNet 缺失（解析顺序决定谁先报）；
     * ②表驱动四种字段各自置空白 → 都报「XX 不能为空」。核心契约：绝不输出占位符兜底。
     */
    private static void testMissingModels() throws Exception {
        WorkflowGraph g = defaultGraph();
        WorkflowException noCtx = expectWorkflowError("ctx 未提供模型名应报错",
            () -> WorkflowCompiler.compile(g, new CompileContext()));
        expect(noCtx.getMessage().contains("UNet 模型名"), "应先提示 UNet 模型名缺失：" + noCtx.getMessage());

        String[][] cases = {
            {"unet", "UNet 模型名"}, {"clip", "CLIP 模型名"}, {"vae", "VAE 模型名"}, {"clipType", "CLIP 类型"}
        };
        for (String[] c : cases) {
            CompileContext ctx = baseCtx();
            // switch 表达式按字段名把对应项置空白，其余保持有效——单变量隔离定位。
            switch (c[0]) {
                case "unet" -> ctx.setUnetName("   ");
                case "clip" -> ctx.setClipName(" ");
                case "vae" -> ctx.setVaeName("");
                default -> ctx.setClipType("  ");
            }
            WorkflowException ex = expectWorkflowError(c[1] + " 空白应报错",
                () -> WorkflowCompiler.compile(g, ctx));
            expect(ex.getMessage().contains(c[1]), "消息应包含「" + c[1] + "」：" + ex.getMessage());
            expect(ex.getMessage().contains("不能为空"), "消息应说明为空：" + ex.getMessage());
        }
    }

    /**
     * 组⑥-8：API JSON 文本质量。①旧模板的 11 种 __XXX__ 占位符一个都不许残留
     * （编译器必须全部填成真值）；②parse → stringify 往返稳定；③节点数 11；
     * ④toJson(compile(...)) 与 compileToJson 两条路径产物一致。
     */
    private static void testApiJson() throws Exception {
        WorkflowGraph g = defaultGraph();
        CompileContext ctx = baseCtx();
        String json = WorkflowCompiler.compileToJson(g, ctx);
        for (String token : List.of("__UNET__", "__CLIP__", "__VAE__", "__CLIP_TYPE__", "__POSITIVE__",
            "__NEGATIVE__", "__WIDTH__", "__HEIGHT__", "__STEPS__", "__CFG__", "__SEED__")) {
            expect(!json.contains(token), "编译结果不应留占位符 " + token);
        }
        expect(json.contains("\"KSampler\""), "API JSON 应含 KSampler");
        Object parsed = Json.parse(json);
        String again = Json.stringify(parsed);
        expect(json.equals(again), "编译结果 JSON 应可 parse → stringify 往返");
        expect(Json.asObject(parsed).size() == 11, "解析后的 API 节点数应为 11");
        expect(json.equals(WorkflowCompiler.toJson(WorkflowCompiler.compile(g, ctx))),
            "toJson(Map) 与 compileToJson 应一致");
    }

    /**
     * 组⑦-1：img2img 正向全链。LoadImage + VAEEncode 替代 EmptyLatentImage，
     * KSampler.latent_image 接 VAEEncode、denoise 取节点 params 的 0.45，
     * 解码和双输出接线与 txt2img 相同；最后带 ctx 完整校验也要过。
     */
    private static void testImg2Img() throws Exception {
        WorkflowGraph g = disableTxt2Img();
        Map<String, Object> api = WorkflowCompiler.compile(g, baseCtx());
        expect(classNodes(api, "LoadImage").size() == 1, "img2img 应产出 LoadImage");
        expect(classNodes(api, "VAEEncode").size() == 1, "img2img 应产出 VAEEncode");
        expect(classNodes(api, "EmptyLatentImage").isEmpty(), "img2img 不应产出 EmptyLatentImage");
        expect("source.png".equals(inputs(api, "load_image").get("image")), "LoadImage.image 应取节点 image");
        Map<String, Object> enc = inputs(api, "vae_encode");
        expectRef(enc.get("pixels"), "load_image", 0, "VAEEncode.pixels 应接 LoadImage 的 IMAGE 输出 0");
        expectRef(enc.get("vae"), "vae", 0, "VAEEncode.vae 应接 VAELoader");
        Map<String, Object> ks = inputs(api, "ksampler");
        expectRef(ks.get("latent_image"), "vae_encode", 0, "KSampler.latent_image 应接 VAEEncode");
        expectDouble(ks.get("denoise"), 0.45, "img2img denoise 应取节点 params");
        expectDouble(ks.get("cfg"), 1.0, "img2img cfg 默认值");
        expectRef(inputs(api, "vae_decode").get("samples"), "ksampler", 0, "VAEDecode.samples");
        expectRef(inputs(api, "save_image").get("images"), "vae_decode", 0, "SaveImage.images");
        expectRef(inputs(api, "preview_image").get("images"), "vae_decode", 0, "PreviewImage.images");
        WorkflowValidator.validate(g, baseCtx());
    }

    /**
     * 组⑦-2：img2img 覆盖与报错四连。①ctx.imageName/denoise 压过节点值；
     * ②ctx 显式空白 imageName 报缺图；③节点 image 清空且 ctx 未给也报缺图；
     * ④节点 denoise=1.5 与 ctx denoise=-0.1 两条越界路径都报 denoise 不合理。
     */
    private static void testImg2ImgErrors() throws Exception {
        WorkflowGraph g = disableTxt2Img();
        WorkflowNode img = g.findNode("img");
        CompileContext ctx = baseCtx().setImageName("ctx_source.png").setDenoise(0.6).setSeed(31415);
        Map<String, Object> api = WorkflowCompiler.compile(g, ctx);
        expect("ctx_source.png".equals(inputs(api, "load_image").get("image")), "ctx.imageName 应覆盖节点 image");
        expectDouble(inputs(api, "ksampler").get("denoise"), 0.6, "ctx.denoise 应覆盖节点 denoise");

        // 反向①：ctx 显式给了但全空格——显式空白不回落节点，直接报错。
        CompileContext blankImage = baseCtx().setImageName("   ");
        WorkflowException ex = expectWorkflowError("空白 imageName 应报错",
            () -> WorkflowCompiler.compile(g, blankImage));
        expect(ex.getMessage().contains("图生图") && ex.getMessage().contains("图片"),
            "应提示图生图缺少输入图片：" + ex.getMessage());

        // 反向②：节点 image 清空 + ctx 未给 → 两级都没值。
        img.setParam("image", "");
        WorkflowException ex2 = expectWorkflowError("节点 image 为空且 ctx 未给应报错",
            () -> WorkflowCompiler.compile(g, baseCtx()));
        expect(ex2.getMessage().contains("图生图缺少输入图片"), "应提示缺图：" + ex2.getMessage());

        // 反向③：节点 denoise 越界（>1）。
        img.setParam("image", "source.png");
        img.setParam("denoise", 1.5);
        WorkflowException ex3 = expectWorkflowError("img2img denoise 越界应报错",
            () -> WorkflowCompiler.compile(g, baseCtx()));
        expect(ex3.getMessage().contains("denoise"), "应提示 denoise 不合理：" + ex3.getMessage());

        // 反向④：ctx denoise 越界（<0）——覆盖值同样要过范围校验。
        CompileContext badDenoise = baseCtx().setDenoise(-0.1);
        WorkflowException ex4 = expectWorkflowError("ctx denoise 越界应报错",
            () -> WorkflowCompiler.compile(g, badDenoise));
        expect(ex4.getMessage().contains("denoise"), "应提示 ctx denoise 不合理：" + ex4.getMessage());
    }

    /**
     * 组⑦-3：upscale 正向（SD 放大 = UltimateSDUpscale）。启用节点并给模型名后产出
     * UpscaleModelLoader + UltimateSDUpscale 两节点：图像接上一级 IMAGE、模型/正负条件/VAE
     * 接主链，默认参数为常用 turbo 档（2x / 4 步 / denoise 0.14 / cfg 与采样器跟随主采样），
     * 双 sink 改接放大输出。
     */
    private static void testUpscale() throws Exception {
        WorkflowGraph g = defaultGraph();
        WorkflowNode up = g.findNode("upscale");
        up.setEnabled(true);
        up.setParam("model", "4x-AnimeSharp.safetensors");
        Map<String, Object> api = WorkflowCompiler.compile(g, baseCtx());
        expect(classNodes(api, "UpscaleModelLoader").size() == 1, "应产出 1 个 UpscaleModelLoader");
        expect(classNodes(api, "UltimateSDUpscale").size() == 1, "应产出 1 个 UltimateSDUpscale");
        expect(classNodes(api, "ImageUpscaleWithModel").isEmpty(), "不应再产出纯放大的 ImageUpscaleWithModel");
        expect("4x-AnimeSharp.safetensors".equals(inputs(api, "upscale_loader").get("model_name")),
            "UpscaleModelLoader.model_name");
        Map<String, Object> upIn = inputs(api, "upscale_apply");
        expectRef(upIn.get("upscale_model"), "upscale_loader", 0, "UltimateSDUpscale.upscale_model");
        expectRef(upIn.get("image"), "vae_decode", 0, "UltimateSDUpscale.image 应接前一级 IMAGE");
        expectRef(upIn.get("model"), "cfg_zero", 0, "UltimateSDUpscale.model 应接主采样模型");
        expectRef(upIn.get("positive"), "pos_encode", 0, "UltimateSDUpscale.positive");
        expectRef(upIn.get("negative"), "neg_encode", 0, "UltimateSDUpscale.negative");
        expectRef(upIn.get("vae"), "vae", 0, "UltimateSDUpscale.vae");
        expectInt(upIn.get("upscale_by"), 2, "默认 upscale_by=2");
        expectInt(upIn.get("steps"), 4, "默认重绘 steps=4");
        expectDouble(upIn.get("denoise"), 0.14, "默认重绘 denoise=0.14");
        expectInt(upIn.get("cfg"), 1, "cfg 跟随主采样（默认 1.0）");
        expect("er_sde".equals(upIn.get("sampler_name")), "sampler_name 跟随主采样：" + upIn.get("sampler_name"));
        expect("simple".equals(upIn.get("scheduler")), "scheduler 跟随主采样：" + upIn.get("scheduler"));
        expect("Linear".equals(upIn.get("mode_type")), "默认分块模式 Linear");
        expectInt(upIn.get("tile_width"), 832, "默认分块宽 = 主图宽 832");
        expectInt(upIn.get("tile_height"), 1216, "默认分块高 = 主图高 1216");
        expectInt(upIn.get("mask_blur"), 16, "mask_blur");
        expectInt(upIn.get("tile_padding"), 64, "tile_padding");
        expect("Half Tile + Intersections".equals(upIn.get("seam_fix_mode")), "seam_fix_mode");
        expectDouble(upIn.get("seam_fix_denoise"), 0.42, "seam_fix_denoise");
        expect(Boolean.TRUE.equals(upIn.get("force_uniform_tiles")), "force_uniform_tiles=true");
        expect(Boolean.FALSE.equals(upIn.get("tiled_decode")), "tiled_decode=false");
        expectRef(inputs(api, "save_image").get("images"), "upscale_apply", 0, "SaveImage 应接放大后的图");
        expectRef(inputs(api, "preview_image").get("images"), "upscale_apply", 0, "PreviewImage 应接放大后的图");
        WorkflowValidator.validate(g, baseCtx());
    }

    /**
     * 组⑦-4：upscale 模型名的取值与报错。①启用但 model 默认空 → 报错；
     * ②ctx.upscaleModelName 可供名救活；③ctx 显式空白仍报错（不回落节点）；
     * ④ctx 未覆盖时取节点 model——三级优先级在扩展节点上同样成立。
     */
    private static void testUpscaleErrors() throws Exception {
        WorkflowGraph g = defaultGraph();
        WorkflowNode up = g.findNode("upscale");
        up.setEnabled(true); // 默认 model 为 ""
        WorkflowException ex = expectWorkflowError("放大模型名为空应报错",
            () -> WorkflowCompiler.compile(g, baseCtx()));
        expect(ex.getMessage().contains("放大模型名"), "应提示放大模型名为空：" + ex.getMessage());

        CompileContext ctx = baseCtx().setUpscaleModelName("4x-ctx.pth");
        Map<String, Object> api = WorkflowCompiler.compile(g, ctx);
        expect("4x-ctx.pth".equals(inputs(api, "upscale_loader").get("model_name")),
            "ctx.upscaleModelName 应能提供模型名");

        up.setParam("model", "4x-node.pth");
        WorkflowException ex2 = expectWorkflowError("ctx 显式给空白放大模型应报错",
            () -> WorkflowCompiler.compile(g, baseCtx().setUpscaleModelName("  ")));
        expect(ex2.getMessage().contains("放大模型名"), "ctx 空白应报放大模型名：" + ex2.getMessage());
        Map<String, Object> nodeApi = WorkflowCompiler.compile(g, baseCtx());
        expect("4x-node.pth".equals(inputs(nodeApi, "upscale_loader").get("model_name")),
            "ctx 未覆盖时应取节点 model");
        WorkflowValidator.validate(g);
    }

    /**
     * 组⑦-4b：SD 放大参数覆盖与校验。节点 params 可改 upscaleBy / steps / denoise /
     * modeType / tileWidth / tileHeight；越界或非法枚举编译期抛中文错误。
     */
    private static void testUpscaleParams() throws Exception {
        WorkflowGraph g = defaultGraph();
        WorkflowNode up = g.findNode("upscale");
        up.setEnabled(true);
        up.setParam("model", "4x-AnimeSharp.safetensors");
        up.setParam("upscaleBy", 1.5);
        up.setParam("steps", 8);
        up.setParam("denoise", 0.25);
        up.setParam("modeType", "Chess");
        up.setParam("tileWidth", 1024);
        up.setParam("tileHeight", 768);
        Map<String, Object> api = WorkflowCompiler.compile(g, baseCtx());
        Map<String, Object> upIn = inputs(api, "upscale_apply");
        expectDouble(upIn.get("upscale_by"), 1.5, "upscale_by 覆盖");
        expectInt(upIn.get("steps"), 8, "SD 重绘 steps 覆盖");
        expectDouble(upIn.get("denoise"), 0.25, "SD 重绘 denoise 覆盖");
        expect("Chess".equals(upIn.get("mode_type")), "mode_type 覆盖");
        expectInt(upIn.get("tile_width"), 1024, "tile_width 覆盖");
        expectInt(upIn.get("tile_height"), 768, "tile_height 覆盖");

        up.setParam("denoise", 1.5);
        WorkflowException ex = expectWorkflowError("denoise 越界应报错",
            () -> WorkflowCompiler.compile(g, baseCtx()));
        expect(ex.getMessage().contains("denoise"), "应提示 denoise 越界：" + ex.getMessage());

        g.findNode("upscale").setParam("denoise", 0.14);
        g.findNode("upscale").setParam("modeType", "Diagonal");
        WorkflowException ex2 = expectWorkflowError("modeType 非法应报错",
            () -> WorkflowCompiler.compile(g, baseCtx()));
        expect(ex2.getMessage().contains("modeType"), "应提示 modeType 非法：" + ex2.getMessage());
    }

    /**
     * 组⑦-5：adetailer 正向大用例。验证 UltralyticsDetectorProvider + FaceDetailer
     * 两节点、31 个必需输入一个不少（required 集合 containsAll）、七路 ref 接线、
     * 节点显式参数（denoise/bboxThreshold）生效、采样五件套默认复用主链值、
     * 各布尔/枚举默认值正确、双 sink 改接 FaceDetailer 输出。
     */
    private static void testAdetailer() throws Exception {
        WorkflowGraph g = defaultGraph();
        WorkflowNode det = g.findNode("detail");
        det.setEnabled(true);
        det.setParam("detector", "bbox/face_yolov8m.pt");
        det.setParam("denoise", 0.4);
        det.setParam("bboxThreshold", 0.35);
        CompileContext ctx = baseCtx().setSeed(4242);
        Map<String, Object> api = WorkflowCompiler.compile(g, ctx);
        expect(classNodes(api, "UltralyticsDetectorProvider").size() == 1, "应产出 1 个 UltralyticsDetectorProvider");
        expect(classNodes(api, "FaceDetailer").size() == 1, "应产出 1 个 FaceDetailer");
        expect("bbox/face_yolov8m.pt".equals(inputs(api, "adetailer_detector").get("model_name")),
            "UltralyticsDetectorProvider.model_name");
        expect(classNodes(api, "CLIPTextEncode").size() == 2, "adetailer 默认复用主提示词的 2 个 CLIPTextEncode");

        // FaceDetailer 真实必需输入清单（对照插件签名）：缺任何一个 ComfyUI 都会拒收。
        Set<String> required = Set.of(
            "image", "model", "clip", "vae", "guide_size", "guide_size_for", "max_size", "seed", "steps", "cfg",
            "sampler_name", "scheduler", "positive", "negative", "denoise", "feather", "noise_mask", "force_inpaint",
            "bbox_threshold", "bbox_dilation", "bbox_crop_factor", "sam_detection_hint", "sam_dilation",
            "sam_threshold", "sam_bbox_expansion", "sam_mask_hint_threshold", "sam_mask_hint_use_negative",
            "drop_size", "bbox_detector", "wildcard", "cycle");
        Map<String, Object> in = inputs(api, "adetailer_face_detailer");
        expect(in.keySet().containsAll(required), "FaceDetailer 缺少必需输入："
            + minus(required, in.keySet())); // 失败时打印具体缺哪几个键
        // 七路连线：图/模型/编码器/VAE/正负条件/检测器。
        expectRef(in.get("image"), "vae_decode", 0, "FaceDetailer.image 应接前一级 VAEDecode");
        expectRef(in.get("model"), "cfg_zero", 0, "FaceDetailer.model 应接 CFGZeroStar");
        expectRef(in.get("clip"), "clip", 0, "FaceDetailer.clip 应接 CLIPLoader");
        expectRef(in.get("vae"), "vae", 0, "FaceDetailer.vae 应接 VAELoader");
        expectRef(in.get("positive"), "pos_encode", 0, "FaceDetailer.positive 应接正面 conditioning");
        expectRef(in.get("negative"), "neg_encode", 0, "FaceDetailer.negative 应接负面 conditioning");
        expectRef(in.get("bbox_detector"), "adetailer_detector", 0, "FaceDetailer.bbox_detector");
        // 节点显式配的两项生效。
        expectDouble(in.get("denoise"), 0.4, "FaceDetailer.denoise");
        expectDouble(in.get("bbox_threshold"), 0.35, "FaceDetailer.bbox_threshold");
        // 采样五件套没配 → 复用主链（seed 用 ctx 的 4242，其余用默认图/默认常量）。
        expectInt(in.get("seed"), 4242, "FaceDetailer.seed 默认复用主 seed");
        expectInt(in.get("steps"), 10, "FaceDetailer.steps 默认复用主 steps");
        expectDouble(in.get("cfg"), 1.0, "FaceDetailer.cfg 默认复用主 cfg");
        expect("er_sde".equals(in.get("sampler_name")), "FaceDetailer.sampler_name 默认复用主 sampler");
        expect("simple".equals(in.get("scheduler")), "FaceDetailer.scheduler 默认复用主 scheduler");
        // 尺寸/布尔/枚举的出厂默认值。
        expectDouble(in.get("guide_size"), 512.0, "FaceDetailer guide_size 默认 512");
        expectDouble(in.get("max_size"), 1024.0, "FaceDetailer max_size 默认 1024");
        expect(Boolean.TRUE.equals(in.get("guide_size_for")), "FaceDetailer guide_size_for 默认 true");
        expect(Boolean.TRUE.equals(in.get("noise_mask")) && Boolean.TRUE.equals(in.get("force_inpaint")),
            "FaceDetailer noise_mask/force_inpaint 默认 true");
        expect("center-1".equals(in.get("sam_detection_hint")), "sam_detection_hint 默认 center-1");
        expect("False".equals(in.get("sam_mask_hint_use_negative")), "sam_mask_hint_use_negative 默认 False");
        // 双 sink 改接修复输出。
        expectRef(inputs(api, "save_image").get("images"), "adetailer_face_detailer", 0, "SaveImage 应接 FaceDetailer 输出 0");
        expectRef(inputs(api, "preview_image").get("images"), "adetailer_face_detailer", 0,
            "PreviewImage 应接 FaceDetailer 输出 0");
        WorkflowValidator.validate(g, ctx);
    }

    /**
     * 组⑦-6：adetailer 独立提示词。只配 positive（negative 空串）：应新增恰好
     * 1 个 adetailer_pos_encode（共 3 个 CLIPTextEncode），FaceDetailer.positive
     * 接独立编码、negative 仍复用主编码——「配了才建，没配复用」的按需生成语义。
     */
    private static void testAdetailerPrompts() throws Exception {
        WorkflowGraph g = defaultGraph();
        WorkflowNode det = g.findNode("detail");
        det.setEnabled(true);
        det.setParam("detector", "bbox/face_yolov8m.pt");
        det.setParam("positive", "detailed face, refined eyes");
        det.setParam("negative", "");
        Map<String, Object> api = WorkflowCompiler.compile(g, baseCtx());
        expect(classNodes(api, "CLIPTextEncode").size() == 3, "独立 positive 应额外新增 1 个 CLIPTextEncode");
        expect(api.containsKey("adetailer_pos_encode"), "应生成 adetailer_pos_encode");
        expect(!api.containsKey("adetailer_neg_encode"), "negative 为空时应复用主 negative，不新增编码");
        expect("detailed face, refined eyes".equals(inputs(api, "adetailer_pos_encode").get("text")),
            "adetailer 独立 positive 文本");
        expectRef(inputs(api, "adetailer_pos_encode").get("clip"), "clip", 0, "adetailer 独立编码使用同一 CLIP");
        Map<String, Object> in = inputs(api, "adetailer_face_detailer");
        expectRef(in.get("positive"), "adetailer_pos_encode", 0, "FaceDetailer.positive 应接独立编码");
        expectRef(in.get("negative"), "neg_encode", 0, "FaceDetailer.negative 应复用主编码");
    }

    /**
     * 组⑦-7：adetailer 检测模型来源四条。①启用但 detector 默认空 → 报错；
     * ②ctx.detectorModelName 覆盖生效；③ctx 未覆盖时取节点 detector；
     * ④ctx 显式空白仍报错。与 upscale 组同构，钉死扩展节点的三级优先级。
     */
    private static void testAdetailerModel() throws Exception {
        WorkflowGraph g = defaultGraph();
        WorkflowNode det = g.findNode("detail");
        det.setEnabled(true); // 默认 detector 空
        WorkflowException ex = expectWorkflowError("adetailer 缺检测模型应报错",
            () -> WorkflowCompiler.compile(g, baseCtx()));
        expect(ex.getMessage().contains("检测模型") && ex.getMessage().contains("detector"),
            "应提示缺少 detector：" + ex.getMessage());

        CompileContext ctx = baseCtx().setDetectorModelName("bbox/ctx_face.pt");
        Map<String, Object> api = WorkflowCompiler.compile(g, ctx);
        expect("bbox/ctx_face.pt".equals(inputs(api, "adetailer_detector").get("model_name")),
            "ctx.detectorModelName 应覆盖 detector");
        expectRef(inputs(api, "adetailer_face_detailer").get("bbox_detector"), "adetailer_detector", 0,
            "FaceDetailer.bbox_detector 应指向 detector provider");

        det.setParam("detector", "bbox/node_face.pt");
        Map<String, Object> nodeApi = WorkflowCompiler.compile(g, baseCtx());
        expect("bbox/node_face.pt".equals(inputs(nodeApi, "adetailer_detector").get("model_name")),
            "ctx 未覆盖时应取节点 detector");

        WorkflowException ex2 = expectWorkflowError("ctx 显式空白 detector 应报错",
            () -> WorkflowCompiler.compile(g, baseCtx().setDetectorModelName(" ")));
        expect(ex2.getMessage().contains("检测模型"), "ctx 空白应报检测模型：" + ex2.getMessage());
    }

    /**
     * 组⑦-8：adetailer + upscale 串联顺序。同时启用两者时 IMAGE 链必须是
     * VAEDecode → FaceDetailer → UltimateSDUpscale → sinks（先修脸再放大，
     * 顺序反了会把修复瑕疵一起放大）——验证 buildApi 的游标传递顺序。
     */
    private static void testDetailerThenUpscale() throws Exception {
        WorkflowGraph g = defaultGraph();
        WorkflowNode det = g.findNode("detail");
        det.setEnabled(true);
        det.setParam("detector", "bbox/face_yolov8m.pt");
        WorkflowNode up = g.findNode("upscale");
        up.setEnabled(true);
        up.setParam("model", "4x-AnimeSharp.safetensors");
        Map<String, Object> api = WorkflowCompiler.compile(g, baseCtx());
        expectRef(inputs(api, "adetailer_face_detailer").get("image"), "vae_decode", 0,
            "FaceDetailer.image 应接 starter 的 VAEDecode");
        expectRef(inputs(api, "upscale_apply").get("image"), "adetailer_face_detailer", 0,
            "UltimateSDUpscale.image 应接 FaceDetailer 输出 0");
        expectRef(inputs(api, "upscale_apply").get("model"), "cfg_zero", 0,
            "UltimateSDUpscale.model 应接主采样模型");
        expectRef(inputs(api, "save_image").get("images"), "upscale_apply", 0, "SaveImage 应接放大后的图");
        expectRef(inputs(api, "preview_image").get("images"), "upscale_apply", 0, "PreviewImage 应接放大后的图");
        WorkflowValidator.validate(g, baseCtx());
    }

    // =====================================================================================
    // helpers（测试工具箱：建图/断言/API 检查/旧模板对照，全部私有静态）

    /** 每个用例的起点：从磁盘重新加载默认图（各组独立副本，改图互不影响）。 */
    private static WorkflowGraph defaultGraph() throws WorkflowException {
        return WorkflowGraph.load(repoRoot.resolve("data/workflow_defs/anima_default.json"));
    }

    /** 标准上下文：三个模型名 + 固定 seed=42（可复现）；其余全靠节点 params/默认值。 */
    private static CompileContext baseCtx() {
        return new CompileContext()
            .setUnetName(UNET)
            .setClipName(CLIP)
            .setVaeName(VAE)
            .setSeed(42L);
    }

    /** img2img 场景工厂：关掉默认 gen，新增启用的 img 节点（image=source.png，denoise=0.45）。 */
    private static WorkflowGraph disableTxt2Img() throws WorkflowException {
        WorkflowGraph g = defaultGraph();
        g.findNode("gen").setEnabled(false);
        WorkflowNode img = new WorkflowNode("img", NodeType.IMG2IMG);
        img.setParam("image", "source.png");
        img.setParam("denoise", 0.45);
        g.addNode(img);
        return g;
    }

    /**
     * 定位仓库根：从当前目录向上最多爬 8 层，找到同时有两个标志文件的目录。
     * 双文件判据避免误认别的同名目录；爬不到就抛中文 IllegalStateException。
     */
    private static Path findRepoRoot() {
        Path dir = Paths.get("").toAbsolutePath();
        for (int i = 0; dir != null && i < 8; i++) {
            if (Files.isRegularFile(dir.resolve("data/workflow_defs/anima_default.json"))
                && Files.isRegularFile(dir.resolve("data/workflows/anima_basic.json"))) {
                return dir;
            }
            dir = dir.getParent(); // 到盘符根时 getParent 返回 null，循环自然结束
        }
        throw new IllegalStateException("找不到 AnimaLite 仓库根目录（请从仓库根目录运行自测）");
    }

    /** 基础断言：条件为假抛 AssertionError（消息就是给用户看的中文说明）。 */
    private static void expect(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    /**
     * 反向断言：body 必须抛 WorkflowException 才算对，返回该异常供继续检查消息内容。
     * 三种结局：抛对了→返回；抛错类型→FAIL（说明代码炸的方式不对）；没抛→FAIL（该拦没拦）。
     */
    private static WorkflowException expectWorkflowError(String label, Body body) {
        try {
            body.run();
        } catch (WorkflowException e) {
            return e;
        } catch (Throwable t) {
            throw new AssertionError(label + " 应抛 WorkflowException，实际抛 "
                + t.getClass().getSimpleName() + "：" + t.getMessage());
        }
        throw new AssertionError(label + " 应失败，但正常完成");
    }

    /** 变长键值对拼 LinkedHashMap（与编译器 inputs 同款套路）：测试里造 params 用。 */
    private static Map<String, Object> mapOf(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            map.put((String) pairs[i], pairs[i + 1]);
        }
        return map;
    }

    /** 按 id 取节点对象；缺节点时报错并列出实际有哪些 id（帮定位编译产物差异）。 */
    private static Map<String, Object> node(Map<String, Object> api, String id) {
        Object raw = api.get(id);
        expect(raw instanceof Map<?, ?>, "编译结果缺少节点 " + id + "（实际节点：" + api.keySet() + "）");
        return Json.asObject(raw);
    }

    /** 按 id 取节点的 inputs 子 Map（绝大多数断言的入口）。 */
    private static Map<String, Object> inputs(Map<String, Object> api, String id) {
        Object raw = node(api, id).get("inputs");
        expect(raw instanceof Map<?, ?>, "节点 " + id + " 缺少 inputs");
        return Json.asObject(raw);
    }

    /** 按 class_type 收集全部匹配节点（验「有几个某类节点」用）。 */
    private static List<Map<String, Object>> classNodes(Map<String, Object> api, String classType) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object raw : api.values()) {
            Map<String, Object> node = Json.asObject(raw);
            if (classType.equals(node.get("class_type"))) {
                out.add(node);
            }
        }
        return out;
    }

    /** 按 class_type 收集节点 id 列表（验连线时需要 id 而不是节点体）。 */
    private static List<String> idsOfClass(Map<String, Object> api, String classType) {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, Object> entry : api.entrySet()) {
            Map<String, Object> node = Json.asObject(entry.getValue());
            if (classType.equals(node.get("class_type"))) {
                out.add(entry.getKey());
            }
        }
        return out;
    }

    /** idsOfClass 的单例版：该类必须恰有一个节点，否则断言失败。 */
    private static String idOfClass(Map<String, Object> api, String classType) {
        List<String> ids = idsOfClass(api, classType);
        expect(ids.size() == 1, "期望 1 个 " + classType + "，实际 " + ids.size());
        return ids.get(0);
    }

    /**
     * 判断一个值是不是指向 [id, slot] 的连线。槽号校验同时看 intValue 和 doubleValue：
     * 排除 0.5 这类「intValue 截断后碰巧相等」的小数混进连线。
     */
    private static boolean isRef(Object value, String id, int slot) {
        if (!(value instanceof List<?> list) || list.size() < 2) {
            return false;
        }
        if (!String.valueOf(list.get(0)).equals(id)) {
            return false;
        }
        Object slotValue = list.get(1);
        return slotValue instanceof Number number && number.intValue() == slot
            && number.doubleValue() == (double) slot;
    }

    /** 连线断言：value 必须是 ["id", slot]，失败消息带上期望与实际值。 */
    private static void expectRef(Object value, String id, int slot, String label) {
        expect(isRef(value, id, slot), label + " 应指向 [" + id + ", " + slot + "]，实际：" + value);
    }

    /** 数全图有多少处输入引用了 [id, slot]（LoRA 链测试用它抓漏接/多接）。 */
    private static int countRefs(Map<String, Object> api, String id, int slot) {
        int count = 0;
        for (Object rawNode : api.values()) {
            Map<String, Object> node = Json.asObject(rawNode);
            Map<String, Object> in = Json.asObject(node.get("inputs"));
            for (Object value : in.values()) {
                if (isRef(value, id, slot)) {
                    count++;
                }
            }
        }
        return count;
    }

    /** 取数字值（非 Number 直接断言失败）：seed 等可能是 Integer/Long，统一收成 double 再转。 */
    private static double number(Object value, String label) {
        expect(value instanceof Number, label + " 应为数字，实际：" + value);
        return ((Number) value).doubleValue();
    }

    /** 整数断言：用 doubleValue 比较，容忍 JSON 解析出的 Integer/Long/Double 包装差异。 */
    private static void expectInt(Object value, long expected, String label) {
        expect(value instanceof Number && ((Number) value).doubleValue() == (double) expected,
            label + " 期望 " + expected + "，实际：" + value);
    }

    /** 浮点断言：1e-9 容差吸收二进制浮点误差（0.1+0.2 问题），不做精确 ==。 */
    private static void expectDouble(Object value, double expected, String label) {
        expect(value instanceof Number && Math.abs(((Number) value).doubleValue() - expected) < 1e-9,
            label + " 期望 " + expected + "，实际：" + value);
    }

    /** 集合差：required - actual，报错时列出「到底缺了哪些键」（LinkedHashSet 保序好看）。 */
    private static Set<String> minus(Set<String> required, Set<String> actual) {
        java.util.Set<String> missing = new java.util.LinkedHashSet<>(required);
        missing.removeAll(actual);
        return missing;
    }

    /** 把 anima_basic.json 的占位符换成与 ctx 相同的具体值（不改磁盘模板）。 */
    private static Map<String, Object> legacyApi(CompileContext ctx, String positive, String negative) throws Exception {
        Path file = repoRoot.resolve("data/workflows/anima_basic.json");
        String json = Files.readString(file, StandardCharsets.UTF_8);
        Object parsed = Json.parse(json);
        // 占位符 → 真值映射表：整数参数转 long，与编译器产物的数字形态对齐（canonical 才比得上）。
        Map<String, Object> tokens = new LinkedHashMap<>();
        tokens.put("__UNET__", ctx.getUnetName());
        tokens.put("__CLIP__", ctx.getClipName());
        tokens.put("__CLIP_TYPE__", ctx.getClipType());
        tokens.put("__VAE__", ctx.getVaeName());
        tokens.put("__POSITIVE__", positive);
        tokens.put("__NEGATIVE__", negative);
        tokens.put("__WIDTH__", (long) ctx.getWidth());
        tokens.put("__HEIGHT__", (long) ctx.getHeight());
        tokens.put("__STEPS__", (long) ctx.getSteps());
        tokens.put("__CFG__", ctx.getCfg());
        tokens.put("__SEED__", ctx.getSeed());
        return Json.asObject(replaceTokens(parsed, tokens));
    }

    /**
     * 递归替换占位符：字符串整串命中才换（不做子串拼接），Map/List 逐层深入，
     * 其它类型原样返回。重建容器而不是就地改：不污染 parse 出来的原树。
     */
    private static Object replaceTokens(Object value, Map<String, Object> tokens) {
        if (value instanceof String s) {
            return tokens.containsKey(s) ? tokens.get(s) : s; // 整串等于占位符才替换成对应类型值
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                out.put(String.valueOf(entry.getKey()), replaceTokens(entry.getValue(), tokens));
            }
            return out;
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>();
            for (Object item : list) {
                out.add(replaceTokens(item, tokens));
            }
            return out;
        }
        return value; // 数字/布尔/null：没有占位符概念，原样保留
    }

    /** 以某个输出节点为根，对 API 图做递归规范化（class_type + 排序后的 inputs/连线），用于与旧模板结构对照。 */
    private static String canonical(Map<String, Object> api, String id) {
        Map<String, Object> node = node(api, id);
        Map<String, Object> in = inputs(api, id);
        List<String> keys = new ArrayList<>(in.keySet());
        Collections.sort(keys); // 键排序：消除两边 inputs 书写顺序差异，只留语义
        List<String> parts = new ArrayList<>();
        for (String key : keys) {
            Object value = in.get(key);
            if (value instanceof List<?> list && list.size() >= 2 && list.get(0) instanceof String refId
                && list.get(1) instanceof Number slot) {
                // 连线：递归展开上游子树再拼槽号——节点 id 命名不同没关系，结构同构即相等。
                parts.add(key + "->" + canonical(api, refId) + "@" + slot.intValue());
            } else {
                parts.add(key + "=" + Json.stringify(value)); // 字面值：序列化后直接比
            }
        }
        return node.get("class_type") + "{" + String.join(",", parts) + "}";
    }
}
