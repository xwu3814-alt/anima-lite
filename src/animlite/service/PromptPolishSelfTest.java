package animlite.service;

import animlite.util.Json;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * PromptPolishService 的单元测试：用本机 HttpServer 模拟 OpenAI 兼容接口，不联网、不花费 token。
 * 真调 DeepSeek 的验证在命令行 `--polish=` 里单独做。
 */
public final class PromptPolishSelfTest {

    private PromptPolishSelfTest() {
    }

    private static int failed;
    private static int passed;

    public static int runTests() {
        failed = 0;
        passed = 0;

        testConfig();
        testSuccess();
        testCodeFenceAndNegative();
        testUnsafeInput();
        testUnsafeOutput();
        testHttpError();
        testMalformed();
        testUnconfigured();
        testEmpty();

        System.out.println("  [PromptPolish] " + passed + " passed, " + failed + " failed");
        return failed;
    }

    private static void testConfig() {
        LlmConfig a = new LlmConfig("https://api.example.com", "sk-test", "deepseek-flash", 30, 0.3, 800);
        check("config：base URL 拼 chat/completions",
            "https://api.example.com/chat/completions".equals(a.chatEndpoint()), a.chatEndpoint());
        check("config：已是完整端点不重复拼",
            "https://api.example.com/v1/chat/completions".equals(
                new LlmConfig("https://api.example.com/v1/chat/completions", "k", "m", 30, 0.3, 800).chatEndpoint()),
            "");
        check("config：describe 不含 key", !a.describe().contains("sk-test") && a.describe().contains("deepseek-flash"),
            a.describe());
        check("config：缺 key 即未配置", !new LlmConfig("", "", "m", 30, 0.3, 800).isConfigured(), "");

        Path temp = null;
        try {
            temp = Files.createTempDirectory("animlite-llm-config-");
            Files.createDirectories(temp.resolve("data"));
            Files.writeString(temp.resolve("data/settings.json"),
                "{\"llm\":{\"url\":\"http://127.0.0.1:9\",\"apiKey\":\"local-key\",\"model\":\"test-model\",\"timeoutSeconds\":7}}",
                StandardCharsets.UTF_8);
            LlmConfig loaded = LlmConfig.load(temp);
            check("config：从 data/settings.json 读取",
                loaded.isConfigured() && loaded.getModel().equals("test-model")
                    && loaded.getTimeoutSeconds() == 7 && "http://127.0.0.1:9/chat/completions".equals(loaded.chatEndpoint()),
                loaded.describe() + " " + loaded.getTimeoutSeconds());
        } catch (IOException e) {
            check("config：临时 settings.json", false, e.toString());
        } finally {
            if (temp != null) {
                deleteQuietly(temp);
            }
        }
    }

    private static void testSuccess() {
        try (MockServer mock = new MockServer()) {
            mock.respond(200, chatResponse("{\"positive\":\"looking_at_viewer, warm_lighting, gentle_smile\",\"negative\":\"\",\"notes\":\"补充了视线与光线\"}", true));
            PromptPolishService service = new PromptPolishService(mock.config("deepseek-flash"));
            PolishResult r = service.polish("看向观众，暖光，微笑");
            check("成功：状态 OK", r.isSuccess(), r.getMessage());
            check("成功：suggestion 正确",
                "looking_at_viewer, warm_lighting, gentle_smile".equals(r.getSuggestion()), r.getSuggestion());
            check("成功：notes 保留", r.getNotes().contains("补充"), r.getNotes());
            check("成功：diff 新增标签", r.getAddedTags().contains("looking_at_viewer")
                && r.getAddedTags().contains("warm_lighting"), r.getAddedTags().toString());
            check("成功：发出一次请求并带鉴权头",
                mock.calls.get() == 1 && "Bearer test-key".equals(mock.lastAuth.get()), "calls=" + mock.calls.get());
            String body = mock.lastBody.get();
            check("成功：请求包含系统与用户消息", body.contains("\"role\":\"system\"") && body.contains("提示词润色助手")
                && body.contains("看向观众"), "");
            check("成功：模型与关思考参数", body.contains("\"model\":\"deepseek-flash\"")
                && body.contains("\"thinking\":{\"type\":\"disabled\"}"), "");
            check("成功：身份边界提示保留", r.getWarnings().size() >= 1 && r.getWarnings().get(0).contains("角色身份"),
                r.getWarnings().toString());
        } catch (IOException e) {
            check("成功用例：启动 mock", false, e.toString());
        }
    }

