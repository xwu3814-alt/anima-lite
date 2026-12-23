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
 * 应用级设置：从 data/settings.json 读 comfyRoot / comfyUrl / animaUrl。
 *
 * 与 LlmConfig 分工：LlmConfig 管润色的 llm 子对象（防止 key 进日志/仓库）；
 * 本类管本地路径和两个服务的地址。文件不存在时用内置默认值；解析失败时
 * 不崩溃，退回默认值并进行记录（由调用方决定怎么提示）。
 */
public final class AppSettings {

    public static final String DEFAULT_COMFY_URL = "http://127.0.0.1:8188";
    public static final String DEFAULT_ANIMA_URL = "http://127.0.0.1:8000";

    /** 本机常见安装路径（只在本机存在时采用；用户可在 settings 里改）。 */
    private static final List<String> COMMON_COMFY_ROOTS = List.of(
        "D:/comfyUI/ComfyUI-aki-v2/ComfyUI-aki-v2/ComfyUI",
        "C:/ComfyUI",
        "D:/ComfyUI"
    );

    private final Path root;
    private final String comfyRoot;
    private final String comfyUrl;
    private final String animaUrl;
    private final String loadMessage;

    private AppSettings(Path root, String comfyRoot, String comfyUrl, String animaUrl, String loadMessage) {
        this.root = root;
        this.comfyRoot = comfyRoot == null ? "" : comfyRoot;
        this.comfyUrl = comfyUrl == null ? "" : comfyUrl;
        this.animaUrl = animaUrl == null ? "" : animaUrl;
        this.loadMessage = loadMessage == null ? "" : loadMessage;
    }

    public static AppSettings load(Path root) {
        String comfyRoot = "";
        String comfyUrl = "";
        String animaUrl = "";
        String message = "";
        Path file = root == null ? null : root.resolve("data").resolve("settings.json");
        if (file != null && Files.isRegularFile(file)) {
            try {
                Map<String, Object> settings = Json.asObject(Json.parse(Files.readString(file, StandardCharsets.UTF_8)));
                comfyRoot = Json.string(settings, "comfyRoot", "");
                comfyUrl = Json.string(settings, "comfyUrl", "");
                animaUrl = Json.string(settings, "animaUrl", "");
            } catch (IOException | RuntimeException e) {
                message = "data/settings.json 读取失败，已用默认设置：" + e.getMessage();
            }
        }

        // 环境变量（仅用于本机临时覆盖，方便换机器）
        String envRoot = System.getenv("COMFYUI_ROOT");
        if (envRoot != null && !envRoot.isBlank()) {
            comfyRoot = envRoot.trim();
        }
        if (comfyRoot.isBlank()) {
            for (String candidate : COMMON_COMFY_ROOTS) {
                if (Files.isRegularFile(Paths.get(candidate).resolve("main.py"))) {
                    comfyRoot = candidate;
                    break;
                }
            }
        }
        if (comfyUrl.isBlank()) {
            comfyUrl = DEFAULT_COMFY_URL;
        }
        if (animaUrl.isBlank()) {
            animaUrl = DEFAULT_ANIMA_URL;
        }
        return new AppSettings(root, comfyRoot, comfyUrl, animaUrl, message);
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

    public String getAnimaUrl() {
        return animaUrl;
    }

    public String getLoadMessage() {
        return loadMessage;
    }
}
