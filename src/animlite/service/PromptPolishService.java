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
 * ═══ 模块 9 · 词库与润色 ═══
 *
 * 【一句话】把用户的创作草稿交给 LLM 扩写成英文标签建议：调 OpenAI 兼容的
 *           /chat/completions，解析返回 JSON、规整标签串，输入输出各过一遍安全检查；
 *           只产出「建议」，绝不自动写回、不提交出图、不改角色身份。
 * 【主流程位置】上游：PromptPolishDialog（模块 11 MainFrame 菜单/按钮打开）在后台线程调 polish()，
 *              Main#runPolishCli（--polish= 冒烟入口）、PromptPolishSelfTest（本机 mock 测试）也调它；
 *              下游：HTTP → LLM 服务（data/settings.json 的 llm 配置或 ANIMLITE_LLM_* 环境变量），
 *              结果 PolishResult 回到对话框展示，用户点「采用」才由回调写回创作词。
 * 【课程知识点】JDK HttpClient 同步 HTTP 调用、JSON 请求体拼装与响应解析、
 *              防御式编程（失败一律转成带中文原因的结果对象而不抛异常）、文本块（"""）。
 * 【建议读法】polish()（主线：检查→请求→解析）→ buildBody()（请求体怎么拼）
 *              → parseResponse()（响应怎么拆）→ extractJsonObject()/normalizeSuggestion()（容错小工具）。
 *
 * <p>提示词润色（LLM 版）。</p>
 *
 * <p>角色身份 / 外观 / 服装永远来自只读 refcard，不交给模型改写。</p>
 *
 * <p>一次调用的完整流程：
 *   草稿 → 输入检查 → 调用 OpenAI 兼容的 /chat/completions
 *        → 解析 JSON → 规整标签串 → 输出检查 → 返回 PolishResult</p>
 *
 * <p>本服务不抛业务异常（除参数错误），所有失败都变成带中文原因的
 * PolishResult.ERROR / REJECTED，方便 Swing 对话框直接显示。</p>
 */
public final class PromptPolishService {

    /**
     * 系统提示词（写死，不让用户 / 模型注入覆盖）。
     * 用文本块 """ 书写多行字符串；规则第 2 条就是「身份边界」：只许写创作层，
     * 角色外貌/服装由 refcard 提供——这是本模块「不改身份」承诺在提示词层的落点。
     */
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

    // ── 依赖（构造时定好，之后不变）──
    private final LlmConfig config;   // LLM 配置：url/apiKey/model/超时/温度/max_tokens（settings.json 或环境变量）
    private final HttpClient http;    // JDK 自带 HTTP 客户端：连接超时 10 秒，跟随重定向

    /**
     * 常规构造：从项目根目录读配置（data/settings.json → llm，缺省回落环境变量）。
     * 调用方：Main#runPolishCli、MainFrame 打开润色对话框前 new 一次。
     */
    public PromptPolishService(java.nio.file.Path root) {
        this(LlmConfig.load(root), null);
    }

    /** 测试用：可注入固定配置（PromptPolishSelfTest 用它指向本机 mock 服务器）。 */
    public PromptPolishService(LlmConfig config) {
        this(config, null);
    }

    /**
     * 真正干活的私有构造：两个公开构造都转调这里。
     * config 为 null 时给一份全空的默认配置（isConfigured()=false，polish 会报「未配置」而不是崩）；
     * http 为 null 时自建客户端——连接超时 10 秒、NORMAL 跟随重定向（3xx 自动跟）。
     */
    private PromptPolishService(LlmConfig config, HttpClient http) {
        this.config = config == null ? new LlmConfig("", "", "", 60, 0.3, 800) : config;
        this.http = http != null ? http : HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    }

    /** 取当前 LLM 配置（对话框显示模型名用）。 */
    public LlmConfig getConfig() {
        return config;
    }

    /** 是否已配置可用（url/key/model 齐了才算）；界面据此决定提示「未配置」还是「准备就绪」。 */
    public boolean isAvailable() {
        return config.isConfigured();
    }

    /** 一行人话状态描述（不含 key），显示在对话框顶部「润色模型：…」。 */
    public String status() {
        return config.describe();
    }

    /**
     * 润色一段创作草稿（本类唯一业务入口）。
     * 调用方：PromptPolishDialog 的 SwingWorker 后台线程、Main#runPolishCli、PromptPolishSelfTest。
     * 主线：空/超长检查 → 输入安全检查 → 配置检查 → 发 HTTP → 解析响应。
     * 任何一步失败都不抛异常，而是返回带中文原因的 PolishResult（ERROR/REJECTED）。
     *
     * @param draft 用户输入的创作词（中文或英文），可为 null / 空
     * @return PolishResult：OK 带建议文本；REJECTED 被安全校验拦截；ERROR 其它失败
     */
    public PolishResult polish(String draft) {
        // ── 第 1 步：基础输入检查（空草稿 / 超长，挡在最前面，不浪费网络请求）──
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

        // ── 第 2 步：配置检查——没配 LLM 就给出「去哪配」的中文指引 ──
        if (!config.isConfigured()) {
            return PolishResult.error(original,
                "尚未配置润色模型。请在 data/settings.json 的 llm 里配置 url / apiKey / model，"
                    + "或设置环境变量 ANIMLITE_LLM_URL / ANIMLITE_LLM_API_KEY / ANIMLITE_LLM_MODEL。");
        }

        // ── 第 3 步：拼 HTTP 请求并同步发送（调用方已在后台线程，这里阻塞不影响界面）──
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(config.chatEndpoint()))
                .timeout(Duration.ofSeconds(config.getTimeoutSeconds()))          // 单请求超时（区别于连接超时）
                .header("Content-Type", "application/json; charset=utf-8")        // 声明 JSON + UTF-8
                .header("Authorization", "Bearer " + config.getApiKey())          // OpenAI 兼容鉴权：Bearer token
                .POST(HttpRequest.BodyPublishers.ofString(buildBody(original), StandardCharsets.UTF_8))
                .build();

            // send 是同步阻塞调用；BodyHandlers.ofString 把响应体按 UTF-8 读成字符串
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                // 非 2xx：尽量从响应体里挖出服务端错误信息，拼进中文提示
                String detail = extractErrorMessage(response.body());
                return PolishResult.error(original, "LLM 请求失败 HTTP " + response.statusCode()
                    + (detail.isEmpty() ? "" : "：" + detail));
            }
            return parseResponse(original, response.body());
        } catch (java.net.http.HttpTimeoutException e) {
            // 超时单独接：给出配置的秒数，方便用户判断要不要调大 timeoutSeconds
            return PolishResult.error(original, "LLM 请求超时（" + config.getTimeoutSeconds() + " 秒）。");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // 并发礼仪：恢复中断标记，不吞掉中断请求
            return PolishResult.error(original, "LLM 调用被中断。");
        } catch (IOException | RuntimeException e) {
            // 网络错/URI 非法等兜底：错误信息截断到 260 字符，避免对话框被长堆栈刷屏
            return PolishResult.error(original, "调用 LLM 失败：" + shortText(String.valueOf(e.getMessage()), 260));
        }
    }

    /**
     * 拼 /chat/completions 的请求体 JSON（OpenAI 兼容格式）。
     * 只被 polish() 调用。LinkedHashMap 保证字段按插入顺序序列化，便于测试断言与抓包阅读。
     * messages = system（写死的规则）+ user（草稿 + 再次强调身份边界的后缀）。
     */
    private String buildBody(String draft) {
        // system 消息：SYSTEM_PROMPT 原文，模型必须遵守的规则都在这里
        Map<String, Object> system = new LinkedHashMap<>();
        system.put("role", "system");
        system.put("content", SYSTEM_PROMPT);
        // user 消息：草稿前后包一层说明，二次提醒「只润色创作层、只返回 JSON」（防模型跑偏）
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("role", "user");
        user.put("content", "[创作草稿]\n" + draft
            + "\n\n（只润色这段草稿的创作层，角色身份/外貌/服装由只读 refcard 提供，不要复述或修改。只返回 JSON。）");

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", config.getModel());
        body.put("messages", List.of(system, user));
        body.put("temperature", config.getTemperature()); // 低温度（默认 0.3）：润色要稳定，不要天马行空
        body.put("max_tokens", config.getMaxTokens());    // 限制输出长度，控制花费与时延
        body.put("stream", false);                        // 非流式：一次拿完整响应，解析简单
        if (config.getModel().toLowerCase().contains("deepseek")) {
            // 与 Anima 的 DeepSeek V4 接入一致：关闭思考，提速；该参数 DeepSeek 官方支持
            Map<String, Object> thinking = new LinkedHashMap<>();
            thinking.put("type", "disabled");
            body.put("thinking", thinking);
        }
        return Json.stringify(body); // 自研轻量 JSON 工具（util.Json）序列化成字符串
    }

    /**
     * 解析 LLM 响应 → PolishResult。只被 polish() 在 HTTP 2xx 后调用。
     * 层层剥壳：外层响应 JSON → choices[0].message.content → content 里的业务 JSON
     * → positive/negative/notes 三字段 → 规整 → 输出安全检查。
     * 任何一层不符合预期都返回 ERROR（带中文原因），解析异常统一兜底。
     */
    private PolishResult parseResponse(String original, String responseBody) {
        try {
            // ── 外层：OpenAI 兼容响应结构 ──
            Map<String, Object> root = Json.asObject(Json.parse(responseBody));
            Object error = root.get("error");
            if (error != null) {
                // 有些服务 HTTP 200 但 body 里带 error 字段，也要当失败处理
                String message = extractErrorMessage(responseBody);
                return PolishResult.error(original, "LLM 返回错误：" + message);
            }
            List<Object> choices = Json.asArray(root.get("choices"));
            if (choices.isEmpty()) {
                return PolishResult.error(original, "LLM 响应里没有 choices。");
            }
            // 只取第一个候选（非流式、单候选场景足够）
            Map<String, Object> first = Json.asObject(choices.get(0));
            Map<String, Object> message = Json.asObject(first.get("message"));
            String content = Json.string(message, "content", "");
            if (content == null || content.isBlank()) {
                return PolishResult.error(original, "LLM 返回了空内容。");
            }
            // ── 内层：content 本身应是一个业务 JSON（模型可能包代码块/寒暄，先提取）──
            String json = extractJsonObject(content);
            if (json == null) {
                return PolishResult.error(original, "LLM 没有按 JSON 格式返回：" + shortText(content, 220));
            }
            Map<String, Object> obj = Json.asObject(Json.parse(json));
            String suggestion = normalizeSuggestion(asText(obj.get("positive"))); // 正面建议：规整成标准逗号串
            String negative = normalizeSuggestion(asText(obj.get("negative")));   // 负面建议：同样规整（可为空）
            String notes = asText(obj.get("notes")).trim();                       // 模型的一句中文说明
            if (suggestion.isEmpty()) {
                return PolishResult.error(original, "LLM 返回的 positive 为空，未生成可用建议。");
            }

            // ② 输出检查：模型输出可能被提示注入带偏，返回前再查一次
            SafetyGuard.Result outGuard = SafetyGuard.check(suggestion + "\n" + negative);
            if (outGuard.isBlocked()) {
                return PolishResult.rejected(original, "模型输出未通过文本校验，已忽略。" + outGuard.getMessage());
            }
            // 成功：notes 截断到 400 字符防止超长说明刷屏；带上模型名供界面展示
            return PolishResult.ok(original, suggestion, negative, shortText(notes, 400), config.getModel());
        } catch (RuntimeException e) {
            // JSON 结构不对/类型转换失败等：统一兜底成 ERROR，不把异常抛给界面
            return PolishResult.error(original, "解析 LLM 响应失败：" + shortText(String.valueOf(e.getMessage()), 220));
        }
    }

    /** 取 content 里第一个 { 到最后一个 } 之间的 JSON（兼容 ```json 代码块 / 句首寒暄）。 */
    private static String extractJsonObject(String content) {
        String text = content.trim();
        // 模型不听话包了 Markdown 代码块时：剥掉首行 ```xxx 和末尾 ```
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
        // 首个 { 到末个 } 之间即视为 JSON 主体（容忍前后寒暄文字）；找不到/顺序颠倒返回 null
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        return text.substring(start, end + 1);
    }

    /**
     * 把 JSON 字段值宽容地转成文本：null → 空串；数组 → 逗号拼接
     * （有的模型会把 positive 返回成标签数组而不是字符串，这里兼容）；其它 → toString。
     */
    private static String asText(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof List<?> list) { // Java 16+ 模式匹配：判断类型的同时完成强转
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

    /**
     * 规整模型给的标签串成「a, b, c」标准形态：
     * 去首尾成对引号 → 换行变逗号 → 逗号两侧空白归一 → 合并连续逗号 → 去首尾逗号 → 去末尾句号。
     * 目的：不管模型输出多随性，进 PolishResult 的都是干净可对比的标签串。
     */
    private static String normalizeSuggestion(String raw) {
        String s = raw == null ? "" : raw.trim();
        // 模型有时把整串再包一层引号（"a, b"），成对才剥，避免误伤单个引号
        if (s.length() >= 2) {
            char first = s.charAt(0);
            char last = s.charAt(s.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                s = s.substring(1, s.length() - 1).trim();
            }
        }
        s = s.replace("\r", "").replace("\n", ", ");      // 换行分隔 → 逗号分隔
        s = s.replaceAll("\\s*,\\s*", ", ");               // 逗号两侧空白统一成「, 」
        s = s.replaceAll(",\\s*,+", ", ");                 // 连续逗号（含中间空白）合并成一个
        s = s.replaceAll("^,\\s*|\\s*,$", "");             // 去掉开头/结尾多余的逗号
        if (s.endsWith(".")) {
            s = s.substring(0, s.length() - 1);            // 模型爱在句尾加句号，标签串不需要
        }
        return s.trim();
    }

    /**
     * 从错误响应体里挖人类可读的错误信息：
     * 优先 {"error":{"message":…}}（OpenAI 风格），其次顶层 {"message":…}，
     * 都不是 JSON 就退回截断后的原文。只被 polish/parseResponse 的失败分支调用。
     */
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
                    // 嵌套结构：error.message 是最常见的服务端错误文案位置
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

    /** 把任意文本压成单行并截断到 max 字符（超出补省略号）：错误/说明信息统一用它防刷屏。 */
    private static String shortText(String text, int max) {
        if (text == null) {
            return "";
        }
        String oneLine = text.replaceAll("\\s+", " ").trim(); // 所有空白（含换行）折叠成单个空格
        return oneLine.length() <= max ? oneLine : oneLine.substring(0, max) + "…";
    }
}