    private static void testCodeFenceAndNegative() {
        try (MockServer mock = new MockServer()) {
            String content = "好的，结果如下：\n```json\n{\"positive\":\"standing, looking_at_viewer\",\"negative\":\"blurry, watermark\",\"notes\":\"ok\"}\n```";
            mock.respond(200, chatResponse(content, false));
            PromptPolishService service = new PromptPolishService(mock.config("plain-model"));
            PolishResult r = service.polish("站着，看向观众");
            check("代码块：能提取 JSON", r.isSuccess(), r.getMessage());
            check("代码块：negative 也返回", "blurry, watermark".equals(r.getNegativeSuggestion()), r.getNegativeSuggestion());
            check("非 deepseek 模型不传 thinking", !mock.lastBody.get().contains("\"thinking\""), "");
            check("negative 有值不参与 diff", r.getAddedTags().size() == 2, r.getAddedTags().toString());
        } catch (IOException e) {
            check("代码块用例：启动 mock", false, e.toString());
        }
    }

    private static void testUnsafeInput() {
        try (MockServer mock = new MockServer()) {
            mock.respond(200, chatResponse("{\"positive\":\"safe\",\"notes\":\"\"}", true));
            PromptPolishService service = new PromptPolishService(mock.config("deepseek-chat"));
            PolishResult r = service.polish("裸体，站在窗边");
            check("输入校验：状态 REJECTED", r.isRejected(), r.getStatus() + " " + r.getMessage());
            check("输入校验：未发出 HTTP 请求", mock.calls.get() == 0, "calls=" + mock.calls.get());
            check("输入校验：有中文原因", r.getMessage().contains("不可用") && r.getMessage().contains("裸体"), r.getMessage());
        } catch (IOException e) {
            check("输入校验用例：启动 mock", false, e.toString());
        }
    }

    private static void testUnsafeOutput() {
        try (MockServer mock = new MockServer()) {
            mock.respond(200, chatResponse("{\"positive\":\"nude, 1girl, smile\",\"notes\":\"\"}", true));
            PromptPolishService service = new PromptPolishService(mock.config("deepseek-chat"));
            PolishResult r = service.polish("一个人站着");
            check("输出校验：状态 REJECTED", r.isRejected(), r.getStatus() + " " + r.getMessage());
            check("输出校验：建议为空", r.getSuggestion().isEmpty(), r.getSuggestion());
            check("输出校验：原因提到校验", r.getMessage().contains("校验") || r.getMessage().contains("不可用"), r.getMessage());
        } catch (IOException e) {
            check("输出校验用例：启动 mock", false, e.toString());
        }
    }

    private static void testHttpError() {
        try (MockServer mock = new MockServer()) {
            mock.respond(500, "{\"error\":{\"message\":\"upstream exploded\"}}");
            PromptPolishService service = new PromptPolishService(mock.config("deepseek-chat"));
            PolishResult r = service.polish("看向观众");
            check("HTTP 失败：状态 ERROR", r.isError(), r.getStatus() + " " + r.getMessage());
            check("HTTP 失败：带状态码和错误信息",
                r.getMessage().contains("HTTP 500") && r.getMessage().contains("upstream exploded"), r.getMessage());
            check("HTTP 失败：建议为空", r.getSuggestion().isEmpty(), r.getSuggestion());
        } catch (IOException e) {
            check("HTTP 失败用例：启动 mock", false, e.toString());
        }
    }

