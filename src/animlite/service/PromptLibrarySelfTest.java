package animlite.service;

import animlite.model.PromptCategory;
import animlite.model.PromptTerm;
import animlite.util.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * PromptLibraryService 的离线自测。
 *
 * 全部使用系统临时目录里的 9 条小夹具（seed.json → library.json），
 * 不依赖仓库 data/prompt_library 的大种子，不联网，验证完清理临时目录。
 * 运行：java -Dfile.encoding=UTF-8 -cp &lt;编译输出&gt; animlite.service.PromptLibrarySelfTest
 */
public final class PromptLibrarySelfTest {

    private static int passed;
    private static int failed;

    private PromptLibrarySelfTest() {
    }

    public static void main(String[] args) {
        int failures = runTests();
        if (failures > 0) {
            System.exit(1);
        }
    }

    /** 每个模块统一的测试入口：打印 [PASS]/[FAIL]，返回失败数。 */
    public static int runTests() {
        passed = 0;
        failed = 0;
        Path root = null;
        try {
            root = Files.createTempDirectory("animlite-promptlib-test-");
            run(root);
        } catch (Throwable t) {
            failed++;
            System.out.println("  [FAIL] PromptLibrary: 自测异常终止 | " + t);
            t.printStackTrace(System.out);
        } finally {
            deleteQuietly(root);
            if (root != null && Files.exists(root)) {
                failed++;
                System.out.println("  [FAIL] PromptLibrary: 临时目录清理失败 | " + root);
            }
        }
        System.out.println("  [PromptLibrary] " + passed + " passed, " + failed + " failed");
        return failed;
    }

