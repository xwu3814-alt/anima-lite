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
 * ═══ 模块 9 · 词库与润色 ═══
 *
 * 【一句话】PromptPolishService 的离线单元测试：在本机随机端口起一个 HttpServer 冒充
 *           OpenAI 兼容接口，按 9 个测试组覆盖成功/代码块容错/输入输出拦截/HTTP 错/坏响应/
 *           未配置/空草稿等分支，不联网、不花 token。
 * 【主流程位置】上游：TestAll（--selftest 自检链路）调 runTests() 汇总失败数；
 *              被测对象：PromptPolishService + LlmConfig；真调 DeepSeek 的验证走
 *              Main#runPolishCli（--polish=），与本测试互补。
 * 【课程知识点】JDK 内置 HttpServer 做 mock 服务、try-with-resources 管理服务器生命周期、
 *              AtomicInteger/AtomicReference 跨线程记录请求、临时目录与递归清理、断言计数模式。
 * 【建议读法】runTests()（测试组清单）→ testSuccess()（最完整的一组，看懂它其余同构）
 *              → MockServer（mock 怎么起、怎么记账）→ check()（断言与计数）。
 *
 * <p>PromptPolishService 的单元测试：用本机 HttpServer 模拟 OpenAI 兼容接口，不联网、不花费 token。
 * 真调 DeepSeek 的验证在命令行 `--polish=` 里单独做。</p>
 */
public final class PromptPolishSelfTest {

    private PromptPolishSelfTest() {
        // 私有构造：纯静态测试工具类，不允许被 new。
    }

    // ── 断言计数器：check() 累加，runTests() 开头清零、结尾汇报 ──
    private static int failed;
    private static int passed;

