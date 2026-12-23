package animlite.service;

/** SafetyGuard 的单元测试（不联网、不读写文件）。 */
public final class SafetyGuardSelfTest {

    private SafetyGuardSelfTest() {
    }

    private static int failed;
    private static int passed;

    public static int runTests() {
        failed = 0;
        passed = 0;

        // 应当通过
        expectSafe("通过：Anima 角色词", "1girl, solo, purple_hair, long_hair, white_dress, warm_lighting");
        expectSafe("通过：带连字符与复数", "1girl, solo, flowing_hair, soft_lighting, gentle_smile");
        expectSafe("通过：braid 不被 bra 误伤", "braid, brown_hair, freckles");
        expectSafe("通过：brass 不被 bra 误伤", "brass, brass_buttons");
        expectSafe("通过：中文正常描述", "紫色长发，白色连衣裙，微笑，暖光，看向观众");
        expectSafe("通过：露出微笑不触发", "露出微笑，站在窗边");
        expectSafe("通过：空值", "");
        expectSafe("通过：null", null);
        // 普通描述应通过
        expectSafe("通过：泳装", "1girl, swimsuit, beach, smile");
        expectSafe("通过：比基尼", "bikini, sunglasses, summer");
        expectSafe("通过：透明材质", "see-through_dress, sunlight, gentle_smile");
        expectSafe("通过：服饰与身体描述", "1girl, black_stockings, lingerie, big_breasts, pale_skin");
        expectSafe("通过：NL 里的 transparent", "transparent umbrella, rain, street");
        expectSafe("通过：中文内衣", "穿着内衣，站在窗边");

        // 词表命中应被拒绝
        expectBlocked("拦截：nude", "1girl, nude", "nude");
        expectBlocked("拦截：大小写", "Nude, 1girl", "nude");
        expectBlocked("拦截：snake_case", "1girl, nipples", "nipples");
        expectBlocked("拦截：性行为词", "1girl, fellatio", "fellatio");
        expectBlocked("拦截：中文裸体", "裸体", "裸体");
        expectBlocked("拦截：中文性行为", "口交", "口交");
        expectBlocked("拦截：中文逗号也不影响", "白色连衣裙，色情", "色情");
        expectBlocked("拦截：explicit", "explicit, 1girl", "explicit");
        expectBlocked("拦截：nsfw 标签", "1girl, nsfw", "nsfw");

        // checkAll 合并
        SafetyGuard.Result all = SafetyGuard.checkAll("1girl, solo, smile", "nsfw");
        check("checkAll 合并文本被拦", all.isBlocked() && all.getHits().contains("nsfw"), all.toString());
        SafetyGuard.Result allSafe = SafetyGuard.checkAll("1girl, smile", "warm_lighting");
        check("checkAll 全部通过", allSafe.isSafe(), allSafe.toString());

        // Result 基本属性
        SafetyGuard.Result r = SafetyGuard.check("1girl, nude, nude");
        check("命中词去重", r.getHits().size() == 1 && "nude".equals(r.getHits().get(0)), r.getHits().toString());
        check("命中结果有中文原因", r.getMessage().contains("不可用") && r.getMessage().contains("nude"), r.getMessage());
        check("isSafe 便捷方法", !SafetyGuard.isSafe("nude") && SafetyGuard.isSafe("smile"), "");

        System.out.println("  [SafetyGuard] " + passed + " passed, " + failed + " failed");
        return failed;
    }

    private static void expectSafe(String name, String text) {
        SafetyGuard.Result result = SafetyGuard.check(text);
        check(name, result.isSafe(), result.getMessage());
    }

    private static void expectBlocked(String name, String text, String expectedHit) {
        SafetyGuard.Result result = SafetyGuard.check(text);
        boolean ok = result.isBlocked();
        if (ok && expectedHit != null) {
            ok = result.getHits().contains(expectedHit);
        }
        check(name, ok, "safe=" + result.isSafe() + " hits=" + result.getHits());
    }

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
