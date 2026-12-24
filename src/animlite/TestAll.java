package animlite;

import animlite.service.LocalModelCatalogSelfTest;
import animlite.service.LocalCharacterSelfTest;
import animlite.service.PromptLibrarySelfTest;
import animlite.service.PromptPolishSelfTest;
import animlite.service.SafetyGuardSelfTest;
import animlite.workflow.WorkflowSelfTest;

import java.util.function.IntSupplier;

/**
 * 全模块自测入口（test.bat 调用）。
 *
 * 每个模块提供一个 `public static int runTests()`：打印自己的 [PASS]/[FAIL]，
 * 返回失败数。这里按顺序汇总，任何一个失败都会让进程以非 0 退出。
 * 不需要 JUnit / 第三方依赖，适合课程机房环境。
 *
 * 用法：java -Dfile.encoding=UTF-8 -cp build animlite.TestAll
 */
public final class TestAll {

    private TestAll() {
    }

    public static void main(String[] args) {
        System.out.println("==============================================");
        System.out.println(" AnimaLite 全模块自测");
        System.out.println("============================================== ");

        int failures = 0;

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

        System.out.println();
        if (failures == 0) {
            System.out.println("ALL TESTS PASSED");
        } else {
            System.out.println("TESTS FAILED: " + failures + " 个用例失败");
            System.exit(1);
        }
    }

    private static int run(String module, IntSupplier runner) {
        try {
            return runner.getAsInt();
        } catch (Throwable t) {
            System.out.println("  [FAIL] " + module + " 模块自测崩溃：" + t);
            t.printStackTrace(System.out);
            return 1;
        }
    }
}
