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
 * ═══ 模块 9 · 词库与润色 ═══
 *
 * 【一句话】PromptLibraryService 的离线自测：在系统临时目录里用 9 条小夹具跑完
 *           「加载→搜索→增删改→收藏→损坏恢复→备份还原」全链路，逐条打印 PASS/FAIL。
 * 【主流程位置】不在出图主流程上；由 TestAll（全模块自检汇总）调 runTests()，
 *              也可单独 java 运行本类 main。被测对象是本模块的 PromptLibraryService。
 * 【课程知识点】单元测试组织（夹具/断言/异常断言）、文本块 """ 写 JSON 夹具、
 *              临时目录隔离（不碰真实数据）、Files.walk 逆序递归清理、非零退出码。
 * 【建议读法】runTests()（搭台/拆台）→ run()（11 个测试组从上往下，每组段首有说明）
 *              → check()/expectFails()（两种断言）→ fixtureSeedJson()（9 条夹具数据）。
 *
 * <p>全部使用系统临时目录里的 9 条小夹具（seed.json → library.json），
 * 不依赖仓库 data/prompt_library 的大种子，不联网，验证完清理临时目录。
 * 运行：java -Dfile.encoding=UTF-8 -cp &lt;编译输出&gt; animlite.service.PromptLibrarySelfTest</p>
 */
public final class PromptLibrarySelfTest {

    // ── 计数器：check/expectFails 每断言一次就累加，runTests 结束时汇总打印 ──
    private static int passed;
    private static int failed;

    private PromptLibrarySelfTest() {
        // 私有构造：纯静态测试类，不允许实例化（与 Main 同款工具类惯例）。
    }

    /** 单独运行入口：跑一遍测试，有失败就以退出码 1 结束（方便脚本判定）。 */
    public static void main(String[] args) {
        int failures = runTests();
        if (failures > 0) {
            System.exit(1);
        }
    }

    /**
     * 每个模块统一的测试入口：打印 [PASS]/[FAIL]，返回失败数。
     * 调用方：本类 main、TestAll 汇总。职责是「搭台拆台」：
     * 建临时目录 → run() 跑全部用例 → finally 里删目录并核对删干净了。
     */
    public static int runTests() {
        passed = 0;
        failed = 0;
        Path root = null;
        try {
            // 每次测试用全新临时目录：与仓库真实数据完全隔离，可反复跑
            root = Files.createTempDirectory("animlite-promptlib-test-");
            run(root);
        } catch (Throwable t) {
            // 用例之外的意外崩溃（如建目录失败）也算一次 FAIL，不让异常吞掉汇总
            failed++;
            System.out.println("  [FAIL] PromptLibrary: 自测异常终止 | " + t);
            t.printStackTrace(System.out);
        } finally {
            deleteQuietly(root); // 尽力清理
            if (root != null && Files.exists(root)) {
                // 清理失败本身也是缺陷（会留垃圾目录），单独记一笔 FAIL
                failed++;
                System.out.println("  [FAIL] PromptLibrary: 临时目录清理失败 | " + root);
            }
        }
        System.out.println("  [PromptLibrary] " + passed + " passed, " + failed + " failed");
        return failed;
    }

    /**
     * 全部用例的主体：先铺夹具（只写 seed.json，library.json 留给被测类自己生成），
     * 然后按 11 个测试组顺序执行。组与组有状态依赖（词条数一路变化），必须按序跑。
     */
    private static void run(Path root) throws Exception {
        // ── 夹具铺设：临时目录里只放 seed.json，模拟「首次拿到项目」的状态 ──
        final Path dataDir = root.resolve("data").resolve("prompt_library");
        final Path seedFile = dataDir.resolve("seed.json");
        final Path libraryFile = dataDir.resolve("library.json");
        final Path backupFile = dataDir.resolve("library.json.bak");
        final Path tmpFile = dataDir.resolve("library.json.tmp");
        Files.createDirectories(dataDir);
        Files.writeString(seedFile, fixtureSeedJson(), StandardCharsets.UTF_8);

        // ── 1. 首次启动：library.json 不存在 → 从 seed 初始化 ─────────────────────
        // 验证恢复链的第③级兜底：构造器自动生成工作副本、loadMessage 提示来自种子、
        // get() 的大小写/空格规范化、分类表排序与中文名。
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
        check("braid 不被 bra 子串误伤（seed 里仍在）", svc.get("braid") != null, ""); // get 是精确主键查，不是子串搜

        List<PromptCategory> cats = svc.categories();
        check("分类：10 个且按 order 排序",
                cats.size() == 10
                        && "appearance".equals(cats.get(0).getId())      // order=1 排最前
                        && "other".equals(cats.get(9).getId()),          // order=99 排最后
                "size=" + cats.size());
        check("分类：中文名与 id 对应", "外观".equals(cats.get(0).getName())
                && "其他".equals(cats.get(9).getName()), cats.get(0).getName());
        check("all() 返回全部 9 条快照", svc.all().size() == 9 && svc.all().get(0).getTag() != null, "");

        // ── 2. 搜索：中文名 / 别名 / tag / description / 分类 / 收藏 ─────────────
        // 逐个验证 matches 的四条匹配通道 + 三个过滤条件的组合；
        // 每条都用 exactly() 断言「恰好命中这些 tag」，防止多命中/漏命中。
        check("搜索中文名「紫色」", exactly(svc.search("紫色", null, false), "purple_hair"),
                tags(svc.search("紫色", null, false)));
        check("搜索别名「紫毛」", exactly(svc.search("紫毛", null, false), "purple_hair"),
                tags(svc.search("紫毛", null, false)));
        check("搜索 tag 忽略大小写「PURPLE_HAIR」", exactly(svc.search("PURPLE_HAIR", null, false), "purple_hair"),
                tags(svc.search("PURPLE_HAIR", null, false)));
        check("搜索 description 独有词「及膝」", exactly(svc.search("及膝", null, false), "white_dress"),
                tags(svc.search("及膝", null, false))); // 「及膝」只出现在描述里，验证描述通道
        check("搜索中文名「长发」命中 long_hair", exactly(svc.search("长发", null, false), "long_hair"),
                tags(svc.search("长发", null, false)));
        check("keyword 为空 = 全部", svc.search("", null, false).size() == 9
                && svc.search("   ", null, false).size() == 9, ""); // 纯空白也当空关键词
        check("分类筛选 appearance = 4 条",
                svc.search("", "appearance", false).size() == 4
                        && allCategory(svc.search("", "appearance", false), "appearance"), "");
        check("未知分类筛选返回空", svc.search("", "no_such_category", false).isEmpty(), "");
        check("只看收藏 = smile + sunset",
                svc.search("", null, true).size() == 2
                        && exactly(svc.search("笑脸", null, true), "smile")
                        && exactly(svc.search("夕阳", null, true), "sunset"),
                tags(svc.search("", null, true))); // 夹具里只有这两条 favorite=true
        check("分类 + 只看收藏：expression 只有 smile",
                exactly(svc.search("", "expression", true), "smile"), ""); // 两个过滤条件叠加
        check("搜索不扩展到 example 字段",
                svc.search("looking_at_viewer", null, false).isEmpty(), ""); // 该词只在 smile 的 example 里，不该命中

        // ── 3. add：规范化、自动填源/时间、持久化、备份 ──────────────────────────
        // 新增一条带脏 tag（空格+大写）的词，验证入库规范化、自动字段、
        // .bak 留底旧版、tmp 无残留，以及「新实例重载后仍在」的真持久化。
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
        check("add：保存后没有遗留 library.json.tmp", !Files.exists(tmpFile), ""); // 原子写的收尾清理
        check("add：.bak 是修改前快照（9 条），library 是修改后（10 条）",
                jsonTermCount(backupFile) == countBeforeAdd && jsonTermCount(libraryFile) == countBeforeAdd + 1,
                "bak=" + jsonTermCount(backupFile) + " lib=" + jsonTermCount(libraryFile)); // 直接读磁盘 JSON 核对，不信内存

        // 重新 new 一个服务实例 = 模拟程序重启，验证数据真的落了盘
        PromptLibraryService reloaded = new PromptLibraryService(root);
        check("add：新实例仍存在且 count=10",
                reloaded.count() == 10 && reloaded.get("fairy_light") != null, "count=" + reloaded.count());
        check("正常加载的新实例 loadMessage 为空", reloaded.getLoadMessage().isEmpty(), reloaded.getLoadMessage());
        check("add：重载后字段保持", "仙女光".equals(reloaded.get("fairy_light").getZh())
                && reloaded.get("fairy_light").getAliases().contains("仙光"), "");

        // ── 4. 校验失败：重复 tag / 字段不合法 / 非法 tag / 不存在分类 ──────────
        // 全部走 expectFails：不仅要抛 PromptLibraryException，中文消息还得含指定关键词；
        // 每次失败后都核对 count 没变——失败绝不能污染词库。
        final PromptLibraryService base = svc; // lambda 里只能引用 effectively final 变量
        expectFails("重复 tag 报错", "已存在", () ->
                base.add(new PromptTerm("purple_hair", "重复", List.of(), "appearance", "", "", false)));
        expectFails("规范化后重复仍报错", "已存在", () ->
                base.add(new PromptTerm(" Purple Hair ", "重复", List.of(), "appearance", "", "", false))); // 规范化后撞主键
        check("重复失败后 count 仍为 10", svc.count() == 10, "");

        // SafetyGuard 黑名单在四个字段上各试一次：tag / 中文名 / 别名 / 示例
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
                base.add(new PromptTerm("中文标签", "中文", List.of(), "other", "", "", false))); // tag 只许小写英文
        expectFails("分类不存在报错", "分类不存在", () ->
                base.add(new PromptTerm("safe_custom_five", "普通词条", List.of(), "no_such_category", "", "", false)));
        check("校验失败后 count 仍为 10", svc.count() == 10, "count=" + svc.count());

        // ── 5. update：改 tag、保留 createdAt/source、搜索同步、内置词 source 不变 ──
        // 主键改名（fairy_light → fairy_glow）是最复杂的更新路径：
        // 旧 key 消失、新 key 生效、创建时间保留、更新时间刷新、索引同步可搜。
        PromptTerm oldFairy = svc.get("fairy_light");
        Thread.sleep(1100); // 让 updatedAt 至少跨一秒，验证“自动更新”（时间截断到秒，同秒内看不出变化）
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
                        && exactly(svc.search("仙光", null, false), "fairy_glow"), ""); // 改完立刻能按新字段搜到
        check("update：count 不变（仍 10）", svc.count() == 10, "");

        // 编辑内置词（smile 是 builtin）：来源不许被洗成 user，时间规则同上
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
                        "appearance", "", "", false))); // 改名不能撞别人的主键
        check("update 失败后原词条仍在", svc.get("fairy_glow") != null, "");
        expectFails("update：旧词条不存在报错", "不存在", () ->
                base.update("does_not_exist", new PromptTerm("whatever", "随便", List.of(),
                        "other", "", "", false)));

        // 再次模拟重启：改名/字段/来源都要在磁盘上成立
        PromptLibraryService reloadedAfterUpdate = new PromptLibraryService(root);
        check("update：重载后改名/字段/来源持久化",
                reloadedAfterUpdate.get("fairy_light") == null
                        && reloadedAfterUpdate.get("fairy_glow") != null
                        && "仙光".equals(reloadedAfterUpdate.get("fairy_glow").getZh())
                        && "builtin".equals(reloadedAfterUpdate.get("smile").getSource()), "");

        // ── 6. delete ─────────────────────────────────────────────────────────────
        // 删除的存在性语义：删存在返回 true；重复删/删不存在返回 false 且不写盘。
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
        // 收藏开关：切一次收藏、updatedAt 刷新、重载仍在、再切回来、tag 规范化、
        // 不存在报错、全程不改词条数。
        PromptTerm beforeFav = svc.get("blue_eyes");
        PromptTerm fav1 = svc.toggleFavorite("blue_eyes");
        check("toggleFavorite：收藏成功并返回新状态",
                !beforeFav.isFavorite() && fav1.isFavorite() && svc.get("blue_eyes").isFavorite(), "");
        check("toggleFavorite：updatedAt 已刷新且可解析",
                !beforeFav.getUpdatedAt().equals(fav1.getUpdatedAt()) && parsesIso(fav1.getUpdatedAt()),
                fav1.getUpdatedAt());
        check("toggleFavorite：重载后收藏仍在",
                new PromptLibraryService(root).get("blue_eyes").isFavorite(), "");
        PromptTerm fav2 = svc.toggleFavorite(" Blue_Eyes "); // 故意带空格大写，验证规范化
        check("toggleFavorite：第二次切回未收藏且 tag 被规范化",
                !fav2.isFavorite() && !svc.get("blue_eyes").isFavorite() && "blue_eyes".equals(fav2.getTag()), "");
        expectFails("toggleFavorite：词条不存在报错", "不存在", () -> base.toggleFavorite("missing_term"));
        check("toggleFavorite 不改变 count", svc.count() == beforeDelete - 1, "count=" + svc.count());

        // ── 8. library.json 损坏 → 先尝试 .bak 恢复（不覆盖好备份）────────────────
        // 恢复链第②级：先加一条 marker 让 library(10) 与 .bak(9) 内容错开，
        // 再人为写坏 library.json，重启后应回到 .bak 的 9 条（marker 消失）。
        int countBeforeMarker = svc.count();
        svc.add(new PromptTerm("backup_marker", "备份标记", List.of("标记词"), "other",
                "用于验证备份恢复的词条", "", false));
        int countWithMarker = svc.count();
        check("准备：新增 marker 后 library 10 条 / .bak 9 条",
                countWithMarker == countBeforeMarker + 1
                        && jsonTermCount(libraryFile) == countWithMarker
                        && jsonTermCount(backupFile) == countBeforeMarker, "");

        Files.writeString(libraryFile, "{ 这并不是合法的 JSON", StandardCharsets.UTF_8); // 人为制造损坏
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
                jsonTermCount(libraryFile) == countBeforeMarker, ""); // 恢复不只是内存，还修复了磁盘
        check("修复后的 library.json 可正常再次加载",
                new PromptLibraryService(root).getLoadMessage().isEmpty(), ""); // 下次启动不再报恢复

        // ── 9. library 与 .bak 都坏 → 从 seed 重建（并且 .bak 保留损坏现场）─────────
        // 恢复链第③级兜底：两份都写坏，重启后从种子重建 9 条；
        // 顺带验证 restoreBackup 在备份损坏时报错且不动现状。
        Files.writeString(libraryFile, "坏掉的 library", StandardCharsets.UTF_8);
        Files.writeString(backupFile, "坏掉的 backup", StandardCharsets.UTF_8);
        PromptLibraryService fromSeed = new PromptLibraryService(root);
        check("library 与 .bak 均损坏 → 从 seed 重建为 9 条",
                fromSeed.count() == 9 && fromSeed.get("purple_hair") != null
                        && fromSeed.get("backup_marker") == null,
                "count=" + fromSeed.count() + " msg=" + fromSeed.getLoadMessage());
        check("从 seed 重建的 loadMessage 含「种子」「请检查」",
                fromSeed.getLoadMessage().contains("种子") && fromSeed.getLoadMessage().contains("请检查"),
                fromSeed.getLoadMessage()); // 重建意味着用户数据丢失，提示必须醒目
        check("从 seed 重建后 library.json 是合法 9 条",
                jsonTermCount(libraryFile) == 9, "");
        check("重建后再次 new 可正常加载（不再提示恢复）",
                new PromptLibraryService(root).getLoadMessage().isEmpty(), "");

        expectFails("restoreBackup：.bak 损坏时报错", "备份", fromSeed::restoreBackup); // 此刻 .bak 还是坏文本
        check("restoreBackup 失败后内存与 library.json 未受影响",
                fromSeed.count() == 9 && fromSeed.get("purple_hair") != null
                        && jsonTermCount(libraryFile) == 9, "");

        // ── 10. restoreBackup：合法 .bak → 恢复并重载、写回持久化 ────────────────
        // 手动恢复的正路：加 restore_me 再删掉（这一加一删让 .bak 里留下含 restore_me 的版本），
        // 然后 restoreBackup 应把它找回来，且写回磁盘让新实例也能看到。
        fromSeed.add(new PromptTerm("restore_me", "待恢复词条", List.of("恢复测试"), "other",
                "从备份恢复后应重新出现", "", false));
        boolean removeRestoreMe = fromSeed.delete("restore_me"); // 删除时的 .bak = 含 restore_me 的上一版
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
        // 恢复的防御性：坏备份/没备份都必须报错退出，当前词库一个字都不能动。
        Files.writeString(backupFile, "broken backup", StandardCharsets.UTF_8);
        expectFails("restoreBackup：备份损坏抛异常且不改当前词库", "备份", () -> restoreTarget.restoreBackup());
        check("备份损坏后 restore_me 仍在、library.json 未被破坏",
                restoreTarget.get("restore_me") != null && restoreTarget.count() == 10
                        && jsonContainsTag(libraryFile, "restore_me"), "");
        Files.deleteIfExists(backupFile); // 干脆删掉备份文件
        expectFails("restoreBackup：没有备份文件时报错", "备份", () -> restoreTarget.restoreBackup());
        check("测试结束时仍保持 10 条", restoreTarget.count() == 10, "");
    }

    // ================================================================ 断言 / 夹具

    /** 布尔断言：ok 记 PASS，否则记 FAIL 并附 detail（实际值），方便定位。 */
    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("  [PASS] PromptLibrary: " + name);
        } else {
            failed++;
            System.out.println("  [FAIL] PromptLibrary: " + name + " | " + detail);
        }
    }

    /** 异常断言的单关键词便捷重载：转调数组版。 */
    private static void expectFails(String name, String needle, Runnable action) {
        expectFails(name, new String[]{needle}, action);
    }

    /**
     * 异常断言：action 必须抛 PromptLibraryException，且中文消息包含全部 needles。
     * 三种失败形态分别报告：没抛异常 / 消息不含关键词 / 抛了别的异常类型。
     */
    private static void expectFails(String name, String[] needles, Runnable action) {
        try {
            action.run();
            check(name, false, "没有抛出 PromptLibraryException"); // 顺利跑完反而是错
        } catch (PromptLibraryException e) {
            String message = e.getMessage();
            boolean ok = message != null && !message.isBlank(); // 消息必须是能给人看的中文
            if (ok) {
                for (String needle : needles) {
                    if (!message.contains(needle)) {
                        ok = false; // 任一关键词缺席即不匹配
                        break;
                    }
                }
            }
            check(name, ok, "中文异常消息不匹配：" + message);
        } catch (Throwable t) {
            check(name, false, "抛出非预期异常：" + t); // NPE 之类不算「按设计报错」
        }
    }

    /** 搜索结果断言：数量相等且期望的 tag 全在（配合唯一性即「恰好命中」）。 */
    private static boolean exactly(List<PromptTerm> list, String... tags) {
        if (list.size() != tags.length) {
            return false; // 先卡数量：多命中/漏命中都在这挡住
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

    /** 列表非空且每条都属于指定分类（分类筛选用）。 */
    private static boolean allCategory(List<PromptTerm> list, String categoryId) {
        for (PromptTerm term : list) {
            if (!categoryId.equals(term.getCategory())) {
                return false;
            }
        }
        return !list.isEmpty(); // 空列表不算「筛出了该分类」
    }

    /** 把结果列表拼成 tag 字符串，作为 FAIL 时的 detail 展示。 */
    private static String tags(List<PromptTerm> list) {
        List<String> tags = new ArrayList<>();
        for (PromptTerm term : list) {
            tags.add(term.getTag());
        }
        return tags.toString();
    }

    /** 是否是可解析的 ISO 带时区时间（验证 createdAt/updatedAt 格式）。 */
    private static boolean parsesIso(String text) {
        try {
            java.time.OffsetDateTime.parse(text);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    // ── 一组直读磁盘 JSON 的小工具：绕开被测类的内存，核对文件真实内容 ──

    /** 读文件并解析成 JSON 对象。 */
    private static Map<String, Object> readJson(Path file) throws IOException {
        return Json.asObject(Json.parse(Files.readString(file, StandardCharsets.UTF_8)));
    }

    /** 数文件里 terms 数组的长度（核对 .bak 与 library 的新旧版本差异）。 */
    private static int jsonTermCount(Path file) throws IOException {
        return Json.asArray(readJson(file).get("terms")).size();
    }

    /** 文件的 terms 里是否含指定 tag（验证某词条在/不在某份文件里）。 */
    private static boolean jsonContainsTag(Path file, String tag) throws IOException {
        for (Object item : Json.asArray(readJson(file).get("terms"))) {
            if (tag.equals(Json.string(Json.asObject(item), "tag"))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 尽力递归删除临时目录：Files.walk 默认父在前，必须 reverseOrder 让孩子先删，
     * 否则删非空目录会失败。单个删不掉不抛（外层 runTests 会核对目录是否还在）。
     */
    private static void deleteQuietly(Path root) {
        if (root == null) {
            return;
        }
        try (Stream<Path> stream = Files.walk(root)) {
            stream.sorted(Comparator.reverseOrder()).forEach(path -> { // 深路径排前面 = 先删文件再删目录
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

    /**
     * 9 条测试用词条的纯净种子（与仓库大数据完全无关）。
     * 文本块直接内嵌 JSON：10 个分类（order 1..9 + 99）、9 条词覆盖 6 个分类，
     * 其中 smile/sunset 预置收藏、white_dress 描述埋「及膝」、smile 示例埋
     * looking_at_viewer——都是上面搜索用例的靶子。
     */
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