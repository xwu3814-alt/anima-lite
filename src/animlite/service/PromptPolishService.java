package animlite.service;

import animlite.util.Json;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 提示词润色（LLM 版）。
 *
 * 角色身份 / 外观 / 服装永远来自只读 refcard，不交给模型改写。
 *
 * 一次调用的完整流程：
 *   草稿 → 输入检查 → 调用 OpenAI 兼容的 /chat/completions
 *        → 解析 JSON → 规整标签串 → 输出检查 → 返回 PolishResult
 *
 * 本服务不抛业务异常（除参数错误），所有失败都变成带中文原因的
 * PolishResult.ERROR / REJECTED，方便 Swing 对话框直接显示。
 */
public final class PromptPolishService {

    /** 系统提示词（写死，不让用户 / 模型注入覆盖）。 */
    public static final String SYSTEM_PROMPT = """
        你是 AnimaLite（Java SE 课程作品）的提示词润色助手。Anima 支持自然语言描述。
        任务：把用户的简短创作草稿（中文或英文）扩写成适合 Anima 文生图模型的英文 Danbooru 风格标签串，用英文逗号分隔。

        规则（必须全部遵守）：
        1. 不输出色情或露骨内容（裸体、性器官、性行为），以及未成年人性化、血腥暴力等。普通自然语言描述、服饰类（包括泳装、丝袜等）、身体描述、氛围与情绪表达可以正常写，不必过度保守。
        2. 只写「创作层」：动作、姿势、表情、构图/视角、光照、场景、道具、氛围。不要写角色名、作品名，也不要写或改写角色的外貌、发色、瞳色、身材、服装——这些由只读 refcard 提供。
        3. 服从草稿原意，不要擅自加戏；草稿没有的元素不要凭空添加。
        4. 标签用小写英文、snake_case，用逗号分隔。不要画质空话（masterpiece、best quality、8k 等），除非用户草稿明确要求；不要写评分或分级类标签。
        5. 可以把中文概念翻成常见 Danbooru 标签（例如「看向观众」→ looking_at_viewer，「暖光」→ warm_lighting），不要编造不存在的标签。
        6. 只输出一个 JSON 对象，不要 Markdown 代码块，不要额外解释。格式：
        {"positive":"英文标签串，用逗号分隔","negative":"可选的负面标签串，可为空","notes":"一句30字以内的中文说明"}
        """;

    private final LlmConfig config;
    private final HttpClient http;

    public PromptPolishService(java.nio.file.Path root) {
        this(LlmConfig.load(root), null);
    }

    /** 测试用：可注入固定配置。 */
    public PromptPolishService(LlmConfig config) {
        this(config, null);
    }

    private PromptPolishService(LlmConfig config, HttpClient http) {
        this.config = config == null ? new LlmConfig("", "", "", 60, 0.3, 800) : config;
        this.http = http != null ? http : HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    }

    public LlmConfig getConfig() {
        return config;
    }

    public boolean isAvailable() {
        return config.isConfigured();
    }

    public String status() {
        return config.describe();
    }