    /**
     * 测试总入口：依次跑 9 个测试组，打印通过/失败数并返回失败数（0 = 全过）。
     * 调用方：TestAll 汇总各模块自检结果。
     */
    public static int runTests() {
        failed = 0;
        passed = 0;

        // 9 个测试组：配置 → 成功主线 → 代码块容错 → 输入拦截 → 输出拦截 → HTTP 错 → 坏响应 → 未配置 → 空/超长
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

    /**
     * 测试组①：LlmConfig 配置逻辑——端点拼接（base URL 补 /chat/completions、完整端点不重复拼）、
     * describe 不泄露 key、缺 key 即未配置、从临时 settings.json 读取。
     */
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

        // 临时目录里造一份 data/settings.json，验证 LlmConfig.load 的文件读取路径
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
                deleteQuietly(temp); // 无论成败都清理临时目录，不留垃圾
            }
        }
    }

    /**
     * 测试组②：成功主线——中文草稿 → mock 返回标准 JSON → 状态 OK、建议/notes/diff 正确，
     * 并反向核对发出的请求：恰好一次、带 Bearer 鉴权头、含 system/user 消息、
     * deepseek 模型带关思考参数、warnings 保留身份边界提醒。
     */
    private static void testSuccess() {
        // try-with-resources：用例结束自动 close mock 服务器（释放端口）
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
            // mock 记账核对：请求次数与 Authorization 头（AtomicInteger/AtomicReference 跨线程安全读）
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

    /**
     * 测试组③：容错——模型不听话包了 ```json 代码块 + 句首寒暄也能提取 JSON；
     * negative 字段正常返回但不参与 diff；非 deepseek 模型不带 thinking 参数。
     */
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

    /**
     * 测试组④：输入拦截——草稿命中 SafetyGuard 黑名单时状态 REJECTED、
     * 一次 HTTP 都不发（mock.calls==0 是关键断言）、原因带中文说明。
     */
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

    /**
     * 测试组⑤：输出拦截——草稿本身干净，但 mock 故意返回违规 positive，
     * 验证「输出检查」这道闸：REJECTED、建议为空、原因提到校验。
     */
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

    /**
     * 测试组⑥：HTTP 失败——mock 返回 500 + error.message，
     * 验证状态 ERROR、中文提示里带状态码和服务端错误文案、建议为空。
     */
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

    /**
     * 测试组⑦：坏响应——同一 mock 连测两种：content 是纯文本没有 JSON → ERROR；
     * positive 全空白 → ERROR 且原因点名 positive。
     */
    private static void testMalformed() {
        try (MockServer mock = new MockServer()) {
            mock.respond(200, chatResponse("我觉得这样写很好，但是没有 JSON", true));
            PromptPolishService service = new PromptPolishService(mock.config("deepseek-chat"));
            PolishResult r = service.polish("看向观众");
            check("响应非 JSON：状态 ERROR", r.isError(), r.getStatus() + " " + r.getMessage());

            // 换一种坏法再测：JSON 合法但 positive 是空白串
            mock.respond(200, chatResponse("{\"positive\":\"  \",\"notes\":\"\"}", true));
            PolishResult r2 = service.polish("看向观众");
            check("positive 为空：状态 ERROR", r2.isError() && r2.getMessage().contains("positive"), r2.getMessage());
        } catch (IOException e) {
            check("响应非 JSON 用例：启动 mock", false, e.toString());
        }
    }

    /**
     * 测试组⑧：未配置——url/key 全空时 polish 直接 ERROR（不发请求），
     * 提示文案同时指路 settings.json 与环境变量，isAvailable()=false。
     */
    private static void testUnconfigured() {
        PromptPolishService direct = new PromptPolishService(new LlmConfig("", "", "deepseek-chat", 30, 0.3, 800));
        PolishResult r = direct.polish("看向观众，暖光");
        check("未配置：状态 ERROR", r.isError(), r.getStatus() + " " + r.getMessage());
        check("未配置：提示 settings 与环境变量",
            r.getMessage().contains("settings.json") && r.getMessage().contains("ANIMLITE_LLM_API_KEY"), r.getMessage());
        check("未配置：isAvailable=false", !direct.isAvailable(), "");
    }

    /**
     * 测试组⑨：基础输入边界——空白草稿 / null 草稿 / 超 4000 字符草稿都应 ERROR，
     * 且都挡在网络请求之前（配置指向 127.0.0.1:9  discard 端口，真发请求会失败，借此反证没发）。
     */
    private static void testEmpty() {
        PromptPolishService service = new PromptPolishService(new LlmConfig("http://127.0.0.1:9", "k", "m", 10, 0.3, 100));
        check("空草稿：ERROR", service.polish("   ").isError(), service.polish("   ").getMessage());
        check("null 草稿：ERROR", service.polish(null).isError(), "");
        check("超长草稿：ERROR", service.polish("a".repeat(4001)).isError(), "");
    }

    /** 构造 OpenAI 兼容的 chat/completions 响应。 */
    private static String chatResponse(String content, boolean withUsage) {
        // 按真实响应结构逐层拼：choices[0].message.content 是被测代码真正读的字段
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
            // usage 可选：验证解析器对多余字段不敏感
            Map<String, Object> usage = new LinkedHashMap<>();
            usage.put("total_tokens", 123);
            root.put("usage", usage);
        }
        return Json.stringify(root);
    }

    /** 断言小工具：过则 passed++ 打 [PASS]，不过 failed++ 打 [FAIL] 附现场细节（不抛异常，跑完全部用例）。 */
    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("  [PASS] PromptPolish: " + name);
        } else {
            failed++;
            System.out.println("  [FAIL] PromptPolish: " + name + " | " + detail);
        }
    }

    /**
     * 静默递归删除临时目录：Files.walk 遍历后按路径深度倒序（先删子文件再删父目录），
     * 任何 IOException 都吞掉——清理失败不影响测试结论。
     */
    private static void deleteQuietly(Path root) {
        try {
            if (Files.exists(root)) {
                try (var stream = Files.walk(root)) {
                    // getNameCount 越大越深：倒序保证「先叶子后根」，否则目录非空删不掉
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
        final HttpServer server;                                  // JDK 内置轻量 HTTP 服务器
        final AtomicInteger calls = new AtomicInteger();          // 收到的请求次数（handler 线程写、测试线程读）
        final AtomicReference<String> lastBody = new AtomicReference<>("");  // 最近一次请求体原文
        final AtomicReference<String> lastAuth = new AtomicReference<>("");  // 最近一次 Authorization 头
        volatile String responseBody = "{}";                      // 下一次要回的响应体（volatile 保证跨线程可见）
        volatile int status = 200;                                // 下一次要回的状态码

        /** 起服务：绑定 127.0.0.1 端口 0（系统随机分配空闲端口，避免端口冲突），只挂 /chat/completions 一个路由。 */
        MockServer() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/chat/completions", this::handle);
            server.start();
        }

        /** 预设下一次响应（状态码 + 响应体）；可在同一实例上反复改，模拟不同场景。 */
        void respond(int status, String body) {
            this.status = status;
            this.responseBody = body;
        }

        /** 生成指向本 mock 的 LlmConfig：url 用实际分配到的端口，key 固定 test-key 供断言。 */
        LlmConfig config(String model) {
            return new LlmConfig("http://127.0.0.1:" + server.getAddress().getPort(), "test-key", model, 5, 0.3, 500);
        }

        /** 请求处理器（运行在 HttpServer 自己的线程）：记账（次数/鉴权头/请求体）→ 按预设回响应。 */
        private void handle(HttpExchange exchange) throws IOException {
            calls.incrementAndGet();
            lastAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            lastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(status, bytes.length); // 必须先发响应头再写体
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        }

        /** 关服务（try-with-resources 自动调）：stop(0) 立即停，不等存量连接。 */
        @Override
        public void close() {
            server.stop(0);
        }
    }
}