    private static void run(Path root) throws Exception {
        final Path dataDir = root.resolve("data").resolve("prompt_library");
        final Path seedFile = dataDir.resolve("seed.json");
        final Path libraryFile = dataDir.resolve("library.json");
        final Path backupFile = dataDir.resolve("library.json.bak");
        final Path tmpFile = dataDir.resolve("library.json.tmp");
        Files.createDirectories(dataDir);
        Files.writeString(seedFile, fixtureSeedJson(), StandardCharsets.UTF_8);

        // ── 1. 首次启动：library.json 不存在 → 从 seed 初始化 ─────────────────────
        PromptLibraryService svc = new PromptLibraryService(root);
        check("加载 seed：词条数 9", svc.count() == 9, "count=" + svc.count());
        check("加载 seed：library.json 自动生成", Files.isRegularFile(libraryFile), "缺少 library.json");
        check("加载 seed：getLoadMessage 提示来自种子",
                svc.getLoadMessage().contains("种子"), svc.getLoadMessage());
        check("加载 seed：get() 取到内置词条",
                svc.get("purple_hair") != null && "紫色头发".equals(svc.get("purple_hair").getZh()), "");
        check("get() 支持大小写/空格：'  Purple Hair  '",
                svc.get("  Purple Hair  ") != null && "purple_hair".equals(svc.get("  Purple Hair  ").getTag()), "");
        check("get() 不存在返回 null", svc.get("no_such_term") == null, "");
        check("braid 不被 bra 子串误伤（seed 里仍在）", svc.get("braid") != null, "");

        List<PromptCategory> cats = svc.categories();
        check("分类：10 个且按 order 排序",
                cats.size() == 10
                        && "appearance".equals(cats.get(0).getId())
                        && "other".equals(cats.get(9).getId()),
                "size=" + cats.size());
        check("分类：中文名与 id 对应", "外观".equals(cats.get(0).getName())
                && "其他".equals(cats.get(9).getName()), cats.get(0).getName());
        check("all() 返回全部 9 条快照", svc.all().size() == 9 && svc.all().get(0).getTag() != null, "");

        // ── 2. 搜索：中文名 / 别名 / tag / description / 分类 / 收藏 ─────────────
        check("搜索中文名「紫色」", exactly(svc.search("紫色", null, false), "purple_hair"),
                tags(svc.search("紫色", null, false)));
        check("搜索别名「紫毛」", exactly(svc.search("紫毛", null, false), "purple_hair"),
                tags(svc.search("紫毛", null, false)));
        check("搜索 tag 忽略大小写「PURPLE_HAIR」", exactly(svc.search("PURPLE_HAIR", null, false), "purple_hair"),
                tags(svc.search("PURPLE_HAIR", null, false)));
        check("搜索 description 独有词「及膝」", exactly(svc.search("及膝", null, false), "white_dress"),
                tags(svc.search("及膝", null, false)));
        check("搜索中文名「长发」命中 long_hair", exactly(svc.search("长发", null, false), "long_hair"),
                tags(svc.search("长发", null, false)));
        check("keyword 为空 = 全部", svc.search("", null, false).size() == 9
                && svc.search("   ", null, false).size() == 9, "");
        check("分类筛选 appearance = 4 条",
                svc.search("", "appearance", false).size() == 4
                        && allCategory(svc.search("", "appearance", false), "appearance"), "");
        check("未知分类筛选返回空", svc.search("", "no_such_category", false).isEmpty(), "");
        check("只看收藏 = smile + sunset",
                svc.search("", null, true).size() == 2
                        && exactly(svc.search("笑脸", null, true), "smile")
                        && exactly(svc.search("夕阳", null, true), "sunset"),
                tags(svc.search("", null, true)));
        check("分类 + 只看收藏：expression 只有 smile",
                exactly(svc.search("", "expression", true), "smile"), "");
        check("搜索不扩展到 example 字段",
                svc.search("looking_at_viewer", null, false).isEmpty(), "");

        // ── 3. add：规范化、自动填源/时间、持久化、备份 ──────────────────────────
        int countBeforeAdd = svc.count();
        PromptTerm added = svc.add(new PromptTerm("  Fairy Light  ", "仙女光", List.of("仙光", "精灵光"),
                "lighting", "柔和梦幻的仙气光效", "fairy_light, portrait", false));
        check("add：tag 规范化为 fairy_light", "fairy_light".equals(added.getTag()), added.getTag());
        check("add：source 缺省 user", "user".equals(added.getSource()), added.getSource());
        check("add：createdAt/updatedAt 自动填写且为 ISO 时间",
                !added.getCreatedAt().isEmpty() && !added.getUpdatedAt().isEmpty()
                        && parsesIso(added.getCreatedAt()) && parsesIso(added.getUpdatedAt()),
                added.getCreatedAt());
        check("add：count 增加 9→10", svc.count() == countBeforeAdd + 1 && svc.get("fairy_light") != null, "");
        check("add：返回词条可按别名搜索", exactly(svc.search("精灵光", null, false), "fairy_light"), "");
        check("add：保存后 .bak 存在", Files.isRegularFile(backupFile), "");
        check("add：保存后没有遗留 library.json.tmp", !Files.exists(tmpFile), "");
        check("add：.bak 是修改前快照（9 条），library 是修改后（10 条）",
                jsonTermCount(backupFile) == countBeforeAdd && jsonTermCount(libraryFile) == countBeforeAdd + 1,
                "bak=" + jsonTermCount(backupFile) + " lib=" + jsonTermCount(libraryFile));

        PromptLibraryService reloaded = new PromptLibraryService(root);
        check("add：新实例仍存在且 count=10",
                reloaded.count() == 10 && reloaded.get("fairy_light") != null, "count=" + reloaded.count());
        check("正常加载的新实例 loadMessage 为空", reloaded.getLoadMessage().isEmpty(), reloaded.getLoadMessage());
        check("add：重载后字段保持", "仙女光".equals(reloaded.get("fairy_light").getZh())
                && reloaded.get("fairy_light").getAliases().contains("仙光"), "");

        // ── 4. 校验失败：重复 tag / 字段不合法 / 非法 tag / 不存在分类 ──────────
        final PromptLibraryService base = svc;
        expectFails("重复 tag 报错", "已存在", () ->
                base.add(new PromptTerm("purple_hair", "重复", List.of(), "appearance", "", "", false)));
        expectFails("规范化后重复仍报错", "已存在", () ->
                base.add(new PromptTerm(" Purple Hair ", "重复", List.of(), "appearance", "", "", false)));
        check("重复失败后 count 仍为 10", svc.count() == 10, "");

        expectFails("校验未通过：tag 含 nude", new String[]{"校验", "nude"}, () ->
                base.add(new PromptTerm("nude_pose", "姿势", List.of(), "other", "", "", false)));
        expectFails("校验未通过：zh 含「乳头」", new String[]{"校验", "乳头"}, () ->
                base.add(new PromptTerm("safe_custom_two", "乳头", List.of(), "other", "", "", false)));
        expectFails("校验未通过：alias 含「色情」", new String[]{"校验", "色情"}, () ->
                base.add(new PromptTerm("safe_custom_three", "自建词条", List.of("色情别名"),
                        "other", "", "", false)));
        expectFails("校验未通过：example 含 nude", new String[]{"校验", "nude"}, () ->
                base.add(new PromptTerm("safe_custom_four", "自建词条", List.of(), "other",
                        "", "nude, smile", false)));
        check("校验失败后 count 未变，未写入任何词条",
                svc.count() == 10 && svc.get("safe_custom_one") == null && svc.get("safe_custom_two") == null
                        && svc.get("safe_custom_three") == null && svc.get("safe_custom_four") == null, "");
        expectFails("非法 tag 格式（中文）报错", "格式不合法", () ->
                base.add(new PromptTerm("中文标签", "中文", List.of(), "other", "", "", false)));
        expectFails("分类不存在报错", "分类不存在", () ->
                base.add(new PromptTerm("safe_custom_five", "普通词条", List.of(), "no_such_category", "", "", false)));
        check("校验失败后 count 仍为 10", svc.count() == 10, "count=" + svc.count());

        // ── 5. update：改 tag、保留 createdAt/source、搜索同步、内置词 source 不变 ──
        PromptTerm oldFairy = svc.get("fairy_light");
        Thread.sleep(1100); // 让 updatedAt 至少跨一秒，验证“自动更新”
        PromptTerm renamed = svc.update("fairy_light", new PromptTerm("Fairy Glow", "仙光",
                List.of("精灵光", "仙气光"), "lighting", "柔和梦幻的仙气光效（已改）",
                "fairy_glow, portrait", false));
        check("update：tag 改名成功，旧 tag 消失",
                svc.get("fairy_light") == null && svc.get("fairy_glow") != null
                        && "fairy_glow".equals(renamed.getTag()), "");
        check("update：createdAt 保留、updatedAt 自动刷新",
                oldFairy.getCreatedAt().equals(renamed.getCreatedAt())
                        && !oldFairy.getUpdatedAt().equals(renamed.getUpdatedAt())
                        && parsesIso(renamed.getUpdatedAt()), renamed.getUpdatedAt());
        check("update：source 沿用 user", "user".equals(renamed.getSource()), renamed.getSource());
        check("update：中文/别名/说明 搜索同步",
                exactly(svc.search("仙气光", null, false), "fairy_glow")
                        && exactly(svc.search("已改", null, false), "fairy_glow")
                        && exactly(svc.search("仙光", null, false), "fairy_glow"), "");
        check("update：count 不变（仍 10）", svc.count() == 10, "");

        PromptTerm smileBefore = svc.get("smile");
        PromptTerm smileAfter = svc.update("smile", new PromptTerm("smile", "微笑",
                smileBefore.getAliases(), "expression", "嘴角上扬的开心表情（内置词已编辑）",
                smileBefore.getExample(), smileBefore.isFavorite()));
        check("update：编辑内置词 source 仍为 builtin",
                "builtin".equals(smileAfter.getSource()) && "builtin".equals(svc.get("smile").getSource()),
                smileAfter.getSource());
        check("update：内置词 createdAt 保留 / updatedAt 更新",
                smileBefore.getCreatedAt().equals(smileAfter.getCreatedAt())
                        && !smileBefore.getUpdatedAt().equals(smileAfter.getUpdatedAt()), "");
        expectFails("update：新 tag 已存在报错", "已存在", () ->
                base.update("fairy_glow", new PromptTerm("purple_hair", "紫色头发", List.of(),
                        "appearance", "", "", false)));
        check("update 失败后原词条仍在", svc.get("fairy_glow") != null, "");
        expectFails("update：旧词条不存在报错", "不存在", () ->
                base.update("does_not_exist", new PromptTerm("whatever", "随便", List.of(),
                        "other", "", "", false)));

        PromptLibraryService reloadedAfterUpdate = new PromptLibraryService(root);
        check("update：重载后改名/字段/来源持久化",
                reloadedAfterUpdate.get("fairy_light") == null
                        && reloadedAfterUpdate.get("fairy_glow") != null
                        && "仙光".equals(reloadedAfterUpdate.get("fairy_glow").getZh())
                        && "builtin".equals(reloadedAfterUpdate.get("smile").getSource()), "");

        // ── 6. delete ─────────────────────────────────────────────────────────────
        int beforeDelete = svc.count();
        boolean deleted = svc.delete("fairy_glow");
        check("delete：返回 true，get 为 null，count-1",
                deleted && svc.get("fairy_glow") == null && svc.count() == beforeDelete - 1, "");
        check("delete：再删/删不存在返回 false",
                !svc.delete("fairy_glow") && !svc.delete("never_existed") && svc.count() == beforeDelete - 1, "");
        PromptLibraryService reloadedAfterDelete = new PromptLibraryService(root);
        check("delete：重新加载后仍不存在",
                reloadedAfterDelete.get("fairy_glow") == null
                        && reloadedAfterDelete.count() == svc.count(), "");

        // ── 7. toggleFavorite ─────────────────────────────────────────────────────
        PromptTerm beforeFav = svc.get("blue_eyes");
        PromptTerm fav1 = svc.toggleFavorite("blue_eyes");
        check("toggleFavorite：收藏成功并返回新状态",
                !beforeFav.isFavorite() && fav1.isFavorite() && svc.get("blue_eyes").isFavorite(), "");
        check("toggleFavorite：updatedAt 已刷新且可解析",
                !beforeFav.getUpdatedAt().equals(fav1.getUpdatedAt()) && parsesIso(fav1.getUpdatedAt()),
                fav1.getUpdatedAt());
        check("toggleFavorite：重载后收藏仍在",
                new PromptLibraryService(root).get("blue_eyes").isFavorite(), "");
        PromptTerm fav2 = svc.toggleFavorite(" Blue_Eyes ");
        check("toggleFavorite：第二次切回未收藏且 tag 被规范化",
                !fav2.isFavorite() && !svc.get("blue_eyes").isFavorite() && "blue_eyes".equals(fav2.getTag()), "");
        expectFails("toggleFavorite：词条不存在报错", "不存在", () -> base.toggleFavorite("missing_term"));
        check("toggleFavorite 不改变 count", svc.count() == beforeDelete - 1, "count=" + svc.count());

        // ── 8. library.json 损坏 → 先尝试 .bak 恢复（不覆盖好备份）────────────────
        int countBeforeMarker = svc.count();
        svc.add(new PromptTerm("backup_marker", "备份标记", List.of("标记词"), "other",
                "用于验证备份恢复的词条", "", false));
        int countWithMarker = svc.count();
        check("准备：新增 marker 后 library 10 条 / .bak 9 条",
                countWithMarker == countBeforeMarker + 1
                        && jsonTermCount(libraryFile) == countWithMarker
                        && jsonTermCount(backupFile) == countBeforeMarker, "");

        Files.writeString(libraryFile, "{ 这并不是合法的 JSON", StandardCharsets.UTF_8);
        PromptLibraryService recoveredFromBak = new PromptLibraryService(root);
        check("library 损坏 → 从 .bak 恢复（回到 9 条，marker 不在）",
                recoveredFromBak.count() == countBeforeMarker
                        && recoveredFromBak.get("backup_marker") == null
                        && recoveredFromBak.get("purple_hair") != null,
                "count=" + recoveredFromBak.count() + " msg=" + recoveredFromBak.getLoadMessage());
        check("从 .bak 恢复的 loadMessage 为中文并提到备份",
                recoveredFromBak.getLoadMessage().contains("备份")
                        && recoveredFromBak.getLoadMessage().contains("恢复"),
                recoveredFromBak.getLoadMessage());
        check("从 .bak 恢复后 library.json 已写回为合法 JSON",
                jsonTermCount(libraryFile) == countBeforeMarker, "");
        check("修复后的 library.json 可正常再次加载",
                new PromptLibraryService(root).getLoadMessage().isEmpty(), "");

        // ── 9. library 与 .bak 都坏 → 从 seed 重建（并且 .bak 保留损坏现场）─────────
        Files.writeString(libraryFile, "坏掉的 library", StandardCharsets.UTF_8);
        Files.writeString(backupFile, "坏掉的 backup", StandardCharsets.UTF_8);
        PromptLibraryService fromSeed = new PromptLibraryService(root);
        check("library 与 .bak 均损坏 → 从 seed 重建为 9 条",
                fromSeed.count() == 9 && fromSeed.get("purple_hair") != null
                        && fromSeed.get("backup_marker") == null,
                "count=" + fromSeed.count() + " msg=" + fromSeed.getLoadMessage());
        check("从 seed 重建的 loadMessage 含「种子」「请检查」",
                fromSeed.getLoadMessage().contains("种子") && fromSeed.getLoadMessage().contains("请检查"),
                fromSeed.getLoadMessage());
        check("从 seed 重建后 library.json 是合法 9 条",
                jsonTermCount(libraryFile) == 9, "");
        check("重建后再次 new 可正常加载（不再提示恢复）",
                new PromptLibraryService(root).getLoadMessage().isEmpty(), "");

        expectFails("restoreBackup：.bak 损坏时报错", "备份", fromSeed::restoreBackup);
        check("restoreBackup 失败后内存与 library.json 未受影响",
                fromSeed.count() == 9 && fromSeed.get("purple_hair") != null
                        && jsonTermCount(libraryFile) == 9, "");

        // ── 10. restoreBackup：合法 .bak → 恢复并重载、写回持久化 ────────────────
        fromSeed.add(new PromptTerm("restore_me", "待恢复词条", List.of("恢复测试"), "other",
                "从备份恢复后应重新出现", "", false));
        boolean removeRestoreMe = fromSeed.delete("restore_me");
        PromptLibraryService restoreTarget = fromSeed;
        check("准备：删除 restore_me 后当前没有、.bak 里有",
                removeRestoreMe && fromSeed.get("restore_me") == null
                        && jsonContainsTag(backupFile, "restore_me"), "");
        restoreTarget.restoreBackup();
        check("restoreBackup：词条从 .bak 恢复并重载",
                restoreTarget.get("restore_me") != null
                        && restoreTarget.count() == 10, "count=" + restoreTarget.count());
        check("restoreBackup：getLoadMessage 提示来自备份",
                restoreTarget.getLoadMessage().contains("备份"), restoreTarget.getLoadMessage());
        check("restoreBackup：已写回 library.json（新实例可见）",
                new PromptLibraryService(root).get("restore_me") != null
                        && new PromptLibraryService(root).count() == 10, "");

        // ── 11. restoreBackup 失败路径：.bak 损坏 / 缺失 均抛中文异常且不改现状 ──
        Files.writeString(backupFile, "broken backup", StandardCharsets.UTF_8);
        expectFails("restoreBackup：备份损坏抛异常且不改当前词库", "备份", () -> restoreTarget.restoreBackup());
        check("备份损坏后 restore_me 仍在、library.json 未被破坏",
                restoreTarget.get("restore_me") != null && restoreTarget.count() == 10
                        && jsonContainsTag(libraryFile, "restore_me"), "");
        Files.deleteIfExists(backupFile);
        expectFails("restoreBackup：没有备份文件时报错", "备份", () -> restoreTarget.restoreBackup());
        check("测试结束时仍保持 10 条", restoreTarget.count() == 10, "");
    }

