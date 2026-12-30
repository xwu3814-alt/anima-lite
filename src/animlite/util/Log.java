package animlite.util;

import java.text.SimpleDateFormat;
import java.util.Date;

/**
 * ═══ 模块 2 · 基础工具 ═══
 *
 * 【一句话】统一日志输出：每条带「时间 + 级别 + 内容」，全项目都通过它打印，不直接 System.out。
 * 【主流程位置】被所有模块调用（Main/TaskQueue/ComfyUIBackend/CharacterRepository…）；
 *              本身不依赖业务，是最底层的工具。
 * 【课程知识点】static 工具类、可变参数 varargs、String.format、volatile 可见性、synchronized 互斥。
 * 【建议读法】四个级别方法 debug/info/warn/error → print()（真正拼字符串并输出）。
 *
 * <p>统一日志输出：时间 + 级别 + 内容。所有模块都通过它打印。</p>
 */
public final class Log {

    private static final SimpleDateFormat FMT = new SimpleDateFormat("HH:mm:ss"); // 时间格式：时:分:秒
    private static volatile boolean debugEnabled = false; // volatile：一个线程改了，其它线程立刻可见

    private Log() {
        // 私有构造：纯静态工具类，不允许实例化
    }

    /** 开/关 debug 级别（默认关，避免刷屏）。 */
    public static void setDebugEnabled(boolean enabled) {
        debugEnabled = enabled;
    }

    /** 调试日志：仅当 debugEnabled 打开才打印。 */
    public static void debug(String fmt, Object... args) {
        if (debugEnabled) {
            print("DBG ", fmt, args);
        }
    }

    /** 一般信息日志。 */
    public static void info(String fmt, Object... args) {
        print("INFO", fmt, args);
    }

    /** 警告日志（可恢复的异常/回退）。 */
    public static void warn(String fmt, Object... args) {
        print("WARN", fmt, args);
    }

    /** 错误日志（任务最终失败等）。 */
    public static void error(String fmt, Object... args) {
        print("ERR ", fmt, args);
    }

    /**
     * 真正拼串并输出一行。synchronized：SimpleDateFormat 非线程安全，且多线程同时打印
     * 可能交错，这里加锁保证「格式化 + 输出」原子。无参时直接用 fmt，有参才 String.format。
     */
    private static synchronized void print(String level, String fmt, Object... args) {
        String msg = args.length == 0 ? fmt : String.format(fmt, args);
        System.out.println("[" + FMT.format(new Date()) + "][" + level + "] " + msg);
    }
}