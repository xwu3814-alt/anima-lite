package animlite.service;

import animlite.model.CharacterCard;
import animlite.model.CharacterDraft;
import animlite.util.Json;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * ═══ 模块 8 · 新增角色 ═══
 *
 * 【一句话】模块 8 的离线自测：存储 / 检查器 / 采集器全链路验证，Danbooru 与 LLM
 *           都用本机 HttpServer 模拟，不联网、不需要 key，机房断网也能跑。
 * 【主流程位置】不在出图主流程里；由项目的统一自检入口调用 runTests()，
 *              返回失败数（0 = 全过）。它验证的正是「采草稿 → 校验 → 写盘」整条链。
 * 【课程知识点】JDK 内置 HttpServer 做 Mock 服务、临时目录隔离测试数据、
 *              AtomicInteger / AtomicReference 跨线程记录请求、try-with-resources 释放端口。
 * 【建议读法】runTests()（五个测试组的编排）→ MockServer（假 Danbooru + 假 LLM 怎么搭）
 *              → 各 testXxx（每组验证什么，组名即意图）。
 *
 * <p>本地轻量采集 + 保存的离线自测：Danbooru 与 LLM 都用本机 HttpServer 模拟，不联网。</p>
 */
public final class LocalCharacterSelfTest {

    private LocalCharacterSelfTest() {
        // 私有构造：纯静态测试入口，不允许被 new（工具类惯例）。
    }

    // 计数器：check() 每断言一次累加；runTests 结束时打印汇总并返回 failed。
    private static int passed;
    private static int failed;

    /**
     * 测试总入口：临时目录里依次跑五个测试组，返回失败断言数（0 = 全部通过）。
     * 组顺序：存储 → 检查器 →（起 MockServer）带 LLM 采集 / 无 LLM 采集 / 错误路径。
     * 任何组抛异常都计入 failed 并继续收尾；finally 保证临时目录删除、Mock 端口释放。
     */
    public static int runTests() {
        passed = 0;
        failed = 0;
        Path root = null;
        try {
            // 每次运行独立临时目录：测试写的卡/词库不污染真实项目数据
            root = Files.createTempDirectory("animlite-local-char-");
            testStore(root.resolve("store"));
            testTagValidator(root.resolve("validator"));
            // try-with-resources：MockServer 实现 AutoCloseable，组间共用一个假服务器
            try (MockServer mock = new MockServer()) {
                testCollectorWithLlm(mock);
                testCollectorWithoutLlm(mock);
                testCollectorErrors(mock);
            }
        } catch (Exception e) {
            failed++;
            System.out.println("  [FAIL] LocalCharacter: 测试异常 | " + e);
            e.printStackTrace(System.out);
        } finally {
            if (root != null) {
                deleteTree(root); // 无论成败都清理临时目录
            }
        }
        System.out.println("  [LocalCharacter] " + passed + " passed, " + failed + " failed");
        return failed;
    }

    /** 造一份「菲伦」测试草稿：字段齐全，供存储组复用（名字/标签可替换）。 */
    private static CharacterDraft draft(String name, String tag, String trigger, String subject,
                                        List<String> appearance, List<String> clothing) {
        return new CharacterDraft(tag, name, "Fern", "sousou_no_frieren", "葬送的芙莉莲",
            trigger, subject, appearance, clothing, List.of(), "一句说明", "");
    }

