package animlite;

import animlite.service.LocalModelCatalogSelfTest;
import animlite.service.LocalCharacterSelfTest;
import animlite.service.PromptLibrarySelfTest;
import animlite.service.PromptPolishSelfTest;
import animlite.service.SafetyGuardSelfTest;
import animlite.workflow.WorkflowSelfTest;

import java.util.function.IntSupplier; // JDK 内置函数式接口：无参、返回 int——正好匹配各模块 runTests() 的签名

/**
 * ═══ 模块 12 · 测试总入口 ═══
 *
 * 【一句话】全模块离线自测的汇总入口：依次调用 6 个模块 SelfTest 的 runTests()，把各自返回的
 *           失败数相加；全 0 打印 ALL TESTS PASSED 并以退出码 0 结束，否则打印失败总数并 exit(1)。
 * 【主流程位置】上游：test.bat 编译后执行本类（java -cp build animlite.TestAll），用进程退出码
 *              判断成败，报告重定向到 out/test-report.txt；
 *              下游：SafetyGuard / PromptPolish / LocalModelCatalog / Workflow / PromptLibrary /
 *              LocalCharacter 六个 SelfTest 的 runTests()（共 279 项用例，全部离线）。
 * 【课程知识点】方法引用（ClassName::runTests 转成 IntSupplier）、函数式接口、异常兜底
 *              （catch Throwable 防止单模块崩溃拖垮整场测试）、System.exit 退出码约定。
 * 【建议读法】main()（六次 run 调用 + 汇总判定，从上往下）→ run()（统一包装：正常返回失败数，
 *              崩溃记 1 次失败），再顺着方法引用跳进各模块 SelfTest 看具体断言。
 *
 * <p>模块小引：课程机房没有 JUnit / 第三方依赖，所以每个模块自己写一个
 * {@code public static int runTests()}：打印自己的 [PASS]/[FAIL]，返回失败数。
 * 本类只做「汇总」这一件事：不写任何断言，只负责按顺序调它们、累加失败数、决定退出码。
 * 新增模块测试时，只需在这里加一行 run(...) 注册即可。</p>
 *
 * <p>全模块自测入口（test.bat 调用）。
 * 不需要 JUnit / 第三方依赖，适合课程机房环境。
 * 用法：java -Dfile.encoding=UTF-8 -cp build animlite.TestAll</p>
 */
public final class TestAll {

    private TestAll() {
        // 私有构造：本类只有静态方法，不允许被 new（工具类惯例，同 Main）。
    }

    /**
     * 测试总入口：打印横幅 → 依次跑 6 个模块的 runTests() 并累加失败数 → 按总数判 PASS/FAIL。
     * 调用方：test.bat（编译成功后执行）；也可手动 java -cp build animlite.TestAll。
     * 失败行为：任一模块有失败（含崩溃被 run() 记为 1）就打印失败总数并 System.exit(1)，
     * test.bat 据此报 [FAIL]；全过则正常返回，JVM 以退出码 0 结束。
     *
     * @param args 命令行参数（本入口不使用任何参数）
     */
    public static void main(String[] args) {
        // ── 第 1 步：打印横幅，标明这是全模块自测 ──
        System.out.println("==============================================");
        System.out.println(" AnimaLite 全模块自测");
        System.out.println("============================================== ");

        int failures = 0; // 全局失败计数：每个模块返回的失败数都累加到这里

        // ── 第 2 步：按固定顺序跑 6 个模块（全部离线，不联网、不依赖 ComfyUI）──
        // 每行都是同一个套路：run("模块名", 模块SelfTest::runTests)。
        // 方法引用 ClassName::runTests 被当作 IntSupplier 传入，run() 里才真正调用。
        // S1：文本校验（不联网）
        failures += run("SafetyGuard", SafetyGuardSelfTest::runTests);
        // S2：LLM 润色服务（本地 mock，不联网）
        failures += run("PromptPolish", PromptPolishSelfTest::runTests);
        // S5：本地模型扫描与刷新（临时目录，不联网）
        failures += run("LocalModelCatalog", LocalModelCatalogSelfTest::runTests);
        // S6/S8：节点图 / 校验 / 编译（离线，不依赖 ComfyUI 运行）
        failures += run("Workflow", WorkflowSelfTest::runTests);
        // S4：本地提示词库（临时目录，CRUD + 持久化）
        failures += run("PromptLibrary", PromptLibrarySelfTest::runTests);
        // S14：Java 本地轻量采集（本地 mock，不联网）
        failures += run("LocalCharacter", LocalCharacterSelfTest::runTests);

        // ── 第 3 步：汇总判定——退出码是给 test.bat 看的信号 ──
        System.out.println();
        if (failures == 0) {
            System.out.println("ALL TESTS PASSED"); // 全过：不调 System.exit，main 正常返回即退出码 0
        } else {
            System.out.println("TESTS FAILED: " + failures + " 个用例失败");
            System.exit(1); // 非 0 退出码：test.bat 用 %ERRORLEVEL% 判断并转发给调用者
        }
    }

    /**
     * 统一包装一个模块的测试执行：正常时透传 runTests() 的失败数；
     * 模块内部抛出任何 Throwable（含 Error）时不让整场测试中断，而是打印崩溃信息、
     * 记 1 次失败后继续跑下一个模块。
     * 调用方：仅本类 main()（六处方法引用都经它执行）。
     *
     * @param module 模块显示名（崩溃日志里用来定位是哪个模块炸了）
     * @param runner 该模块的测试入口，通常是 XxxSelfTest::runTests 方法引用
     * @return 该模块的失败数；崩溃时固定返回 1（至少算一次失败，保证退出码非 0）
     */
    private static int run(String module, IntSupplier runner) {
        try {
            return runner.getAsInt(); // 真正触发 runTests()：方法引用在这里被调用
        } catch (Throwable t) {
            // 兜底到 Throwable 而非 Exception：连 AssertionError/StackOverflowError 也接住，
            // 一个模块崩溃不影响其它模块继续跑（测试汇总器的健壮性要求）。
            System.out.println("  [FAIL] " + module + " 模块自测崩溃：" + t);
            t.printStackTrace(System.out); // 堆栈打到 stdout：test.bat 把 stdout 重定向进报告文件，便于事后排查
            return 1;
        }
    }
}