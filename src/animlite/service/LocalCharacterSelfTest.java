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
 * 本地轻量采集 + 保存的离线自测：Danbooru 与 LLM 都用本机 HttpServer 模拟，不联网。
 */
public final class LocalCharacterSelfTest {

    private LocalCharacterSelfTest() {
    }

    private static int passed;
    private static int failed;

    public static int runTests() {
        passed = 0;
        failed = 0;
        Path root = null;
        try {
            root = Files.createTempDirectory("animlite-local-char-");
            testStore(root.resolve("store"));
            testTagValidator(root.resolve("validator"));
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
                deleteTree(root);
            }
        }
        System.out.println("  [LocalCharacter] " + passed + " passed, " + failed + " failed");
        return failed;
    }

    private static CharacterDraft draft(String name, String tag, String trigger, String subject,
                                        List<String> appearance, List<String> clothing) {
        return new CharacterDraft(tag, name, "Fern", "sousou_no_frieren", "葬送的芙莉莲",
            trigger, subject, appearance, clothing, List.of(), "一句说明", "");
    }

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

        boolean dup = false;
        try {
            LocalCharacterStore.save(root, d, false);
        } catch (IOException expected) {
            dup = true;
        }
        check("不覆盖时已有 ID 会报错", dup, "没有抛 IOException");
        CharacterDraft d2 = new CharacterDraft(d.tag(), "菲伦（改名）", d.nameEn(), d.work(), d.workName(),
            d.trigger(), d.subject(), d.appearance(), d.clothing(), d.negative(), d.notes(), d.warning());
        LocalCharacterStore.save(root, d2, true);
        repo.reload(root);
        check("覆盖保存后是新名称", "菲伦（改名）".equals(repo.get("local/fern_(sousou_no_frieren)").getName()), "");
    }

    private static void testCollectorWithLlm(MockServer mock) throws Exception {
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
        String llmRequest = mock.lastLlmBody.get();
        check("LLM 请求包含角色标签和候选词",
            llmRequest.contains("fern_(sousou_no_frieren)") && llmRequest.contains("purple_hair"), "");
    }

    private static void testTagValidator(Path root) throws Exception {
        Path promptDir = root.resolve("data").resolve("prompt_library");
        Files.createDirectories(promptDir);
        Files.copy(Path.of("data", "prompt_library", "seed.json"), promptDir.resolve("seed.json"));
        PromptLibraryService library = new PromptLibraryService(root);

        CharacterDraft good = new CharacterDraft("", "测试角色", "test", "", "测试作品",
            "test", "1girl, solo", List.of("purple_hair", "long_hair"),
            List.of("white_dress"), List.of(), "", "");
        CharacterTagValidator.Result pass = CharacterTagValidator.validate(good, library);
        check("检查通过：规则合法、词库已收录", pass.errors().isEmpty() && pass.changes().isEmpty()
            && pass.warnings().isEmpty() && pass.libraryMissing().isEmpty(),
            CharacterTagValidator.describe(pass));

        CharacterDraft cn = new CharacterDraft("", "测试角色", "test", "", "测试作品",
            "test", "1girl, solo", List.of("紫色头发", "紫发", "white_dress"),
            List.of(), List.of(), "", "");
        CharacterTagValidator.Result cnResult = CharacterTagValidator.validate(cn, library);
        check("中文名可给出词库建议", cnResult.errors().isEmpty()
            && cnResult.appearance().equals(List.of("purple_hair"))
            && cnResult.clothing().equals(List.of("white_dress")), CharacterTagValidator.describe(cnResult));
        check("中文建议在 changes 中说明", cnResult.changes().stream().anyMatch(s -> s.contains("紫色头发"))
            && cnResult.changes().stream().anyMatch(s -> s.contains("white_dress")), cnResult.changes().toString());

        CharacterDraft odd = new CharacterDraft("", "测试角色", "test", "", "测试作品",
            "test", "1girl, Solo", List.of("Purple Hair", "smile", "long_pointy_ears"),
            List.of(), List.of("Blurry"), "", "");
        CharacterTagValidator.Result oddResult = CharacterTagValidator.validate(odd, library);
        check("大小写/空白自动规范化", oddResult.appearance().contains("purple_hair")
            && oddResult.subject().equals(List.of("1girl", "solo"))
            && oddResult.negative().equals(List.of("blurry")), CharacterTagValidator.describe(oddResult));
        check("表情类标签给提醒", oddResult.warnings().stream().anyMatch(s -> s.contains("smile")), oddResult.warnings().toString());
        check("本地词库未收录单独列出", oddResult.libraryMissing().contains("long_pointy_ears"), oddResult.libraryMissing().toString());

        CharacterDraft bad = new CharacterDraft("", "测试角色", "test", "", "测试作品",
            "test", "1girl, solo", List.of("nude"), List.of("bad tag$"), List.of(), "", "");
        CharacterTagValidator.Result badResult = CharacterTagValidator.validate(bad, library);
        check("不允许入库的词会报错", badResult.errors().stream().anyMatch(s -> s.contains("nude")), badResult.errors().toString());
        check("格式不合法的词会报错", badResult.errors().stream().anyMatch(s -> s.contains("bad tag$")), badResult.errors().toString());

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

    private static void testCollectorWithoutLlm(MockServer mock) throws Exception {
        LocalCharacterCollector collector = new LocalCharacterCollector(mock.baseUrl(),
            new LlmConfig("", "", "", 5, 0.2, 500), HttpClient.newHttpClient());
        check("未配置 LLM 时 isConfigured=false", !collector.llmConfigured(), collector.configSummary());
        CharacterDraft d = collector.collect("fern_(sousou_no_frieren)", "Fern", "");
        check("无 LLM 回退：外观", d.appearance().contains("purple_hair") && d.appearance().contains("purple_eyes"),
            d.appearance().toString());
        check("无 LLM 回退：服装", d.clothing().contains("white_dress") && d.clothing().contains("long_sleeves"),
            d.clothing().toString());
        check("无 LLM 回退：不混入表情/动作", !d.appearance().contains("smile")
            && !d.clothing().contains("looking_at_viewer") && !d.appearance().contains("smile"), "");
        check("无 LLM 回退：有中文提示", d.warning().contains("未配置 LLM"), d.warning());
    }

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

    private static void deleteTree(Path root) {
        try (var stream = Files.walk(root)) {
            stream.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }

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
    private static final class MockServer implements AutoCloseable {
        final HttpServer server;
        final AtomicInteger tagCalls = new AtomicInteger();
        final AtomicInteger llmCalls = new AtomicInteger();
        final AtomicReference<String> lastLlmBody = new AtomicReference<>("");

        MockServer() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/tags.json", this::handleTags);
            server.createContext("/posts.json", this::handlePosts);
            server.createContext("/wiki_pages.json", this::handleWiki);
            server.createContext("/chat/completions", this::handleLlm);
            server.start();
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        private void handleTags(HttpExchange exchange) throws IOException {
            tagCalls.incrementAndGet();
            List<Object> list = new ArrayList<>();
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("name", "fern_(sousou_no_frieren)");
            a.put("post_count", 100);
            Map<String, Object> b = new LinkedHashMap<>();
            b.put("name", "fern_other");
            b.put("post_count", 5);
            list.add(b);
            list.add(a);
            send(exchange, 200, Json.stringify(list));
        }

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

        private void handleWiki(HttpExchange exchange) throws IOException {
            List<Object> list = new ArrayList<>();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("body", "Fern is a mage. [[purple hair]] and [[white dress]].");
            list.add(row);
            send(exchange, 200, Json.stringify(list));
        }

        private void handleLlm(HttpExchange exchange) throws IOException {
            llmCalls.incrementAndGet();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            lastLlmBody.set(body);
            Map<String, Object> inner = new LinkedHashMap<>();
            inner.put("nameZh", "菲伦");
            inner.put("nameEn", "Fern");
            inner.put("workZh", "葬送的芙莉莲");
            inner.put("appearance", List.of("purple_hair", "long_hair"));
            inner.put("clothing", List.of("white_dress"));
            inner.put("notes", "测试说明");
            Map<String, Object> message = new LinkedHashMap<>();
            message.put("content", Json.stringify(inner));
            Map<String, Object> choice = new LinkedHashMap<>();
            choice.put("message", message);
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("choices", List.of(choice));
            send(exchange, 200, Json.stringify(response));
        }

        private static void send(HttpExchange exchange, int status, String body) throws IOException {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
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