    /**
     * 润色一段创作草稿。
     *
     * @param draft 用户输入的创作词（中文或英文），可为 null / 空
     */
    public PolishResult polish(String draft) {
        String original = draft == null ? "" : draft.trim();
        if (original.isEmpty()) {
            return PolishResult.error(original, "草稿为空：先写一点动作、表情或场景，再点润色。");
        }
        if (original.length() > 4000) {
            return PolishResult.error(original, "草稿过长（最多 4000 字符），请精简后再润色。");
        }

        // ① 输入检查：命中直接拒绝，不发请求
        SafetyGuard.Result inGuard = SafetyGuard.check(original);
        if (inGuard.isBlocked()) {
            return PolishResult.rejected(original, inGuard.getMessage());
        }

        if (!config.isConfigured()) {
            return PolishResult.error(original,
                "尚未配置润色模型。请在 data/settings.json 的 llm 里配置 url / apiKey / model，"
                    + "或设置环境变量 ANIMLITE_LLM_URL / ANIMLITE_LLM_API_KEY / ANIMLITE_LLM_MODEL。");
        }

        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(config.chatEndpoint()))
                .timeout(Duration.ofSeconds(config.getTimeoutSeconds()))
                .header("Content-Type", "application/json; charset=utf-8")
                .header("Authorization", "Bearer " + config.getApiKey())
                .POST(HttpRequest.BodyPublishers.ofString(buildBody(original), StandardCharsets.UTF_8))
                .build();

            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                String detail = extractErrorMessage(response.body());
                return PolishResult.error(original, "LLM 请求失败 HTTP " + response.statusCode()
                    + (detail.isEmpty() ? "" : "：" + detail));
            }
            return parseResponse(original, response.body());
        } catch (java.net.http.HttpTimeoutException e) {
            return PolishResult.error(original, "LLM 请求超时（" + config.getTimeoutSeconds() + " 秒）。");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return PolishResult.error(original, "LLM 调用被中断。");
        } catch (IOException | RuntimeException e) {
            return PolishResult.error(original, "调用 LLM 失败：" + shortText(String.valueOf(e.getMessage()), 260));
        }
    }

    private String buildBody(String draft) {
        Map<String, Object> system = new LinkedHashMap<>();
        system.put("role", "system");
        system.put("content", SYSTEM_PROMPT);
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("role", "user");
        user.put("content", "[创作草稿]\n" + draft
            + "\n\n（只润色这段草稿的创作层，角色身份/外貌/服装由只读 refcard 提供，不要复述或修改。只返回 JSON。）");

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", config.getModel());
        body.put("messages", List.of(system, user));
        body.put("temperature", config.getTemperature());
        body.put("max_tokens", config.getMaxTokens());
        body.put("stream", false);
        if (config.getModel().toLowerCase().contains("deepseek")) {
            // 与 Anima 的 DeepSeek V4 接入一致：关闭思考，提速；该参数 DeepSeek 官方支持
            Map<String, Object> thinking = new LinkedHashMap<>();
            thinking.put("type", "disabled");
            body.put("thinking", thinking);
        }
        return Json.stringify(body);
    }

    private PolishResult parseResponse(String original, String responseBody) {
        try {
            Map<String, Object> root = Json.asObject(Json.parse(responseBody));
            Object error = root.get("error");
            if (error != null) {
                String message = extractErrorMessage(responseBody);
                return PolishResult.error(original, "LLM 返回错误：" + message);
            }
            List<Object> choices = Json.asArray(root.get("choices"));
            if (choices.isEmpty()) {
                return PolishResult.error(original, "LLM 响应里没有 choices。");
            }
            Map<String, Object> first = Json.asObject(choices.get(0));
            Map<String, Object> message = Json.asObject(first.get("message"));
            String content = Json.string(message, "content", "");
            if (content == null || content.isBlank()) {
                return PolishResult.error(original, "LLM 返回了空内容。");
            }
            String json = extractJsonObject(content);
            if (json == null) {
                return PolishResult.error(original, "LLM 没有按 JSON 格式返回：" + shortText(content, 220));
            }
            Map<String, Object> obj = Json.asObject(Json.parse(json));
            String suggestion = normalizeSuggestion(asText(obj.get("positive")));
            String negative = normalizeSuggestion(asText(obj.get("negative")));
            String notes = asText(obj.get("notes")).trim();
            if (suggestion.isEmpty()) {
                return PolishResult.error(original, "LLM 返回的 positive 为空，未生成可用建议。");
            }

            // ② 输出检查：模型输出可能被提示注入带偏，返回前再查一次
            SafetyGuard.Result outGuard = SafetyGuard.check(suggestion + "\n" + negative);
            if (outGuard.isBlocked()) {
                return PolishResult.rejected(original, "模型输出未通过文本校验，已忽略。" + outGuard.getMessage());
            }
            return PolishResult.ok(original, suggestion, negative, shortText(notes, 400), config.getModel());
        } catch (RuntimeException e) {
            return PolishResult.error(original, "解析 LLM 响应失败：" + shortText(String.valueOf(e.getMessage()), 220));
        }
    }

    /** 取 content 里第一个 { 到最后一个 } 之间的 JSON（兼容 ```json 代码块 / 句首寒暄）。 */
    private static String extractJsonObject(String content) {
        String text = content.trim();
        if (text.startsWith("```")) {
            int firstNewline = text.indexOf('\n');
            if (firstNewline >= 0) {
                text = text.substring(firstNewline + 1);
            }
            int lastFence = text.lastIndexOf("```");
            if (lastFence >= 0) {
                text = text.substring(0, lastFence);
            }
        }
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        return text.substring(start, end + 1);
    }

    private static String asText(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof List<?> list) {
            List<String> parts = new ArrayList<>();
            for (Object item : list) {
                if (item != null) {
                    parts.add(String.valueOf(item));
                }
            }
            return String.join(", ", parts);
        }
        return String.valueOf(value);
    }

    private static String normalizeSuggestion(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.length() >= 2) {
            char first = s.charAt(0);
            char last = s.charAt(s.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                s = s.substring(1, s.length() - 1).trim();
            }
        }
        s = s.replace("\r", "").replace("\n", ", ");
        s = s.replaceAll("\\s*,\\s*", ", ");
        s = s.replaceAll(",\\s*,+", ", ");
        s = s.replaceAll("^,\\s*|\\s*,$", "");
        if (s.endsWith(".")) {
            s = s.substring(0, s.length() - 1);
        }
        return s.trim();
    }

    private static String extractErrorMessage(String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        try {
            Object parsed = Json.parse(body);
            if (parsed instanceof Map<?, ?>) {
                Map<String, Object> map = Json.asObject(parsed);
                Object error = map.get("error");
                if (error instanceof Map<?, ?>) {
                    Map<String, Object> err = Json.asObject(error);
                    String message = Json.string(err, "message", "");
                    if (!message.isBlank()) {
                        return shortText(message, 300);
                    }
                }
                String message = Json.string(map, "message", "");
                if (!message.isBlank()) {
                    return shortText(message, 300);
                }
            }
        } catch (RuntimeException ignored) {
            // 不是 JSON 就退回截断后的原文
        }
        return shortText(body, 300);
    }

    private static String shortText(String text, int max) {
        if (text == null) {
            return "";
        }
        String oneLine = text.replaceAll("\\s+", " ").trim();
        return oneLine.length() <= max ? oneLine : oneLine.substring(0, max) + "…";
    }
}