    /**
     * 测试组①：LocalCharacterStore 存储链路。
     * 验证：idFor 规则 / parseTags 规范化 / 写盘位置 / CharacterRepository 能加载新卡
     * 且各字段还原正确 / 同 ID 不覆盖会报错 / 允许覆盖后是新内容。
     */
    private static void testStore(Path root) throws Exception {
        CharacterDraft d = draft("菲伦", "fern_(sousou_no_frieren)",
            "fern \\(sousou no frieren\\), sousou no frieren", "1girl, solo",
            List.of("purple_hair", "long_hair"), List.of("white_dress"));
        check("idFor 使用 local/ + Danbooru 标签",
            "local/fern_(sousou_no_frieren)".equals(LocalCharacterStore.idFor(d)), LocalCharacterStore.idFor(d));
        check("parseTags 规范大小写/空白/去重",
            List.of("purple_hair", "long_hair", "white_dress").equals(
                LocalCharacterStore.parseTags(" Purple Hair, LONG_HAIR\npurple_hair, white dress ")),
            LocalCharacterStore.parseTags(" Purple Hair, LONG_HAIR\npurple_hair, white dress ").toString());

        Path file = LocalCharacterStore.save(root, d, false);
        check("保存写入 data/cards/local_*.json",
            file.startsWith(root.resolve("data").resolve("cards")) && Files.isRegularFile(file), file.toString());

        // 关键闭环：写出去的 JSON 必须能被模块 3 的仓库原样读回来（格式兼容性验证）
        CharacterRepository repo = new CharacterRepository();
        repo.reload(root);
        check("保存后仓库能加载（快照 0 + 本地 1）",
            repo.size() == 1 && repo.getLibraryCount() == 0 && repo.getCustomCount() == 1,
            "size=" + repo.size() + " lib=" + repo.getLibraryCount() + " custom=" + repo.getCustomCount());
        CharacterCard c = repo.get("local/fern_(sousou_no_frieren)");
        check("加载后 source = local", c != null && "local".equals(c.getSource()), c == null ? "null" : c.getSource());
        check("加载后 name/nameEn", c != null && "菲伦".equals(c.getName()) && "Fern".equals(c.getNameEn()), "");
        check("加载后 trigger/subject", c != null && d.trigger().equals(c.getTrigger())
            && "1girl, solo".equals(c.getSubject()), c == null ? "" : c.toPromptBlock());
        check("加载后 appearance/clothing",
            c != null && c.getAppearanceTags().equals(List.of("purple_hair", "long_hair"))
                && c.getClothingTags().equals(List.of("white_dress")), "");

        // 覆盖闸门：同 ID 再存且 overwrite=false 必须抛 IOException（用标志位接住验证）
        boolean dup = false;
        try {
            LocalCharacterStore.save(root, d, false);
        } catch (IOException expected) {
            dup = true;
        }
        check("不覆盖时已有 ID 会报错", dup, "没有抛 IOException");
        // 改名后允许覆盖：重载仓库应读到新名字（证明覆盖写生效且 ID 不变）
        CharacterDraft d2 = new CharacterDraft(d.tag(), "菲伦（改名）", d.nameEn(), d.work(), d.workName(),
            d.trigger(), d.subject(), d.appearance(), d.clothing(), d.negative(), d.notes(), d.warning());
        LocalCharacterStore.save(root, d2, true);
        repo.reload(root);
        check("覆盖保存后是新名称", "菲伦（改名）".equals(repo.get("local/fern_(sousou_no_frieren)").getName()), "");
    }

    /**
     * 测试组②：带 LLM 的自动采集（MockServer 同时假扮 Danbooru 和 LLM）。
     * 验证：候选解析排序 / collect 各字段（中文名、英文名、触发词转义、主体推断、
     * 外观服装来自候选）/ warning 提示 / 发给 LLM 的请求体确实带了标签和候选词。
     */
    private static void testCollectorWithLlm(MockServer mock) throws Exception {
        // 测试构造器注入：baseUrl 指向本机 Mock，LLM 配置也指向它（key/model 都是假的）
        LocalCharacterCollector collector = new LocalCharacterCollector(mock.baseUrl(),
            new LlmConfig(mock.baseUrl(), "test-key", "test-model", 5, 0.2, 500),
            HttpClient.newHttpClient());
        List<LocalCharacterCollector.Candidate> candidates = collector.searchCandidates("fern", "sousou_no_frieren");
        check("标签候选已解析并按热度排序",
            !candidates.isEmpty() && "fern_(sousou_no_frieren)".equals(candidates.get(0).tag())
                && candidates.get(0).postCount() == 100, candidates.toString());

        CharacterDraft d = collector.collect("fern_(sousou_no_frieren)", "菲伦", "葬送的芙莉莲");
        check("LLM 整理后取中文名", "菲伦".equals(d.name()), d.name());
        check("英文名由 LLM/标签补全", "Fern".equals(d.nameEn()), d.nameEn());
        check("触发词按 Danbooru 标签 + 作品生成",
            "fern \\(sousou no frieren\\), sousou no frieren".equals(d.trigger()), d.trigger());
        check("主体取自帖子高频人数标签", "1girl, solo".equals(d.subject()), d.subject());
        check("外观来自候选标签", d.appearance().contains("purple_hair") && d.appearance().contains("long_hair"),
            d.appearance().toString());
        check("服装来自候选标签", d.clothing().contains("white_dress"), d.clothing().toString());
        check("LLM 整理有提示", d.warning().contains("LLM"), d.warning());
        // 回看 Mock 记下的请求体：确认候选白名单真的发给了模型（防编造机制的输入侧）
        String llmRequest = mock.lastLlmBody.get();
        check("LLM 请求包含角色标签和候选词",
            llmRequest.contains("fern_(sousou_no_frieren)") && llmRequest.contains("purple_hair"), "");
    }