    private static void testMalformed() {
        try (MockServer mock = new MockServer()) {
            mock.respond(200, chatResponse("我觉得这样写很好，但是没有 JSON", true));
            PromptPolishService service = new PromptPolishService(mock.config("deepseek-chat"));
            PolishResult r = service.polish("看向观众");
            check("响应非 JSON：状态 ERROR", r.isError(), r.getStatus() + " " + r.getMessage());

            mock.respond(200, chatResponse("{\"positive\":\"  \",\"notes\":\"\"}", true));
            PolishResult r2 = service.polish("看向观众");
            check("positive 为空：状态 ERROR", r2.isError() && r2.getMessage().contains("positive"), r2.getMessage());
        } catch (IOException e) {
            check("响应非 JSON 用例：启动 mock", false, e.toString());
        }
    }

    private static void testUnconfigured() {
        PromptPolishService direct = new PromptPolishService(new LlmConfig("", "", "deepseek-chat", 30, 0.3, 800));
        PolishResult r = direct.polish("看向观众，暖光");
        check("未配置：状态 ERROR", r.isError(), r.getStatus() + " " + r.getMessage());
        check("未配置：提示 settings 与环境变量",
            r.getMessage().contains("settings.json") && r.getMessage().contains("ANIMLITE_LLM_API_KEY"), r.getMessage());
        check("未配置：isAvailable=false", !direct.isAvailable(), "");
    }

    private static void testEmpty() {
        PromptPolishService service = new PromptPolishService(new LlmConfig("http://127.0.0.1:9", "k", "m", 10, 0.3, 100));
        check("空草稿：ERROR", service.polish("   ").isError(), service.polish("   ").getMessage());
        check("null 草稿：ERROR", service.polish(null).isError(), "");
        check("超长草稿：ERROR", service.polish("a".repeat(4001)).isError(), "");
    }

    /** 构造 OpenAI 兼容的 chat/completions 响应。 */
    private static String chatResponse(String content, boolean withUsage) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", "assistant");
        message.put("content", content);
        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("index", 0);
        choice.put("message", message);
        choice.put("finish_reason", "stop");
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("id", "chatcmpl-test");
        root.put("object", "chat.completion");
        root.put("choices", List.of(choice));
        if (withUsage) {
            Map<String, Object> usage = new LinkedHashMap<>();
            usage.put("total_tokens", 123);
            root.put("usage", usage);
        }
        return Json.stringify(root);
    }

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("  [PASS] PromptPolish: " + name);
        } else {
            failed++;
            System.out.println("  [FAIL] PromptPolish: " + name + " | " + detail);
        }
    }

    private static void deleteQuietly(Path root) {
        try {
            if (Files.exists(root)) {
                try (var stream = Files.walk(root)) {
                    stream.sorted((a, b) -> b.getNameCount() - a.getNameCount()).forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                        }
                    });
                }
            }
        } catch (IOException ignored) {
        }
    }

    /** 本机 mock 的 OpenAI 兼容服务。 */
    private static final class MockServer implements AutoCloseable {
        final HttpServer server;
        final AtomicInteger calls = new AtomicInteger();
        final AtomicReference<String> lastBody = new AtomicReference<>("");
        final AtomicReference<String> lastAuth = new AtomicReference<>("");
        volatile String responseBody = "{}";
        volatile int status = 200;

        MockServer() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/chat/completions", this::handle);
            server.start();
        }

        void respond(int status, String body) {
            this.status = status;
            this.responseBody = body;
        }

        LlmConfig config(String model) {
            return new LlmConfig("http://127.0.0.1:" + server.getAddress().getPort(), "test-key", model, 5, 0.3, 500);
        }

        private void handle(HttpExchange exchange) throws IOException {
            calls.incrementAndGet();
            lastAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            lastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
