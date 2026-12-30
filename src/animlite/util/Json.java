package animlite.util;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ═══ 模块 2 · 基础工具 ═══
 *
 * 【一句话】手写的极简 JSON 解析器 + 序列化器：把 JSON 文本读成 Map/List/基本类型，
 *           也能把它们写回单行 JSON 文本。
 * 【主流程位置】被全项目复用：模块3 CharacterRepository 读角色卡、模块6 ComfyUIBackend
 *              解析 HTTP 响应、模块7 WorkflowCompiler 输出 API JSON、模块9 词库读写都调它。
 * 【课程知识点】递归下降解析、字符串指针 pos、受检/非受检异常、StringBuilder、
 *              instanceof 模式匹配、LinkedHashMap 保序。
 * 【建议读法】parse()（入口）→ readValue()（分派）→ readObject/readArray/readString/readNumber
 *              （四种递归）→ 再看 stringify()/write()（序列化）→ 最后 asObject/string/integer 等取值助手。
 *
 * <p>模块小引：项目要反复「读 JSON 文件 / 解析 HTTP 返回 / 生成提交 JSON」。与其引第三方库，
 * 不如自己写一个够用的解析器——「读文件 + 解析 + 报错」正是课程要考的 IO 与异常处理。
 * 输入是 JSON 文本，输出是 Map/List/String/Double/Boolean/null；反向则把对象写回文本。
 * 只支持项目用到的形态，不做完整 JSON 规范（比如不支持注释、尾逗号）。</p>
 *
 * <p>只支持本项目用到的数据形态：对象、数组、字符串、数字、布尔、null。
 * 故意不引第三方库 —— 「读文件 + 解析 + 报错」本身就是课程要考的 IO 与异常处理。</p>
 */
public final class Json {

    // ── 解析器状态：src 是待解析文本，pos 是「当前读到第几个字符」的指针 ──
    private final String src;
    private int pos; // 读指针：各 read* 方法边读边前移，读完一段 pos 正好停在下一段开头

    /** 私有构造：解析器实例只在 parse() 内部 new，外部用静态入口。 */
    private Json(String src) {
        this.src = src;
    }

    /**
     * 把 JSON 文本解析成 Map / List / String / Double / Boolean / null。
     * 调用方：全项目读 JSON 处（角色卡/HTTP 响应/词库等）。
     * 步骤：跳过开头空白 → 递归读一个值 → 跳尾部空白 → 确认没有多余内容。
     * @throws IllegalArgumentException 文本为 null、格式非法、或末尾有多余内容时（带位置的中文报错）
     */
    public static Object parse(String text) {
        if (text == null) {
            throw new IllegalArgumentException("JSON 解析失败：内容为 null");
        }
        Json parser = new Json(text);
        parser.skipWhitespace();          // 忽略开头的空格/换行
        Object value = parser.readValue(); // 递归读出一个完整的值
        parser.skipWhitespace();          // 忽略值后面的空白
        // 读完一个值后指针应到末尾；若还有剩余字符，说明是「{...}垃圾」这类非法输入。
        if (parser.pos < parser.src.length()) {
            throw new IllegalArgumentException("JSON 解析失败：位置 " + parser.pos + " 处有多余内容");
        }
        return value;
    }

    // ---------------------------------------------------------------- 解析

    /**
     * 递归下降的「分派器」：看当前字符决定读哪种值。
     * '{'→对象、'['→数组、'"'→字符串、true/false/null→字面量、其余→数字。
     * 这是递归的核心：readObject/readArray 内部又会调回 readValue 读子值。
     */
    private Object readValue() {
        if (pos >= src.length()) {
            throw new IllegalArgumentException("JSON 解析失败：内容提前结束");
        }
        char c = src.charAt(pos); // 只「看」当前字符，不移动指针（移动交给具体 read*）
        if (c == '{') {
            return readObject();
        }
        if (c == '[') {
            return readArray();
        }
        if (c == '"') {
            return readString();
        }
        // 三个关键字字面量：匹配后把指针前移相应长度
        if (src.startsWith("true", pos)) {
            pos += 4;
            return Boolean.TRUE;
        }
        if (src.startsWith("false", pos)) {
            pos += 5;
            return Boolean.FALSE;
        }
        if (src.startsWith("null", pos)) {
            pos += 4;
            return null;
        }
        return readNumber(); // 都不是就当数字读（读不出会报错）
    }

    /**
     * 读一个对象 { "k": v, ... } → LinkedHashMap（保序，键序与文件一致）。
     * 循环：读键 → 期望 ':' → 递归读值 → 看分隔符是 ','（继续）还是 '}'（结束）。
     */
    private Map<String, Object> readObject() {
        Map<String, Object> map = new LinkedHashMap<>(); // LinkedHashMap 保留插入顺序
        expect('{');          // 吃掉 '{'，不是就报错
        skipWhitespace();
        if (peek() == '}') {  // 空对象 {} 直接返回
            pos++;
            return map;
        }
        while (true) {
            skipWhitespace();
            String key = readString();   // 键必须是带引号的字符串
            skipWhitespace();
            expect(':');                 // 键值之间必须是冒号
            skipWhitespace();
            map.put(key, readValue());   // 递归读值（值可能又是对象/数组）
            skipWhitespace();
            char c = next();             // 读分隔符
            if (c == '}') {
                return map;              // 对象结束
            }
            if (c != ',') {              // 既不是 } 也不是 , → 非法
                throw new IllegalArgumentException("JSON 解析失败：对象属性后应为 ',' 或 '}'，实际是 '" + c + "'");
            }
            // 是 ',' 就继续下一轮循环读下一个键值对
        }
    }

