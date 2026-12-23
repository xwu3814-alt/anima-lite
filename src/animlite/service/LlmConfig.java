package animlite.service;

import animlite.util.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * 提示词润色所用的 OpenAI 兼容大模型配置。
 *
 * 读取顺序（后者不覆盖前者）：
 *   1. 环境变量 ANIMLITE_LLM_URL / ANIMLITE_LLM_API_KEY / ANIMLITE_LLM_MODEL /
 *      ANIMLITE_LLM_TIMEOUT / ANIMLITE_LLM_TEMPERATURE / ANIMLITE_LLM_MAX_TOKENS
 *   2. data/settings.json 的 llm 对象（该文件已被 .gitignore，key 不进仓库）
 *   3. 默认模型名 deepseek-chat、超时 60s、温度 0.3、max_tokens 800
 *
 * 仓库里只有 data/settings.example.json（不含 key）；真实 key 由使用者在本机
 * data/settings.json 或环境变量中配置。日志和异常里永远不打印 key。
 */
public final class LlmConfig {

    private static final String DEFAULT_MODEL = "deepseek-chat";
    private static final int DEFAULT_TIMEOUT_SECONDS = 60;
    private static final double DEFAULT_TEMPERATURE = 0.3;
    private static final int DEFAULT_MAX_TOKENS = 800;

    private final String url;
    private final String apiKey;
    private final String model;
    private final int timeoutSeconds;
    private final double temperature;
    private final int maxTokens;

    public LlmConfig(String url, String apiKey, String model, int timeoutSeconds,
                     double temperature, int maxTokens) {
        this.url = clean(url);
        this.apiKey = clean(apiKey);
        this.model = clean(model).isEmpty() ? DEFAULT_MODEL : clean(model);
        this.timeoutSeconds = timeoutSeconds > 0 ? timeoutSeconds : DEFAULT_TIMEOUT_SECONDS;
        this.temperature = temperature >= 0 ? temperature : DEFAULT_TEMPERATURE;
        this.maxTokens = maxTokens > 0 ? maxTokens : DEFAULT_MAX_TOKENS;
    }

    /** 从项目根目录加载配置（不抛异常；文件缺失/损坏时返回未配置状态）。 */
    public static LlmConfig load(Path root) {
        String url = null;
        String key = null;
        String model = null;
        int timeout = DEFAULT_TIMEOUT_SECONDS;
        double temperature = DEFAULT_TEMPERATURE;
        int maxTokens = DEFAULT_MAX_TOKENS;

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

        // 环境变量优先（用于临时切换 / CI 测试）
        url = envOr(url, "ANIMLITE_LLM_URL", "ANIMLITE_LLM_BASE_URL");
        key = envOr(key, "ANIMLITE_LLM_API_KEY", "ANIMLITE_LLM_KEY");
        model = envOr(model, "ANIMLITE_LLM_MODEL");
        timeout = envInt(timeout, "ANIMLITE_LLM_TIMEOUT");
        temperature = envDouble(temperature, "ANIMLITE_LLM_TEMPERATURE");
        maxTokens = envInt(maxTokens, "ANIMLITE_LLM_MAX_TOKENS");

        return new LlmConfig(url, key, model, timeout, temperature, maxTokens);
    }

    private static String envOr(String fallback, String... names) {
        for (String name : names) {
            String value = System.getenv(name);
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return fallback;
    }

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

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }

    /** 配置是否完整（url + apiKey；model 有默认值）。 */
    public boolean isConfigured() {
        return !url.isEmpty() && !apiKey.isEmpty() && !model.isEmpty();
    }

    /** 把 base URL 规整为 chat/completions 端点。 */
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

    /** 给界面/日志看的说明（不含任何密文）。 */
    public String describe() {
        if (!isConfigured()) {
            return "未配置（需要 data/settings.json → llm 或环境变量 ANIMLITE_LLM_*）";
        }
        String host = "";
        try {
            host = java.net.URI.create(url).getHost();
        } catch (RuntimeException ignored) {
            // host 仅用于展示
        }
        return "已配置 · " + model + (host == null || host.isBlank() ? "" : " @ " + host);
    }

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
