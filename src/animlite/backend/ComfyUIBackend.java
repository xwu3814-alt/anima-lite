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
 * 真实后端：调用本机 ComfyUI 的 HTTP API。
 *
 * 2026-12-23 起（D1/D2）：提交流程改为「节点图 → WorkflowCompiler → ComfyUI API JSON」，
 * 不再用占位符模板。底模/CLIP/VAE 来自 {@link LocalModelCatalog} 的磁盘扫描结果，
 * 提交前会用最新扫描快照校验：模型不在本地目录时不提交，给出中文错误。
 *
 * 只保留 Anima 分离式模型（UNETLoader + CLIPLoader + VAELoader + CFGZeroStar）。
 * 流程：POST /prompt 提交 -> GET /history/{id} 轮询 -> GET /view 取图。
 */
public class ComfyUIBackend implements ImageBackend {

    private final String baseUrl;
    private final Path outputDir;
    private final HttpClient http;
    private final LocalModelCatalog catalog;
    private final WorkflowGraph graph;

    private volatile String modelOverride;
    private volatile String model = "";
    private volatile String clipName = "";
    private volatile String clipType = "stable_diffusion";
    private volatile String vaeName = "";

    /**
     * @param catalog 本地模型目录扫描结果（必须来自 AppSettings 的 comfyRoot）
     * @param graph   节点工作流（data/workflow_defs/anima_default.json）
     */
    public ComfyUIBackend(String baseUrl, LocalModelCatalog catalog, WorkflowGraph graph, Path outputDir)
            throws BackendException {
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
        refreshLocalChoices();
    }

    /** 从本地模型扫描结果里选默认底模/CLIP/VAE；缺关键模型时直接中文报错。 */
    private void refreshLocalChoices() throws BackendException {
        List<ModelEntry> unets = catalog.get(ModelKind.UNET);
        if (unets.isEmpty()) {
            throw new BackendException("本地模型目录里没有 Anima 底模（diffusion_models/ 或 unet/）。扫描根："
                + catalog.getComfyRoot() + "；请在「模型 → 立即重新扫描磁盘」后重试。");
        }
        this.model = resolveUnet(modelOverride);
        ModelEntry clip = pickEntry(catalog.get(ModelKind.CLIP), "qwen_3_06b");
        if (clip == null) {
            throw new BackendException("本地模型目录里没有文本编码器（text_encoders/ 或 clip/）。扫描根："
                + catalog.getComfyRoot());
        }
        this.clipName = clip.getName();
        ModelEntry vae = pickEntry(catalog.get(ModelKind.VAE), "qwen_image_vae");
        if (vae == null) {
            throw new BackendException("本地模型目录里没有 VAE（vae/）。扫描根：" + catalog.getComfyRoot());
        }
        this.vaeName = vae.getName();
        Log.info("节点工作流 [%s]：UNET=%s | CLIP=%s(%s) | VAE=%s | LoRA/放大节点按需启用",
            graph.getName(), model, clipName, clipType, vaeName);
    }

    private String resolveUnet(String preferred) {
        List<ModelEntry> list = catalog.get(ModelKind.UNET);
        if (preferred != null && !preferred.isBlank()) {
            for (ModelEntry entry : list) {
                if (entry.getName().equals(preferred) || entry.getDisplayName().equalsIgnoreCase(preferred)
                    || entry.getName().equalsIgnoreCase(preferred)) {
                    return entry.getName();
                }
            }
            for (ModelEntry entry : list) {
                if (entry.getName().toLowerCase().contains(preferred.trim().toLowerCase())) {
                    return entry.getName();
                }
            }
            // 保留用户给的名字，让提交前的校验给出明确的中文错误
            return preferred.trim();
        }
        for (ModelEntry entry : list) {
            String name = entry.getName().toLowerCase();
            if (name.contains("anima_base")) {
                return entry.getName();
            }
        }
        return list.get(0).getName();
    }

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

    @Override
    public List<String> availableWorkflows() {
        return List.of(graph.getName());
    }

    @Override
    public void selectWorkflow(String name) {
        // 第一版只有一个节点工作流（默认图）；保留接口供 GUI 下拉框使用
        if (name != null && !name.isBlank() && !name.equals(graph.getName()) && !name.equals(graph.getId())) {
            Log.warn("忽略未知工作流：%s（当前固定为 %s）", name, graph.getName());
        }
    }

    @Override
    public List<String> availableModels() {
        List<String> names = new ArrayList<>();
        for (ModelEntry entry : catalog.get(ModelKind.UNET)) {
            names.add(entry.getName());
        }
        return names;
    }

    @Override
    public void selectModel(String name) {
        this.modelOverride = name;
        this.model = resolveUnet(name);
    }

    @Override
    public String currentModel() {
        return model;
    }

    @Override
    public String name() {
        return "ComfyUI(" + baseUrl + " · " + model + ")";
    }

