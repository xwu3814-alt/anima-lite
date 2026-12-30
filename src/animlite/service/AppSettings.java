package animlite.service;

import animlite.util.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;

/**
 * ═══ 模块 1 · 入口与配置 ═══
 *
 * 【一句话】应用级设置：从 data/settings.json 读 ComfyUI 的本地目录 comfyRoot 与地址 comfyUrl。
 * 【主流程位置】上游：模块1 Main#main 启动时 load(root)；
 *              下游：comfyRoot 交给模块10 LocalModelCatalog 扫模型，comfyUrl 交给模块6 ComfyUIBackend。
 * 【课程知识点】NIO 读文件（Files.readString）、JSON 解析、环境变量回退、防御式容错（损坏不崩）。
 * 【建议读法】load()（唯一入口，看取值优先级）→ 四个 getter。
 *
 * <p>应用级设置：从 data/settings.json 读 comfyRoot / comfyUrl。
 *
 * 与 LlmConfig 分工：LlmConfig 管润色的 llm 子对象（防止 key 进日志/仓库）；
 * 本类管 ComfyUI 的本地目录和地址。文件不存在时用内置默认值；解析失败时
 * 不崩溃，退回默认值并进行记录（由调用方决定怎么提示）。</p>
 */
public final class AppSettings {

    public static final String DEFAULT_COMFY_URL = "http://127.0.0.1:8188"; // 内置默认地址

    /** 本机常见安装路径（只在本机存在时采用；用户可在 settings 里改）。 */
    private static final List<String> COMMON_COMFY_ROOTS = List.of(
        "D:/comfyUI/ComfyUI-aki-v2/ComfyUI-aki-v2/ComfyUI",
        "C:/ComfyUI",
        "D:/ComfyUI"
    );

    // ── 不可变字段：load 时确定，之后只读 ──
    private final Path root;
    private final String comfyRoot;   // ComfyUI 根目录（可能空串=未配置）
    private final String comfyUrl;    // ComfyUI 地址
    private final String loadMessage; // 读取失败时的提示（正常为空串）

    /** 私有构造：null 统一规整成空串，避免下游 NPE。 */
    private AppSettings(Path root, String comfyRoot, String comfyUrl, String loadMessage) {
        this.root = root;
        this.comfyRoot = comfyRoot == null ? "" : comfyRoot;
        this.comfyUrl = comfyUrl == null ? "" : comfyUrl;
        this.loadMessage = loadMessage == null ? "" : loadMessage;
    }

    /**
     * 从项目根目录加载设置。取值优先级（后者覆盖前者的空值）：
     *   settings.json 的 comfyRoot/comfyUrl → 环境变量 COMFYUI_ROOT → 常见安装路径探测 → 内置默认。
     * 文件缺失/损坏不抛异常，退回默认并把原因记进 loadMessage。
     */
    public static AppSettings load(Path root) {
        String comfyRoot = "";
        String comfyUrl = "";
        String message = "";
        // ── 第 1 步：读 data/settings.json（存在才读）──
        Path file = root == null ? null : root.resolve("data").resolve("settings.json");
        if (file != null && Files.isRegularFile(file)) {
            try {
                Map<String, Object> settings = Json.asObject(Json.parse(Files.readString(file, StandardCharsets.UTF_8)));
                comfyRoot = Json.string(settings, "comfyRoot", "");
                comfyUrl = Json.string(settings, "comfyUrl", "");
            } catch (IOException | RuntimeException e) {
                message = "data/settings.json 读取失败，已用默认设置：" + e.getMessage(); // 损坏不崩，记录原因
            }
        }

        // ── 第 2 步：环境变量覆盖（仅用于本机临时覆盖，方便换机器）──
        String envRoot = System.getenv("COMFYUI_ROOT");
        if (envRoot != null && !envRoot.isBlank()) {
            comfyRoot = envRoot.trim();
        }
        // ── 第 3 步：仍为空就探测常见安装路径（以 main.py 存在为准）──
        if (comfyRoot.isBlank()) {
            for (String candidate : COMMON_COMFY_ROOTS) {
                if (Files.isRegularFile(Paths.get(candidate).resolve("main.py"))) {
                    comfyRoot = candidate;
                    break;
                }
            }
        }
        // ── 第 4 步：地址仍为空就用内置默认 ──
        if (comfyUrl.isBlank()) {
            comfyUrl = DEFAULT_COMFY_URL;
        }
        return new AppSettings(root, comfyRoot, comfyUrl, message);
    }

    public Path getRoot() {
        return root;
    }

    /** ComfyUI 根目录（含 main.py 与 models/）；可能为空字符串（未配置）。 */
    public String getComfyRoot() {
        return comfyRoot;
    }

    public String getComfyUrl() {
        return comfyUrl;
    }

    /** 读取失败提示（正常为空串）；Main 据此 Log.warn。 */
    public String getLoadMessage() {
        return loadMessage;
    }
}