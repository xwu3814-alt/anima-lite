package animlite.backend;

import animlite.exception.BackendException;
import animlite.model.GenParams;
import animlite.model.LoraSpec;
import animlite.model.ModelEntry;
import animlite.model.ModelKind;
import animlite.service.LocalModelCatalog;
import animlite.service.SafetyGuard;
import animlite.util.Json;
import animlite.util.Log;
import animlite.workflow.CompileContext;
import animlite.workflow.NodeType;
import animlite.workflow.WorkflowCompiler;
import animlite.workflow.WorkflowException;
import animlite.workflow.WorkflowGraph;
import animlite.workflow.WorkflowNode;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ═══ 模块 6 · 出图后端 ═══
 *
 * 【一句话】真实后端：把一次生成请求编译成 ComfyUI API JSON，通过 HTTP 提交、轮询、取图。
 * 【主流程位置】上游：模块5 TaskQueue#runTask 调 submit()/poll()；
 *              下游：调模块7 WorkflowCompiler#compile 生成 JSON、模块10 LocalModelCatalog 校验模型；
 *              对 ComfyUI 发三个端点：POST /prompt、GET /history/{id}、GET /view。
 * 【课程知识点】接口实现（implements ImageBackend）、JDK HttpClient 网络编程、超时/状态码处理、
 *              JSON 解析、volatile 可见性、文件下载 IO。
 * 【建议读法】构造器+refreshLocalChoices（选模型）→ submit()（提交）→ compileRequest()（编译+校验）
 *              → poll()（轮询）→ download()（取图）→ post/get（HTTP 封装）。
 *
 * <p>真实后端：调用本机 ComfyUI 的 HTTP API。
 *
 * 2026-12-23 起（D1/D2）：提交流程改为「节点图 → WorkflowCompiler → ComfyUI API JSON」，
 * 不再用占位符模板。底模/CLIP/VAE 来自 {@link LocalModelCatalog} 的磁盘扫描结果，
 * 提交前会用最新扫描快照校验：模型不在本地目录时不提交，给出中文错误。
 *
 * 只保留 Anima 分离式模型（UNETLoader + CLIPLoader + VAELoader + CFGZeroStar）。
 * 流程：POST /prompt 提交 -> GET /history/{id} 轮询 -> GET /view 取图。</p>
 */
public class ComfyUIBackend implements ImageBackend {

    // ── 依赖与配置（构造时确定）──
    private final String baseUrl;          // ComfyUI 地址（去掉尾部 /）
    private final Path outputDir;          // 产物下载目录 out/
    private final HttpClient http;         // JDK 自带 HTTP 客户端（连接超时 5 秒）
    private final LocalModelCatalog catalog; // 本地模型扫描结果（模块10），提交前校验用
    private final WorkflowGraph graph;     // 节点工作流定义（模块7）

    // ── 当前选中的模型（volatile：界面线程可能 selectModel，工作线程提交时读，保证可见）──
    private volatile String modelOverride; // 用户/命令行显式指定的底模名（可空）
    private volatile String model = "";    // 实际选用的底模名
    private volatile String clipName = ""; // 文本编码器名
    private volatile String clipType = "stable_diffusion"; // Anima 的 Qwen3 编码器在 CLIPLoader 里选 stable_diffusion
    private volatile String vaeName = "";  // VAE 名

    /**
     * 建后端：定地址、建 HTTP 客户端、校验 catalog/graph 非空、选默认模型。
     * 调用方：模块1 Main#createBackend。缺模型库或节点图时抛中文 BackendException。
     * @param catalog 本地模型目录扫描结果（必须来自 AppSettings 的 comfyRoot）
     * @param graph   节点工作流（data/workflow_defs/anima_default.json）
     */
    public ComfyUIBackend(String baseUrl, LocalModelCatalog catalog, WorkflowGraph graph, Path outputDir)
            throws BackendException {
        // 去掉地址尾部多余的 '/'，避免拼出 http://x//prompt
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.outputDir = outputDir;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        if (catalog == null) {
            throw new BackendException("没有本地模型库：请先在 data/settings.json 配置 comfyRoot（含 main.py 和 models/ 的 ComfyUI 根目录）");
        }
        if (graph == null) {
            throw new BackendException("没有可用的节点工作流：检查 data/workflow_defs/anima_default.json");
        }
        this.catalog = catalog;
        this.graph = graph;
        refreshLocalChoices(); // 构造即选模型，缺关键模型立刻报错（而不是等提交）
    }