    /**
     * 测试组③：CharacterTagValidator 保存前检查（用真实种子词库 seed.json 的副本）。
     * 五份草稿分别验证：全合法零提示 / 中文名给词库建议 / 大小写规范化+表情提醒+未收录列出 /
     * 禁用词与坏格式报错 / 归错类自动移动并留痕。
     */
    private static void testTagValidator(Path root) throws Exception {
        // 把项目自带的种子词库拷进临时目录：检查器读的是副本，不动真数据
        Path promptDir = root.resolve("data").resolve("prompt_library");
        Files.createDirectories(promptDir);
        Files.copy(Path.of("data", "prompt_library", "seed.json"), promptDir.resolve("seed.json"));
        PromptLibraryService library = new PromptLibraryService(root);

        // 场景 A：全部合法且词库已收录 → 四类提示都应为空
        CharacterDraft good = new CharacterDraft("", "测试角色", "test", "", "测试作品",
            "test", "1girl, solo", List.of("purple_hair", "long_hair"),
            List.of("white_dress"), List.of(), "", "");
        CharacterTagValidator.Result pass = CharacterTagValidator.validate(good, library);
        check("检查通过：规则合法、词库已收录", pass.errors().isEmpty() && pass.changes().isEmpty()
            && pass.warnings().isEmpty() && pass.libraryMissing().isEmpty(),
            CharacterTagValidator.describe(pass));

        // 场景 B：中文标签（紫色头发/紫发）→ 词库翻译成 purple_hair；white_dress 从外观移到服装
        CharacterDraft cn = new CharacterDraft("", "测试角色", "test", "", "测试作品",
            "test", "1girl, solo", List.of("紫色头发", "紫发", "white_dress"),
            List.of(), List.of(), "", "");
        CharacterTagValidator.Result cnResult = CharacterTagValidator.validate(cn, library);
        check("中文名可给出词库建议", cnResult.errors().isEmpty()
            && cnResult.appearance().equals(List.of("purple_hair"))
            && cnResult.clothing().equals(List.of("white_dress")), CharacterTagValidator.describe(cnResult));
        check("中文建议在 changes 中说明", cnResult.changes().stream().anyMatch(s -> s.contains("紫色头发"))
            && cnResult.changes().stream().anyMatch(s -> s.contains("white_dress")), cnResult.changes().toString());

        // 场景 C：大小写/空白脏写法 + 表情词 smile + 词库没收录的 long_pointy_ears
        CharacterDraft odd = new CharacterDraft("", "测试角色", "test", "", "测试作品",
            "test", "1girl, Solo", List.of("Purple Hair", "smile", "long_pointy_ears"),
            List.of(), List.of("Blurry"), "", "");
        CharacterTagValidator.Result oddResult = CharacterTagValidator.validate(odd, library);
        check("大小写/空白自动规范化", oddResult.appearance().contains("purple_hair")
            && oddResult.subject().equals(List.of("1girl", "solo"))
            && oddResult.negative().equals(List.of("blurry")), CharacterTagValidator.describe(oddResult));
        check("表情类标签给提醒", oddResult.warnings().stream().anyMatch(s -> s.contains("smile")), oddResult.warnings().toString());
        check("本地词库未收录单独列出", oddResult.libraryMissing().contains("long_pointy_ears"), oddResult.libraryMissing().toString());

        // 场景 D：禁用词 nude + 非法字符 bad tag$ → 都必须进 errors（阻断保存）
        CharacterDraft bad = new CharacterDraft("", "测试角色", "test", "", "测试作品",
            "test", "1girl, solo", List.of("nude"), List.of("bad tag$"), List.of(), "", "");
        CharacterTagValidator.Result badResult = CharacterTagValidator.validate(bad, library);
        check("不允许入库的词会报错", badResult.errors().stream().anyMatch(s -> s.contains("nude")), badResult.errors().toString());
        check("格式不合法的词会报错", badResult.errors().stream().anyMatch(s -> s.contains("bad tag$")), badResult.errors().toString());

        // 场景 E：故意放反（裙子在外观、蓝眼在服装）→ assign 应移回正确列表并在 changes 留痕
        CharacterDraft move = new CharacterDraft("", "测试角色", "test", "", "测试作品",
            "test", "1girl, solo", List.of("white_dress"), List.of("blue_eyes"), List.of(), "", "");
        CharacterTagValidator.Result moveResult = CharacterTagValidator.validate(move, library);
        check("归错类的标签会移到正确列表",
            moveResult.clothing().contains("white_dress") && moveResult.appearance().contains("blue_eyes"),
            CharacterTagValidator.describe(moveResult));
        check("归类调整会在 changes 中说明",
            moveResult.changes().stream().anyMatch(s -> s.contains("white_dress"))
                && moveResult.changes().stream().anyMatch(s -> s.contains("blue_eyes")),
            moveResult.changes().toString());
    }