    // ================================================================ 断言 / 夹具

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("  [PASS] PromptLibrary: " + name);
        } else {
            failed++;
            System.out.println("  [FAIL] PromptLibrary: " + name + " | " + detail);
        }
    }

    private static void expectFails(String name, String needle, Runnable action) {
        expectFails(name, new String[]{needle}, action);
    }

    private static void expectFails(String name, String[] needles, Runnable action) {
        try {
            action.run();
            check(name, false, "没有抛出 PromptLibraryException");
        } catch (PromptLibraryException e) {
            String message = e.getMessage();
            boolean ok = message != null && !message.isBlank();
            if (ok) {
                for (String needle : needles) {
                    if (!message.contains(needle)) {
                        ok = false;
                        break;
                    }
                }
            }
            check(name, ok, "中文异常消息不匹配：" + message);
        } catch (Throwable t) {
            check(name, false, "抛出非预期异常：" + t);
        }
    }

    private static boolean exactly(List<PromptTerm> list, String... tags) {
        if (list.size() != tags.length) {
            return false;
        }
        List<String> actual = new ArrayList<>();
        for (PromptTerm term : list) {
            actual.add(term.getTag());
        }
        for (String tag : tags) {
            if (!actual.contains(tag)) {
                return false;
            }
        }
        return true;
    }

    private static boolean allCategory(List<PromptTerm> list, String categoryId) {
        for (PromptTerm term : list) {
            if (!categoryId.equals(term.getCategory())) {
                return false;
            }
        }
        return !list.isEmpty();
    }

    private static String tags(List<PromptTerm> list) {
        List<String> tags = new ArrayList<>();
        for (PromptTerm term : list) {
            tags.add(term.getTag());
        }
        return tags.toString();
    }

    private static boolean parsesIso(String text) {
        try {
            java.time.OffsetDateTime.parse(text);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static Map<String, Object> readJson(Path file) throws IOException {
        return Json.asObject(Json.parse(Files.readString(file, StandardCharsets.UTF_8)));
    }

    private static int jsonTermCount(Path file) throws IOException {
        return Json.asArray(readJson(file).get("terms")).size();
    }

    private static boolean jsonContainsTag(Path file, String tag) throws IOException {
        for (Object item : Json.asArray(readJson(file).get("terms"))) {
            if (tag.equals(Json.string(Json.asObject(item), "tag"))) {
                return true;
            }
        }
        return false;
    }

    private static void deleteQuietly(Path root) {
        if (root == null) {
            return;
        }
        try (Stream<Path> stream = Files.walk(root)) {
            stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 清理尽力而为；外层会检查目录是否还在
                }
            });
        } catch (IOException ignored) {
            // 同上
        }
    }

    /** 9 条测试用词条的纯净种子（与仓库大数据完全无关）。 */
    private static String fixtureSeedJson() {
        return """
                {
                  "schema": "animlite.promptlib.v1",
                  "meta": {
                    "version": 1,
                    "updatedAt": "2026-01-01T00:00:00+08:00",
                    "count": 9
                  },
                  "categories": [
                    {"id": "appearance", "name": "外观", "order": 1},
                    {"id": "clothing", "name": "服装", "order": 2},
                    {"id": "action", "name": "动作", "order": 3},
                    {"id": "expression", "name": "表情", "order": 4},
                    {"id": "composition", "name": "构图", "order": 5},
                    {"id": "lighting", "name": "光影", "order": 6},
                    {"id": "scene", "name": "场景", "order": 7},
                    {"id": "style", "name": "风格", "order": 8},
                    {"id": "prop", "name": "道具", "order": 9},
                    {"id": "other", "name": "其他", "order": 99}
                  ],
                  "terms": [
                    {
                      "tag": "purple_hair", "zh": "紫色头发", "aliases": ["紫发", "紫毛"],
                      "category": "appearance", "description": "头发的颜色是紫色",
                      "example": "purple_hair, long_hair, purple_eyes", "source": "builtin",
                      "favorite": false, "createdAt": "2026-01-01T00:00:00+08:00",
                      "updatedAt": "2026-01-01T00:00:00+08:00"
                    },
                    {
                      "tag": "long_hair", "zh": "长发", "aliases": ["长发飘飘"],
                      "category": "appearance", "description": "头发留得很长，垂过肩膀",
                      "example": "long_hair, purple_hair", "source": "builtin",
                      "favorite": false, "createdAt": "2026-01-01T00:00:00+08:00",
                      "updatedAt": "2026-01-01T00:00:00+08:00"
                    },
                    {
                      "tag": "blue_eyes", "zh": "蓝瞳", "aliases": ["蓝色眼睛", "蓝眼"],
                      "category": "appearance", "description": "眼睛的虹膜是蓝色",
                      "example": "blue_eyes, smile", "source": "builtin",
                      "favorite": false, "createdAt": "2026-01-01T00:00:00+08:00",
                      "updatedAt": "2026-01-01T00:00:00+08:00"
                    },
                    {
                      "tag": "braid", "zh": "辫子", "aliases": ["麻花辫"],
                      "category": "appearance", "description": "把头发编成辫子",
                      "example": "braid, long_hair", "source": "builtin",
                      "favorite": false, "createdAt": "2026-01-01T00:00:00+08:00",
                      "updatedAt": "2026-01-01T00:00:00+08:00"
                    },
                    {
                      "tag": "smile", "zh": "微笑", "aliases": ["笑脸", "浅浅一笑"],
                      "category": "expression", "description": "嘴角轻轻上扬的开心表情",
                      "example": "smile, looking_at_viewer", "source": "builtin",
                      "favorite": true, "createdAt": "2026-01-01T00:00:00+08:00",
                      "updatedAt": "2026-01-01T00:00:00+08:00"
                    },
                    {
                      "tag": "white_dress", "zh": "白色连衣裙", "aliases": ["白裙", "白色裙子"],
                      "category": "clothing", "description": "一条及膝的白色连衣裙",
                      "example": "white_dress, standing", "source": "builtin",
                      "favorite": false, "createdAt": "2026-01-01T00:00:00+08:00",
                      "updatedAt": "2026-01-01T00:00:00+08:00"
                    },
                    {
                      "tag": "portrait", "zh": "胸像", "aliases": ["肖像", "胸像构图"],
                      "category": "composition", "description": "从面部到肩膀的景别",
                      "example": "portrait, purple_hair", "source": "builtin",
                      "favorite": false, "createdAt": "2026-01-01T00:00:00+08:00",
                      "updatedAt": "2026-01-01T00:00:00+08:00"
                    },
                    {
                      "tag": "sunset", "zh": "日落", "aliases": ["夕阳", "落日"],
                      "category": "scene", "description": "太阳落山时的橙红色天空",
                      "example": "sunset, silhouette, sky", "source": "builtin",
                      "favorite": true, "createdAt": "2026-01-01T00:00:00+08:00",
                      "updatedAt": "2026-01-01T00:00:00+08:00"
                    },
                    {
                      "tag": "standing", "zh": "站立", "aliases": ["站姿"],
                      "category": "action", "description": "双脚着地、身体直立",
                      "example": "standing, full_body", "source": "builtin",
                      "favorite": false, "createdAt": "2026-01-01T00:00:00+08:00",
                      "updatedAt": "2026-01-01T00:00:00+08:00"
                    }
                  ]
                }
                """;
    }
}