    /** 探测 /system_stats：3 秒超时；任何失败都当作“不可用”，由 Main 决定回退 Mock。 */
    @Override
    public boolean isAvailable() {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/system_stats"))
                .timeout(Duration.ofSeconds(3)).GET().build();
            return http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode() == 200;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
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
     */
    @Override
    public String submit(GenerationRequest request) throws BackendException {
        Map<String, Object> api = compileRequest(request);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("prompt", api);
        body.put("client_id", "animlite");
        HttpResponse<String> response;
        try {
            response = post(baseUrl + "/prompt", Json.stringify(body));
        } catch (BackendException e) {
            // 模型可能刚被改名/删除：刷新一次本地快照，下次提交可用正确名字
            catalog.refresh();
            throw e;
        }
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
     */
    private Map<String, Object> compileRequest(GenerationRequest request) throws BackendException {
        if (request == null || request.getParams() == null) {
            throw new BackendException("生成请求为空");
        }
        GenParams params = request.getParams();
        try {
            params.validate();
        } catch (IllegalArgumentException e) {
            throw new BackendException(e.getMessage(), e);
        }

        // 提交前的文本校验（与 TaskQueue.submit 的检查双保险）
        SafetyGuard.Result guard = SafetyGuard.checkAll(request.getPositive(), request.getNegative());
        if (guard.isBlocked()) {
            throw new BackendException(guard.getMessage());
        }

        ensureModel(ModelKind.UNET, model, "底模");
        ensureModel(ModelKind.CLIP, clipName, "文本编码器");
        ensureModel(ModelKind.VAE, vaeName, "VAE");
        for (LoraSpec lora : request.getLoras()) {
            ensureModel(ModelKind.LORA, lora.getName(), "LoRA");
        }

        try {
            WorkflowGraph runGraph = graph.copy();
            if (!request.getLoras().isEmpty()) {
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
            CompileContext ctx = CompileContext.fromGenParams(params)
                .setPositive(request.getPositive())
                .setNegative(request.getNegative())
                .setLoras(request.getLoras())
                .setUnetName(model)
                .setClipName(clipName)
                .setClipType(clipType)
                .setVaeName(vaeName);
            return WorkflowCompiler.compile(runGraph, ctx);
        } catch (WorkflowException e) {
            throw new BackendException("节点工作流编译失败：" + e.getMessage(), e);
        }
    }

    private void ensureModel(ModelKind kind, String name, String label) throws BackendException {
        if (name == null || name.isBlank()) {
            throw new BackendException(label + "名为空：检查工作流 / 本地模型库");
        }
        if (catalog.contains(kind, name)) {
            return;
        }
        catalog.refresh();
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
     */
    @Override
    public TaskResult poll(String handle) throws BackendException {
        HttpResponse<String> response = get(baseUrl + "/history/" + handle);
        Map<String, Object> root;
        try {
            root = Json.asObject(Json.parse(response.body()));
        } catch (RuntimeException e) {
            throw new BackendException("解析 /history 响应失败", e);
        }
        if (!root.containsKey(handle)) {
            return TaskResult.pending();
        }
        Map<String, Object> entry = Json.asObject(root.get(handle));
        Object statusRaw = entry.get("status");
        if (statusRaw instanceof Map) {
            Map<String, Object> status = Json.asObject(statusRaw);
            if ("error".equals(Json.string(status, "status_str"))) {
                return TaskResult.failed("ComfyUI 执行报错：" + shorten(status.toString()));
            }
        }
        Map<String, Object> outputs = Json.asObject(entry.get("outputs"));
        // 优先取 SaveImage 的 output 类型；只有缩略图/预览（temp）时也接受
        Map<String, Object> fallback = null;
        for (Object nodeValue : outputs.values()) {
            Map<String, Object> node = Json.asObject(nodeValue);
            Object imagesRaw = node.get("images");
            if (!(imagesRaw instanceof List<?>) || Json.asArray(imagesRaw).isEmpty()) {
                continue;
            }
            Map<String, Object> image = Json.asObject(Json.asArray(imagesRaw).get(0));
            if ("output".equals(Json.string(image, "type", ""))) {
                return TaskResult.success(download(
                    Json.string(image, "filename", "output.png"),
                    Json.string(image, "subfolder", ""),
                    Json.string(image, "type", "output")));
            }
            if (fallback == null) {
                fallback = image;
            }
        }
        if (fallback != null) {
            return TaskResult.success(download(
                Json.string(fallback, "filename", "output.png"),
                Json.string(fallback, "subfolder", ""),
                Json.string(fallback, "type", "temp")));
        }
        return TaskResult.running();
    }

    /** 从 /view 下载产物到 out/<filename>；返回绝对路径。 */
    private String download(String filename, String subfolder, String type) throws BackendException {
        String url = baseUrl + "/view?filename=" + encode(filename)
            + "&subfolder=" + encode(subfolder) + "&type=" + encode(type);
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(60)).GET().build();
            HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) {
                throw new BackendException("下载图片失败，HTTP " + response.statusCode());
            }
            Files.createDirectories(outputDir);
            Path target = outputDir.resolve(filename);
            Files.write(target, response.body());
            return target.toAbsolutePath().toString();
        } catch (IOException e) {
            throw new BackendException("下载图片失败：" + filename, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BackendException("下载图片被中断", e);
        }
    }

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

    private static String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    private static String shorten(String text) {
        if (text == null) {
            return "";
        }
        String one = text.replace("\r", " ").replace("\n", " ");
        return one.length() <= 400 ? one : one.substring(0, 400) + "…";
    }
}