    /**
     * 测试组④：未配置 LLM 的采集回退（LlmConfig 全空串 = 未配置）。
     * 验证：llmConfigured=false / 规则归类仍能分出外观服装 / 表情动作词不混入 / 中文提示写明回退原因。
     */
    private static void testCollectorWithoutLlm(MockServer mock) throws Exception {
        LocalCharacterCollector collector = new LocalCharacterCollector(mock.baseUrl(),
            new LlmConfig("", "", "", 5, 0.2, 500), HttpClient.newHttpClient());
        check("未配置 LLM 时 isConfigured=false", !collector.llmConfigured(), collector.configSummary());
        CharacterDraft d = collector.collect("fern_(sousou_no_frieren)", "Fern", "");
        check("无 LLM 回退：外观", d.appearance().contains("purple_hair") && d.appearance().contains("purple_eyes"),
            d.appearance().toString());
        check("无 LLM 回退：服装", d.clothing().contains("white_dress") && d.clothing().contains("long_sleeves"),
            d.clothing().toString());
        // Mock 帖子串里混着 smile / looking_at_viewer：规则归类必须把它们挡在外面
        check("无 LLM 回退：不混入表情/动作", !d.appearance().contains("smile")
            && !d.clothing().contains("looking_at_viewer") && !d.appearance().contains("smile"), "");
        check("无 LLM 回退：有中文提示", d.warning().contains("未配置 LLM"), d.warning());
    }

    /**
     * 测试组⑤：错误路径。非法 Danbooru 标签（bad tag!）与空角色名都必须在入口被拒（抛 IOException），
     * 不发网络请求、不产出半成品草稿。
     */
    private static void testCollectorErrors(MockServer mock) throws Exception {
        LocalCharacterCollector collector = new LocalCharacterCollector(mock.baseUrl(),
            new LlmConfig("", "", "", 5, 0.2, 500), HttpClient.newHttpClient());
        boolean bad = false;
        try {
            collector.collect("bad tag!", "x", "");
        } catch (IOException expected) {
            bad = true;
        }
        check("非法 Danbooru 标签会被拒绝", bad, "没有抛 IOException");
        boolean empty = false;
        try {
            collector.searchCandidates("  ", "");
        } catch (IOException expected) {
            empty = true;
        }
        check("空角色名会被拒绝", empty, "没有抛 IOException");
    }

