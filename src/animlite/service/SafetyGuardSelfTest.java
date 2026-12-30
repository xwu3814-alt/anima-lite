package animlite.service;

/**
 * ═══ 模块 4 · 提示词编排与安全 ═══
 *
 * 【一句话】SafetyGuard 的离线单元测试：用一组应当通过/应当拦截的样例验证词表与返回结构。
 * 【主流程位置】被模块12 TestAll#main（经 TestAll#run）调用本类的 runTests()；不联网、不读写文件，纯内存断言。
 * 【课程知识点】静态断言辅助方法、测试分组、边界用例（null/空串/大小写/复数/逃逸词）、
 *              passed/failed 计数。
 * 【建议读法】runTests()（顺序看四组断言）→ expectSafe / expectBlocked（断言助手）→ check（计数）。
 */
public final class SafetyGuardSelfTest {

    private SafetyGuardSelfTest() {
        // 私有构造：纯静态测试工具类
    }

    private static int failed; // 失败计数（每次 runTests 开头清零）
    private static int passed; // 成功计数

    /**
     * 跑全部 SafetyGuard 断言，返回失败个数（TestAll 据此汇总）。
     * 测试分四组：① 应当通过（正常词不应误伤）② 应当拦截（黑名单词命中）
     * ③ checkAll 多段合并 ④ Result 对象的基本属性。
     */
    public static int runTests() {
        failed = 0;
        passed = 0;

        // ── 第 1 组：应当通过（正常描述不能被误伤）──
        expectSafe("通过：Anima 角色词", "1girl, solo, purple_hair, long_hair, white_dress, warm_lighting");
        expectSafe("通过：带连字符与复数", "1girl, solo, flowing_hair, soft_lighting, gentle_smile");
        expectSafe("通过：braid 不被 bra 误伤", "braid, brown_hair, freckles");
        expectSafe("通过：brass 不被 bra 误伤", "brass, brass_buttons");
        expectSafe("通过：中文正常描述", "紫色长发，白色连衣裙，微笑，暖光，看向观众");
        expectSafe("通过：露出微笑不触发", "露出微笑，站在窗边");
        expectSafe("通过：空值", "");
        expectSafe("通过：null", null);
        // 普通描述应通过（这些词虽偏边界，但不在拦截表内，必须放行）
        expectSafe("通过：泳装", "1girl, swimsuit, beach, smile");
        expectSafe("通过：比基尼", "bikini, sunglasses, summer");
        expectSafe("通过：透明材质", "see-through_dress, sunlight, gentle_smile");
        expectSafe("通过：服饰与身体描述", "1girl, black_stockings, lingerie, big_breasts, pale_skin");
        expectSafe("通过：NL 里的 transparent", "transparent umbrella, rain, street");
        expectSafe("通过：中文内衣", "穿着内衣，站在窗边");

        // ── 第 2 组：词表命中应被拒绝（带 期望命中词）──
        expectBlocked("拦截：nude", "1girl, nude", "nude");
        expectBlocked("拦截：大小写", "Nude, 1girl", "nude");
        expectBlocked("拦截：snake_case", "1girl, nipples", "nipples");
        expectBlocked("拦截：性行为词", "1girl, fellatio", "fellatio");
        expectBlocked("拦截：中文裸体", "裸体", "裸体");
        expectBlocked("拦截：中文性行为", "口交", "口交");
        expectBlocked("拦截：中文逗号也不影响", "白色连衣裙，色情", "色情");
        expectBlocked("拦截：explicit", "explicit, 1girl", "explicit");
        expectBlocked("拦截：nsfw 标签", "1girl, nsfw", "nsfw");

        // ── 第 3 组：checkAll 合并多段，任一段命中即整体拦截 ──
        SafetyGuard.Result all = SafetyGuard.checkAll("1girl, solo, smile", "nsfw");
        check("checkAll 合并文本被拦", all.isBlocked() && all.getHits().contains("nsfw"), all.toString());
        SafetyGuard.Result allSafe = SafetyGuard.checkAll("1girl, smile", "warm_lighting");
        check("checkAll 全部通过", allSafe.isSafe(), allSafe.toString());

        // ── 第 4 组：Result 对象的基本属性 ──
        SafetyGuard.Result r = SafetyGuard.check("1girl, nude, nude");
        check("命中词去重", r.getHits().size() == 1 && "nude".equals(r.getHits().get(0)), r.getHits().toString());
        check("命中结果有中文原因", r.getMessage().contains("不可用") && r.getMessage().contains("nude"), r.getMessage());
        check("isSafe 便捷方法", !SafetyGuard.isSafe("nude") && SafetyGuard.isSafe("smile"), "");

        System.out.println("  [SafetyGuard] " + passed + " passed, " + failed + " failed");
        return failed; // 返回失败数：0 表示全过
    }

    /** 断言「应当安全」：结果必须 isSafe，否则记一次失败并打印详情。 */
    private static void expectSafe(String name, String text) {
        SafetyGuard.Result result = SafetyGuard.check(text);
        check(name, result.isSafe(), result.getMessage());
    }

    /** 断言「应当被拦」：必须 isBlocked；若给了期望命中词，还必须命中它。 */
    private static void expectBlocked(String name, String text, String expectedHit) {
        SafetyGuard.Result result = SafetyGuard.check(text);
        boolean ok = result.isBlocked();
        if (ok && expectedHit != null) {
            ok = result.getHits().contains(expectedHit);
        }
        check(name, ok, "safe=" + result.isSafe() + " hits=" + result.getHits());
    }

    /** 通用断言收尾：通过就 passed++ 打 [PASS]，否则 failed++ 打 [FAIL] 带详情。 */
    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("  [PASS] SafetyGuard: " + name);
        } else {
            failed++;
            System.out.println("  [FAIL] SafetyGuard: " + name + " | " + detail);
        }
    }
}