    /**
     * 从本地模型扫描结果里选默认底模/CLIP/VAE；缺关键模型时直接中文报错。
     * 底模走 resolveUnet（支持用户指定）；CLIP/VAE 按名字提示挑（qwen_3_06b / qwen_image_vae）。
     */
    private void refreshLocalChoices() throws BackendException {
        // ── 底模：必须至少有一个 UNET ──
        List<ModelEntry> unets = catalog.get(ModelKind.UNET);
        if (unets.isEmpty()) {
            throw new BackendException("本地模型目录里没有 Anima 底模（diffusion_models/ 或 unet/）。扫描根："
                + catalog.getComfyRoot() + "；请在「模型 → 立即重新扫描磁盘」后重试。");
        }
        this.model = resolveUnet(modelOverride);
        // ── 文本编码器：按 hint 挑，没有就报错 ──
        ModelEntry clip = pickEntry(catalog.get(ModelKind.CLIP), "qwen_3_06b");
        if (clip == null) {
            throw new BackendException("本地模型目录里没有文本编码器（text_encoders/ 或 clip/）。扫描根："
                + catalog.getComfyRoot());
        }
        this.clipName = clip.getName();
        // ── VAE：按 hint 挑，没有就报错 ──
        ModelEntry vae = pickEntry(catalog.get(ModelKind.VAE), "qwen_image_vae");
        if (vae == null) {
            throw new BackendException("本地模型目录里没有 VAE（vae/）。扫描根：" + catalog.getComfyRoot());
        }
        this.vaeName = vae.getName();
        Log.info("节点工作流 [%s]：UNET=%s | CLIP=%s(%s) | VAE=%s | LoRA/放大节点按需启用",
            graph.getName(), model, clipName, clipType, vaeName);
    }

    /**
     * 选底模：用户指定了 preferred 就按「精确名 → 忽略大小写 → 包含」三级匹配；
     * 都没命中就保留用户给的名字（让提交前 ensureModel 给明确中文错误）。
     * 未指定时优先 anima_base，否则取列表第一个。
     */
    private String resolveUnet(String preferred) {
        List<ModelEntry> list = catalog.get(ModelKind.UNET);
        if (preferred != null && !preferred.isBlank()) {
            // 第一级：精确 / 忽略大小写匹配名字或显示名
            for (ModelEntry entry : list) {
                if (entry.getName().equals(preferred) || entry.getDisplayName().equalsIgnoreCase(preferred)
                    || entry.getName().equalsIgnoreCase(preferred)) {
                    return entry.getName();
                }
            }
            // 第二级：名字包含 preferred（宽松匹配）
            for (ModelEntry entry : list) {
                if (entry.getName().toLowerCase().contains(preferred.trim().toLowerCase())) {
                    return entry.getName();
                }
            }
            // 保留用户给的名字，让提交前的校验给出明确的中文错误
            return preferred.trim();
        }
        // 未指定：优先 anima_base
        for (ModelEntry entry : list) {
            String name = entry.getName().toLowerCase();
            if (name.contains("anima_base")) {
                return entry.getName();
            }
        }
        return list.get(0).getName(); // 都没有就取第一个
    }

    /** 按名字提示挑一个模型：含 hint 的优先，否则取第一个；空列表返回 null。 */
    private static ModelEntry pickEntry(List<ModelEntry> list, String hint) {
        if (list.isEmpty()) {
            return null;
        }
        for (ModelEntry entry : list) {
            if (entry.getName().toLowerCase().contains(hint.toLowerCase())) {
                return entry;
            }
        }
        return list.get(0);
    }

    // ---------------------------------------------------------------- 可配置后端接口
    // 下面这组是 ImageBackend 接口里「给界面下拉框用」的方法。

    /** 可用工作流列表（当前只有一个默认节点图）。 */
    @Override
    public List<String> availableWorkflows() {
        return List.of(graph.getName());
    }