    /** 递归删临时目录：Files.walk 逆序（先文件后目录）逐个删；删不掉也静默（测试收尾尽力而为）。 */
    private static void deleteTree(Path root) {
        try (var stream = Files.walk(root)) {
            stream.sorted(Comparator.reverseOrder()).forEach(p -> { // 逆序 = 深的先删，目录才不会非空
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }

    /** 断言小工具：过则 passed++ 打 [PASS]，不过 failed++ 打 [FAIL] 并附实际值 detail。 */
    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("  [PASS] LocalCharacter: " + name);
        } else {
            failed++;
            System.out.println("  [FAIL] LocalCharacter: " + name + " | " + detail);
        }
    }

    /** 同时模拟 Danbooru 的 tags/posts/wiki 和 OpenAI 兼容的 /chat/completions。 */
    // 用 JDK 自带 com.sun.net.httpserver：零依赖起一个真 HTTP 服务，采集器照常发请求，
    // 只是地址换成本机随机端口——网络代码路径被完整 exercised，又不碰外网。
    private static final class MockServer implements AutoCloseable {
        final HttpServer server;
        final AtomicInteger tagCalls = new AtomicInteger();          // /tags.json 被调次数（Handler 线程写、测试线程读）
        final AtomicInteger llmCalls = new AtomicInteger();          // /chat/completions 被调次数
        final AtomicReference<String> lastLlmBody = new AtomicReference<>(""); // 最近一次 LLM 请求体（供断言回看）

        MockServer() throws IOException {
            // 端口传 0 = 让系统随机分配空闲端口，避免与其它进程撞车
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/tags.json", this::handleTags);
            server.createContext("/posts.json", this::handlePosts);
            server.createContext("/wiki_pages.json", this::handleWiki);
            server.createContext("/chat/completions", this::handleLlm);
            server.start();
        }

        /** 本机 Mock 的根地址（含随机端口），注入给采集器和 LlmConfig。 */
        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        /** 假 /tags.json：故意乱序返回两条候选（低热度在前），验证采集端自己会按热度排序。 */
        private void handleTags(HttpExchange exchange) throws IOException {
            tagCalls.incrementAndGet();
            List<Object> list = new ArrayList<>();
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("name", "fern_(sousou_no_frieren)");
            a.put("post_count", 100);
            Map<String, Object> b = new LinkedHashMap<>();
            b.put("name", "fern_other");
            b.put("post_count", 5);
            list.add(b); // 低热度先给：排序正确的话 fern_(sousou_no_frieren) 应排第一
            list.add(a);
            send(exchange, 200, Json.stringify(list));
        }

        /** 假 /posts.json：20 条帖子全用同一串通用标签（含表情/动作干扰词），每个词计数=20。 */
        private void handlePosts(HttpExchange exchange) throws IOException {
            List<Object> list = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("tag_string_general",
                    "1girl solo purple_hair long_hair purple_eyes white_dress long_sleeves smile looking_at_viewer");
                list.add(p);
            }
            send(exchange, 200, Json.stringify(list));
        }

        /** 假 /wiki_pages.json：一段带 DText 内链的简介，顺带验证 stripDText 的清洗路径。 */
        private void handleWiki(HttpExchange exchange) throws IOException {
            List<Object> list = new ArrayList<>();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("body", "Fern is a mage. [[purple hair]] and [[white dress]].");
            list.add(row);
            send(exchange, 200, Json.stringify(list));
        }

        /** 假 /chat/completions：记下请求体，按 OpenAI 格式回一份「整理好的菲伦」JSON（标签都在候选里）。 */
        private void handleLlm(HttpExchange exchange) throws IOException {
            llmCalls.incrementAndGet();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            lastLlmBody.set(body); // AtomicReference：Handler 线程写，测试线程稍后读，跨线程安全发布
            Map<String, Object> inner = new LinkedHashMap<>();
            inner.put("nameZh", "菲伦");
            inner.put("nameEn", "Fern");
            inner.put("workZh", "葬送的芙莉莲");
            inner.put("appearance", List.of("purple_hair", "long_hair"));
            inner.put("clothing", List.of("white_dress"));
            inner.put("notes", "测试说明");
            // 逐层包成 choices[0].message.content——与真实 OpenAI 兼容响应同构
            Map<String, Object> message = new LinkedHashMap<>();
            message.put("content", Json.stringify(inner));
            Map<String, Object> choice = new LinkedHashMap<>();
            choice.put("message", message);
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("choices", List.of(choice));
            send(exchange, 200, Json.stringify(response));
        }

        /** 统一回包：UTF-8 JSON，Content-Length 精确到字节数；try-with-resources 关响应流。 */
        private static void send(HttpExchange exchange, int status, String body) throws IOException {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        }

        /** 关服务器（stop(0) 立即停）：try-with-resources 在测试组结束时自动调，释放端口。 */
        @Override
        public void close() {
            server.stop(0);
        }
    }
}