    /**
     * 读一个数组 [ v, v, ... ] → ArrayList。逻辑与 readObject 对称：
     * 递归读元素 → 看分隔符 ','（继续）或 ']'（结束）。
     */
    private List<Object> readArray() {
        List<Object> list = new ArrayList<>();
        expect('[');
        skipWhitespace();
        if (peek() == ']') {  // 空数组 []
            pos++;
            return list;
        }
        while (true) {
            skipWhitespace();
            list.add(readValue()); // 递归读一个元素
            skipWhitespace();
            char c = next();
            if (c == ']') {
                return list;           // 数组结束
            }
            if (c != ',') {
                throw new IllegalArgumentException("JSON 解析失败：数组元素后应为 ',' 或 ']'，实际是 '" + c + "'");
            }
        }
    }

    /**
     * 读一个带引号的字符串，处理常见转义（引号、反斜杠、斜杠、退格、换页、换行、回车、制表符、Unicode 转义）。
     * 逐字符读：遇结束引号返回；遇反斜杠就读转义序列；其余原样追加。
     */
    private String readString() {
        expect('"');
        StringBuilder sb = new StringBuilder();
        while (true) {
            char c = next();
            if (c == '"') {
                return sb.toString(); // 结束引号（非转义）→ 字符串读完
            }
            if (c != '\\') {
                sb.append(c);         // 普通字符直接追加
                continue;
            }
            // ── 走到这说明刚读到 '\'，下一个字符是转义码 ──
            char esc = next();
            switch (esc) {
                case '"': sb.append('"'); break;
                case '\\': sb.append('\\'); break;
                case '/': sb.append('/'); break;
                case 'b': sb.append('\b'); break;
                case 'f': sb.append('\f'); break;
                case 'n': sb.append('\n'); break;
                case 'r': sb.append('\r'); break;
                case 't': sb.append('\t'); break;
                case 'u':
                    // Unicode 转义（反斜杠 + u + 4 位十六进制）：取后面 4 个十六进制字符转成 char（中文等）
                    sb.append((char) Integer.parseInt(src.substring(pos, pos + 4), 16));
                    pos += 4;
                    break;
                default:
                    throw new IllegalArgumentException("JSON 解析失败：非法转义 \\" + esc);
            }
        }
    }

    /**
     * 读一个数字：先可选负号，再连续吃数字/./e/E/+/-，最后整段转 Double。
     * 统一用 Double 存（项目里整数也当 double，取值助手再转回 int/long）。
     */
    private Double readNumber() {
        int start = pos; // 记住数字起点，最后截取 [start, pos)
        if (peek() == '-') {
            pos++;       // 可选负号
        }
        // 贪心地吃合法数字字符，直到遇到非数字字符（如 , } ] 空白）
        while (pos < src.length()) {
            char c = src.charAt(pos);
            if ((c >= '0' && c <= '9') || c == '.' || c == 'e' || c == 'E' || c == '+' || c == '-') {
                pos++;
            } else {
                break;
            }
        }
        if (start == pos) { // 一个字符都没吃到 → 不是数字，报「无法识别」
            throw new IllegalArgumentException("JSON 解析失败：位置 " + start + " 处无法识别的内容");
        }
        return Double.valueOf(src.substring(start, pos));
    }

    /** 跳过空白：指针前移直到非空白字符。Character.isWhitespace 覆盖空格/制表/换行。 */
    private void skipWhitespace() {
        while (pos < src.length() && Character.isWhitespace(src.charAt(pos))) {
            pos++;
        }
    }

    /** 偷看当前字符但不移动指针；越界返回 '\0'（让调用方判断结束）。 */
    private char peek() {
        return pos < src.length() ? src.charAt(pos) : '\0';
    }

    /** 读一个字符并前移指针；越界抛「内容提前结束」。 */
    private char next() {
        if (pos >= src.length()) {
            throw new IllegalArgumentException("JSON 解析失败：内容提前结束");
        }
        return src.charAt(pos++); // 返回当前字符，pos 自增
    }

    /** 期望下一个字符是指定值（如 '{' ':'），读出来不符就带位置报错。 */
    private void expect(char expected) {
        char c = next();
        if (c != expected) {
            throw new IllegalArgumentException("JSON 解析失败：期望 '" + expected + "'，实际是 '" + c + "'");
        }
    }

    // ---------------------------------------------------------------- 序列化

