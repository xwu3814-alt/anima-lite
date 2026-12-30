package animlite.service;

import animlite.util.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * ═══ 模块 1 · 入口与配置 ═══
 *
 * 【一句话】提示词润色所用的 OpenAI 兼容大模型配置（url/apiKey/model/超时/温度/maxTokens）。
 * 【主流程位置】上游：模块9 PromptPolishService 构造时 load(root)；
 *              下游：chatEndpoint() 给出 /chat/completions 端点、isConfigured() 判断能否润色。
 * 【课程知识点】配置读取、环境变量优先、默认值兜底、敏感信息（key）不落日志。
 * 【建议读法】load()（取值优先级）→ 构造器（默认值兜底）→ isConfigured/chatEndpoint/describe。
 *
 * <p>提示词润色所用的 OpenAI 兼容大模型配置。
 *
 * 读取顺序（后者不覆盖前者）：
 *   1. 环境变量 ANIMLITE_LLM_URL / ANIMLITE_LLM_API_KEY / ANIMLITE_LLM_MODEL /
 *      ANIMLITE_LLM_TIMEOUT / ANIMLITE_LLM_TEMPERATURE / ANIMLITE_LLM_MAX_TOKENS
 *   2. data/settings.json 的 llm 对象（该文件已被 .gitignore，key 不进仓库）
 *   3. 默认模型名 deepseek-chat、超时 60s、温度 0.3、max_tokens 800
 *
 * 仓库里只有 data/settings.example.json（不含 key）；真实 key 由使用者在本机
 * data/settings.json 或环境变量中配置。日志和异常里永远不打印 key。</p>
 */
public final class LlmConfig {

    // ── 默认值（未配置/非法时兜底）──
    private static final String DEFAULT_MODEL = "deepseek-chat";
    private static final int DEFAULT_TIMEOUT_SECONDS = 60;
    private static final double DEFAULT_TEMPERATURE = 0.3;
    private static final int DEFAULT_MAX_TOKENS = 800;

    // ── 不可变配置字段 ──
    private final String url;
    private final String apiKey;   // 敏感：只在发请求时用，绝不进日志/toString
    private final String model;
    private final int timeoutSeconds;
    private final double temperature;
    private final int maxTokens;

    /** 构造：trim 各字符串，非法数值（<=0 / <0）回退默认。 */
    public LlmConfig(String url, String apiKey, String model, int timeoutSeconds,
                     double temperature, int maxTokens) {
        this.url = clean(url);
        this.apiKey = clean(apiKey);
        this.model = clean(model).isEmpty() ? DEFAULT_MODEL : clean(model);
        this.timeoutSeconds = timeoutSeconds > 0 ? timeoutSeconds : DEFAULT_TIMEOUT_SECONDS;
        this.temperature = temperature >= 0 ? temperature : DEFAULT_TEMPERATURE;
        this.maxTokens = maxTokens > 0 ? maxTokens : DEFAULT_MAX_TOKENS;
    }

    /**
     * 从项目根目录加载配置（不抛异常；文件缺失/损坏时返回未配置状态）。
     * 先读 settings.json 的 llm 子对象，再用环境变量覆盖（环境变量优先，便于临时切换/CI）。
     */
    public static LlmConfig load(Path root) {
        String url = null;
        String key = null;
        String model = null;
        int timeout = DEFAULT_TIMEOUT_SECONDS;
        double temperature = DEFAULT_TEMPERATURE;
        int maxTokens = DEFAULT_MAX_TOKENS;

        // ── 第 1 步：读 data/settings.json 的 llm 子对象 ──
        if (root != null) {
            Path file = root.resolve("data").resolve("settings.json");
            if (Files.isRegularFile(file)) {
                try {
                    String text = Files.readString(file, StandardCharsets.UTF_8);
                    Object parsed = Json.parse(text);
                    if (parsed instanceof Map<?, ?>) {
                        Map<String, Object> settings = Json.asObject(parsed);
                        Object llmRaw = settings.get("llm");
                        if (llmRaw instanceof Map<?, ?>) {
                            Map<String, Object> llm = Json.asObject(llmRaw);
                            url = Json.string(llm, "url", url);
                            key = Json.string(llm, "apiKey", key);
                            model = Json.string(llm, "model", model);
                            timeout = Json.integer(llm, "timeoutSeconds", timeout);
                            temperature = Json.decimal(llm, "temperature", temperature);
                            maxTokens = Json.integer(llm, "maxTokens", maxTokens);
                        }
                    }
                } catch (IOException | RuntimeException e) {
                    // 配置错误不应导致程序无法启动；润色时会给出明确提示
                    url = null;
                    key = null;
                }
            }
        }

        // ── 第 2 步：环境变量优先（用于临时切换 / CI 测试）──
        url = envOr(url, "ANIMLITE_LLM_URL", "ANIMLITE_LLM_BASE_URL");
        key = envOr(key, "ANIMLITE_LLM_API_KEY", "ANIMLITE_LLM_KEY");
        model = envOr(model, "ANIMLITE_LLM_MODEL");
        timeout = envInt(timeout, "ANIMLITE_LLM_TIMEOUT");
        temperature = envDouble(temperature, "ANIMLITE_LLM_TEMPERATURE");
        maxTokens = envInt(maxTokens, "ANIMLITE_LLM_MAX_TOKENS");

        return new LlmConfig(url, key, model, timeout, temperature, maxTokens);
    }

    /** 取第一个非空环境变量（支持多个别名）；都没有就用 fallback。 */
    private static String envOr(String fallback, String... names) {
        for (String name : names) {
            String value = System.getenv(name);
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return fallback;
    }

    /** 取 int 环境变量；缺失/非法数字用 fallback。 */
    private static int envInt(int fallback, String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** 取 double 环境变量；缺失/非法数字用 fallback。 */
    private static double envDouble(double fallback, String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Double.parseDouble(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** null 规整成空串并 trim。 */
    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }

    /** 配置是否完整（url + apiKey；model 有默认值）。润色前用它判断能否调用。 */
    public boolean isConfigured() {
        return !url.isEmpty() && !apiKey.isEmpty() && !model.isEmpty();
    }

    /**
     * 把 base URL 规整为 chat/completions 端点：
     * 已以 /chat/completions 结尾就直接用；否则去掉尾部 / 再拼上。
     */
    public String chatEndpoint() {
        if (url.isEmpty()) {
            return "";
        }
        if (url.endsWith("/chat/completions")) {
            return url;
        }
        String base = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        return base + "/chat/completions";
    }

    /** 给界面/日志看的说明（不含任何密文）：未配置给指引，已配置显示模型+host。 */
    public String describe() {
        if (!isConfigured()) {
            return "未配置（需要 data/settings.json → llm 或环境变量 ANIMLITE_LLM_*）";
        }
        String host = "";
        try {
            host = java.net.URI.create(url).getHost(); // 只取 host 展示，不暴露完整 url/key
        } catch (RuntimeException ignored) {
            // host 仅用于展示
        }
        return "已配置 · " + model + (host == null || host.isBlank() ? "" : " @ " + host);
    }

    // ── getter（apiKey 仅供发请求用，调用方不得打印）──
    public String getUrl() {
        return url;
    }

    public String getApiKey() {
        return apiKey;
    }

    public String getModel() {
        return model;
    }

    public int getTimeoutSeconds() {
        return timeoutSeconds;
    }

    public double getTemperature() {
        return temperature;
    }

    public int getMaxTokens() {
        return maxTokens;
    }
}