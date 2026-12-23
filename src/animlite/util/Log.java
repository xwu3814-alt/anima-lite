package animlite.util;

import java.text.SimpleDateFormat;
import java.util.Date;

/** 统一日志输出：时间 + 级别 + 内容。所有模块都通过它打印。 */
public final class Log {

    private static final SimpleDateFormat FMT = new SimpleDateFormat("HH:mm:ss");
    private static volatile boolean debugEnabled = false;

    private Log() {
    }

    public static void setDebugEnabled(boolean enabled) {
        debugEnabled = enabled;
    }

    public static void debug(String fmt, Object... args) {
        if (debugEnabled) {
            print("DBG ", fmt, args);
        }
    }

    public static void info(String fmt, Object... args) {
        print("INFO", fmt, args);
    }

    public static void warn(String fmt, Object... args) {
        print("WARN", fmt, args);
    }

    public static void error(String fmt, Object... args) {
        print("ERR ", fmt, args);
    }

    private static synchronized void print(String level, String fmt, Object... args) {
        String msg = args.length == 0 ? fmt : String.format(fmt, args);
        System.out.println("[" + FMT.format(new Date()) + "][" + level + "] " + msg);
    }
}