    /**
     * 把 Map / List / 基本类型序列化成单行 JSON 文本（parse 的逆操作）。
     * 调用方：模块7 WorkflowCompiler#toJson 生成 ComfyUI API JSON、词库写盘等。
     */
    public static String stringify(Object value) {
        StringBuilder sb = new StringBuilder();
        write(value, sb);
        return sb.toString();
    }

    /**
     * 递归写一个值到 sb：按类型分派（null/Map/List/String/Boolean/Number/其它）。
     * Map/List 递归写子元素；数字若是整数值就写成 long（避免 5.0 这种）。
     */
    private static void write(Object value, StringBuilder sb) {
        if (value == null) {
            sb.append("null");
        } else if (value instanceof Map<?, ?> map) {
            // ── 对象：{ "k":v, ... }，用 first 标志控制逗号（首项前不加）──
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                quote(String.valueOf(e.getKey()), sb); // 键转字符串并加引号转义
                sb.append(':');
                write(e.getValue(), sb);               // 递归写值
            }
            sb.append('}');
        } else if (value instanceof List<?> list) {
            // ── 数组：[ v, v, ... ]，用下标 i>0 控制逗号 ──
            sb.append('[');
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                write(list.get(i), sb);
            }
            sb.append(']');
        } else if (value instanceof String s) {
            quote(s, sb);
        } else if (value instanceof Boolean b) {
            sb.append(b);
        } else if (value instanceof Number n) {
            // 数字：整数值写成 long（5 而非 5.0），小数/无穷照常
            double d = n.doubleValue();
            if (d == Math.rint(d) && !Double.isInfinite(d)) {
                sb.append((long) d);
            } else {
                sb.append(d);
            }
        } else {
            quote(String.valueOf(value), sb); // 其它类型兜底转字符串
        }
    }

    /**
     * 给字符串加引号并转义特殊字符（序列化用，readString 的逆）。
     * 控制字符（<0x20）转成 Unicode 转义形式，其余常见转义照写。
     */
    private static void quote(String s, StringBuilder sb) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) { // 其它控制字符用 Unicode 转义形式（反斜杠 + u + 4 位十六进制）
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append('"');
    }

    // ---------------------------------------------------------------- 取值助手
    // 下面这组静态助手让调用方「安全地从解析结果里取字段」：类型不符给中文报错或缺省值，
    // 避免到处写强制转换和 null 判断。

    /** 断言是 JSON 对象并转成 Map；类型不符抛中文异常。 */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> asObject(Object value) {
        if (!(value instanceof Map)) {
            throw new IllegalArgumentException("期望 JSON 对象，实际是 " + typeName(value));
        }
        return (Map<String, Object>) value;
    }

    /** 断言是 JSON 数组并转成 List；类型不符抛中文异常。 */
    @SuppressWarnings("unchecked")
    public static List<Object> asArray(Object value) {
        if (!(value instanceof List)) {
            throw new IllegalArgumentException("期望 JSON 数组，实际是 " + typeName(value));
        }
        return (List<Object>) value;
    }

    /** 读字符串数组；字段缺失/不是数组时返回空列表（宽容，不报错）。 */
    public static List<String> asStringList(Object value) {
        List<String> out = new ArrayList<>();
        if (!(value instanceof List)) {
            return out;
        }
        for (Object item : asArray(value)) {
            if (item != null) {
                out.add(String.valueOf(item)); // 每项转字符串，跳过 null
            }
        }
        return out;
    }

    /** 取字符串字段；缺失返回 null。 */
    public static String string(Map<String, Object> map, String key) {
        Object v = map.get(key);
        return v == null ? null : String.valueOf(v);
    }

    /** 取字符串字段；缺失或空白时用默认值。 */
    public static String string(Map<String, Object> map, String key, String defaultValue) {
        String v = string(map, key);
        return v == null || v.isBlank() ? defaultValue : v;
    }

    /** 取 int 字段：Number 直接转，字符串尝试解析，都不行用默认值。 */
    public static int integer(Map<String, Object> map, String key, int defaultValue) {
        Object v = map.get(key);
        if (v instanceof Number n) {
            return n.intValue();
        }
        if (v instanceof String s && !s.isBlank()) {
            return Integer.parseInt(s.trim());
        }
        return defaultValue;
    }

    /** 取 double 字段：Number 直接转，字符串尝试解析，都不行用默认值。 */
    public static double decimal(Map<String, Object> map, String key, double defaultValue) {
        Object v = map.get(key);
        if (v instanceof Number n) {
            return n.doubleValue();
        }
        if (v instanceof String s && !s.isBlank()) {
            return Double.parseDouble(s.trim());
        }
        return defaultValue;
    }

    /** 取 long 字段（seed 等大整数用）：Number 直接转，字符串尝试解析，都不行用默认值。 */
    public static long longValue(Map<String, Object> map, String key, long defaultValue) {
        Object v = map.get(key);
        if (v instanceof Number n) {
            return n.longValue();
        }
        if (v instanceof String s && !s.isBlank()) {
            return Long.parseLong(s.trim());
        }
        return defaultValue;
    }

    /** 报错用：返回值的类型名（null 就显示 "null"）。 */
    private static String typeName(Object value) {
        return value == null ? "null" : value.getClass().getSimpleName();
    }
}