    /** 选工作流：第一版固定默认图，未知名字只告警不切换。 */
    @Override
    public void selectWorkflow(String name) {
        // 第一版只有一个节点工作流（默认图）；保留接口供 GUI 下拉框使用
        if (name != null && !name.isBlank() && !name.equals(graph.getName()) && !name.equals(graph.getId())) {
            Log.warn("忽略未知工作流：%s（当前固定为 %s）", name, graph.getName());
        }
    }

    /** 可用底模列表（来自本地扫描的 UNET）。 */
    @Override
    public List<String> availableModels() {
        List<String> names = new ArrayList<>();
        for (ModelEntry entry : catalog.get(ModelKind.UNET)) {
            names.add(entry.getName());
        }
        return names;
    }

    /** 界面/命令行进底模：记下 override 并重新解析。 */
    @Override
    public void selectModel(String name) {
        this.modelOverride = name;
        this.model = resolveUnet(name);
    }

    /** 当前底模名。 */
    @Override
    public String currentModel() {
        return model;
    }

    /** 后端显示名（地址 + 底模），状态栏用。 */
    @Override
    public String name() {
        return "ComfyUI(" + baseUrl + " · " + model + ")";
    }

    /**
     * 探测 /system_stats：3 秒超时；任何失败都当作“不可用”，由 Main 决定回退 Mock。
     * 这是「默认模式自动回退离线」的判据。
     */
    @Override
    public boolean isAvailable() {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/system_stats"))
                .timeout(Duration.ofSeconds(3)).GET().build();
            return http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode() == 200;
        } catch (IOException e) {
            return false; // 连不上 = 不可用
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // 恢复中断标记
            return false;
        }
    }

    // ---------------------------------------------------------------- 编译与提交

    /** 只编译不提交（GUI「编译预览」用）；不检查 ComfyUI 是否在线。 */
    public String previewApiJson(GenerationRequest request) throws BackendException {
        return WorkflowCompiler.toJson(compileRequest(request));
    }

    /**
     * 提交一次生成：compileRequest 把请求编译成 ComfyUI API JSON → POST /prompt →
     * 返回 prompt_id 作为后续 poll 的句柄。失败会先刷新一次本地模型目录再抛中文原因。
     * 调用方：模块5 TaskQueue#runTask（工作线程里）。
     */
    @Override
    public String submit(GenerationRequest request) throws BackendException {
        // ── 第 1 步：编译成 API JSON，包成 {prompt, client_id} 请求体 ──
        Map<String, Object> api = compileRequest(request);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("prompt", api);
        body.put("client_id", "animlite"); // 标识提交方，ComfyUI 预览帧会发给这个 client
        HttpResponse<String> response;
        try {
            response = post(baseUrl + "/prompt", Json.stringify(body));
        } catch (BackendException e) {
            // 模型可能刚被改名/删除：刷新一次本地快照，下次提交可用正确名字
            catalog.refresh();
            throw e;
        }
        // ── 第 2 步：从响应里取 prompt_id（轮询句柄）──
        try {
            Map<String, Object> root = Json.asObject(Json.parse(response.body()));
            String promptId = Json.string(root, "prompt_id");
            if (promptId == null || promptId.isBlank()) {
                throw new BackendException("ComfyUI 未返回 prompt_id：" + shorten(response.body()));
            }
            return promptId;
        } catch (RuntimeException e) {
            throw new BackendException("解析 ComfyUI 提交响应失败：" + shorten(response.body()), e);
        }
    }

    /**
     * 把一次请求编译成 ComfyUI API JSON。
     * 关键点：模型必须命中刚扫描到的本地目录（失败先 refresh 再校验一次，仍失败直接中文报错，不提交半成品）。
     * 步骤：参数校验 → 文本安全校验 → 逐个 ensureModel → 复制节点图/挂 LoRA → 装 CompileContext → 编译。
     */
    private Map<String, Object> compileRequest(GenerationRequest request) throws BackendException {
        // ── 第 1 步：请求与参数校验 ──
        if (request == null || request.getParams() == null) {
            throw new BackendException("生成请求为空");
        }
        GenParams params = request.getParams();
        try {
            params.validate();
        } catch (IllegalArgumentException e) {
            throw new BackendException(e.getMessage(), e);
        }

        // ── 第 2 步：提交前的文本校验（与 TaskQueue.submit 的检查双保险）──
        SafetyGuard.Result guard = SafetyGuard.checkAll(request.getPositive(), request.getNegative());
        if (guard.isBlocked()) {
            throw new BackendException(guard.getMessage());
        }

        // ── 第 3 步：逐个校验模型在本地目录（底模/CLIP/VAE/每个 LoRA）──
        ensureModel(ModelKind.UNET, model, "底模");
        ensureModel(ModelKind.CLIP, clipName, "文本编码器");
        ensureModel(ModelKind.VAE, vaeName, "VAE");
        for (LoraSpec lora : request.getLoras()) {
            ensureModel(ModelKind.LORA, lora.getName(), "LoRA");
        }

        // ── 第 4 步：复制节点图、按需启用 LoRA 节点、装上下文、编译 ──
        try {
            WorkflowGraph runGraph = graph.copy(); // 复制一份，避免改到共享的默认图
            if (!request.getLoras().isEmpty()) {
                // 有 LoRA 才启用 LoRA 节点；找到 LORA_LOADER 类型节点
                WorkflowNode loraNode = null;
                for (WorkflowNode node : runGraph.getNodes()) {
                    if (node.getType() == NodeType.LORA_LOADER) {
                        loraNode = node;
                        break;
                    }
                }
                if (loraNode == null) {
                    throw new BackendException("当前工作流里没有 LoRA 节点，无法挂载角色卡里的 LoRA");
                }
                loraNode.setEnabled(true);
            }
            // 把请求参数 + 模型名装进编译上下文（链式 setter）
            CompileContext ctx = CompileContext.fromGenParams(params)
                .setPositive(request.getPositive())
                .setNegative(request.getNegative())
                .setLoras(request.getLoras())
                .setUnetName(model)
                .setClipName(clipName)
                .setClipType(clipType)
                .setVaeName(vaeName);
            return WorkflowCompiler.compile(runGraph, ctx); // 模块7 编译成 API JSON
        } catch (WorkflowException e) {
            throw new BackendException("节点工作流编译失败：" + e.getMessage(), e);
        }
    }

    /**
     * 校验某模型在本地扫描结果里：先查 contains，不在就 refresh 再查一次，仍不在抛中文错误。
     * 「先刷新再判」是为了容忍模型刚被加入/改名的情况，避免误报。
     */
    private void ensureModel(ModelKind kind, String name, String label) throws BackendException {
        if (name == null || name.isBlank()) {
            throw new BackendException(label + "名为空：检查工作流 / 本地模型库");
        }
        if (catalog.contains(kind, name)) {
            return; // 在目录里，通过
        }
        catalog.refresh(); // 不在？先刷新一次快照
        if (!catalog.contains(kind, name)) {
            throw new BackendException(kind.getLabel() + "不在本地模型目录：" + name
                + "。请到「模型 → 立即重新扫描磁盘」刷新后再提交。");
        }
    }

    // ---------------------------------------------------------------- 轮询与下载

    /**
     * 查询一次任务：GET /history/{id}。
     * 还没有这个 id → pending；status_str=error → failed；outputs 里有图 → 下载并 success，
     * 否则 running。优先取 type=output 的图（SaveImage），没有时接受 temp 预览图。
     * 调用方：模块5 TaskQueue#awaitResult 每 400ms 调一次。
     */
    @Override
    public TaskResult poll(String handle) throws BackendException {
        // ── 第 1 步：请求 /history/{id} 并解析 ──
        HttpResponse<String> response = get(baseUrl + "/history/" + handle);
        Map<String, Object> root;
        try {
            root = Json.asObject(Json.parse(response.body()));
        } catch (RuntimeException e) {
            throw new BackendException("解析 /history 响应失败", e);
        }
        // ── 第 2 步：history 里还没这个 id = 还在排队 ──
        if (!root.containsKey(handle)) {
            return TaskResult.pending();
        }
        Map<String, Object> entry = Json.asObject(root.get(handle));
        // ── 第 3 步：status.status_str=error = 执行失败 ──
        Object statusRaw = entry.get("status");
        if (statusRaw instanceof Map) {
            Map<String, Object> status = Json.asObject(statusRaw);
            if ("error".equals(Json.string(status, "status_str"))) {
                return TaskResult.failed("ComfyUI 执行报错：" + shorten(status.toString()));
            }
        }
        // ── 第 4 步：遍历 outputs 找图。优先 SaveImage 的 output 类型；只有缩略图/预览（temp）时也接受 ──
        Map<String, Object> outputs = Json.asObject(entry.get("outputs"));
        Map<String, Object> fallback = null; // 记下第一张非 output 图作兜底
        for (Object nodeValue : outputs.values()) {
            Map<String, Object> node = Json.asObject(nodeValue);
            Object imagesRaw = node.get("images");
            if (!(imagesRaw instanceof List<?>) || Json.asArray(imagesRaw).isEmpty()) {
                continue; // 这个节点没出图
            }
            Map<String, Object> image = Json.asObject(Json.asArray(imagesRaw).get(0));
            if ("output".equals(Json.string(image, "type", ""))) {
                // 正式产物：立即下载并返回 success
                return TaskResult.success(download(
                    Json.string(image, "filename", "output.png"),
                    Json.string(image, "subfolder", ""),
                    Json.string(image, "type", "output")));
            }
            if (fallback == null) {
                fallback = image; // 暂存预览图兜底
            }
        }
        if (fallback != null) {
            // 没有正式 output，但有预览图：也当成功（下载 temp）
            return TaskResult.success(download(
                Json.string(fallback, "filename", "output.png"),
                Json.string(fallback, "subfolder", ""),
                Json.string(fallback, "type", "temp")));
        }
        return TaskResult.running(); // 有 entry 但还没图 = 仍在画
    }

    /**
     * 从 /view 下载产物到 out/<filename>；返回绝对路径。
     * 三个查询参数 filename/subfolder/type 都要 URL 编码（可能含中文/空格）。
     */
    private String download(String filename, String subfolder, String type) throws BackendException {
        String url = baseUrl + "/view?filename=" + encode(filename)
            + "&subfolder=" + encode(subfolder) + "&type=" + encode(type);
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(60)).GET().build(); // 下载给 60 秒（图可能较大）
            HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) {
                throw new BackendException("下载图片失败，HTTP " + response.statusCode());
            }
            Files.createDirectories(outputDir); // 确保 out/ 存在
            Path target = outputDir.resolve(filename);
            Files.write(target, response.body()); // 字节直接写盘
            return target.toAbsolutePath().toString();
        } catch (IOException e) {
            throw new BackendException("下载图片失败：" + filename, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BackendException("下载图片被中断", e);
        }
    }

    /**
     * POST 封装：30 秒超时、JSON 头。HTTP 400 特别提示「模型名过期/节点参数不合法」；
     * 其它非 200 报状态码；连不上提示启动 ComfyUI/端口。
     */
    private HttpResponse<String> post(String url, String body) throws BackendException {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 400) {
                throw new BackendException("ComfyUI 拒绝了这个工作流（HTTP 400）：" + shorten(response.body())
                    + "\n  常见原因：模型名已过期（请刷新本地模型库），或工作流节点参数不合法");
            }
            if (response.statusCode() != 200) {
                throw new BackendException("提交失败，HTTP " + response.statusCode() + "：" + shorten(response.body()));
            }
            return response;
        } catch (IOException e) {
            throw new BackendException("连不上 ComfyUI：" + url
                + "\n  确认 ComfyUI 已启动、端口一致（默认 8188）", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BackendException("提交被中断", e);
        }
    }

    /** GET 封装：30 秒超时；非 200 报状态码；连不上/中断给中文错误。 */
    private HttpResponse<String> get(String url) throws BackendException {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(30)).GET().build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new BackendException("请求失败，HTTP " + response.statusCode() + "：" + url);
            }
            return response;
        } catch (IOException e) {
            throw new BackendException("连不上 ComfyUI：" + url, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BackendException("请求被中断", e);
        }
    }

    /** URL 编码查询参数值（null 当空串）。 */
    private static String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    /** 报错时把响应体压成单行并截断到 400 字符，避免刷屏。 */
    private static String shorten(String text) {
        if (text == null) {
            return "";
        }
        String one = text.replace("\r", " ").replace("\n", " ");
        return one.length() <= 400 ? one : one.substring(0, 400) + "…";
    }
}