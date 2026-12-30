package animlite.workflow;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * ═══ 模块 7 · 节点工作流编译 ═══
 *
 * 【一句话】节点实例：id（唯一）、类型、是否启用、params——图里的一个「积木块」，
 *           并提供一套带中文报错的类型安全参数读取方法。
 * 【主流程位置】上游：WorkflowGraph#fromMap 解析 JSON 时逐个创建；界面编辑器直接改它；
 *              下游：WorkflowValidator 查 id/类型合法性，WorkflowCompiler 用 optXxxParam
 *              系列读参数填进 ComfyUI API JSON。
 * 【课程知识点】枚举与原始字符串双轨表示（容错设计）、方法重载与 telescoping 构造、
 *              BigDecimal 精确数值转换、可变参数 varargs、防御式拷贝。
 * 【建议读法】先看字段和私有全参构造（双轨 type 怎么初始化）→ ofRawType（为什么允许未知类型）
 *              → optIntParam（参数读取的代表，其余 optXxx 同构）→ toMap（怎么写回 JSON）。
 *
 * <p>type 保存原始 id 字符串，便于把未知类型作为校验错误报告出来；
 * 已知类型同时有 {@link NodeType} 枚举。params 保持 JSON 友好的
 * Map / List / String / Number / Boolean 形态。</p>
 */
public final class WorkflowNode {

    private String id;                                        // 图内唯一标识（连线两端靠它引用本节点）
    private String typeId;                                    // 类型 id 原文（如 "txt2img"）；未知类型也原样保留
    private NodeType type;                                    // 对应的枚举；NodeType.find 查不到时为 null（留给校验器报错）
    private boolean enabled = true;                           // 是否参与编译；false 的节点被编译器跳过（界面可临时关掉某环节）
    private Map<String, Object> params = new LinkedHashMap<>(); // 参数表：LinkedHashMap 保序，值保持 JSON 原生形态

    /** 便捷构造①：只给 id + 类型，默认启用、无参数。转调全参版本。 */
    public WorkflowNode(String id, NodeType type) {
        this(id, type, true, null);
    }

    /** 便捷构造②：id + 类型 + 参数表，默认启用。 */
    public WorkflowNode(String id, NodeType type, Map<String, Object> params) {
        this(id, type, true, params);
    }

    /** 枚举版全参构造：requireType 先拦 null 类型（编程错误立刻炸），再取枚举 id 转调字符串版。 */
    public WorkflowNode(String id, NodeType type, boolean enabled, Map<String, Object> params) {
        this(id, requireType(type).getId(), enabled, params);
    }

    /** 用原始 type id 建节点；未知类型也能建，留给 WorkflowValidator 报中文错误。 */
    public static WorkflowNode ofRawType(String id, String typeId, boolean enabled, Map<String, Object> params) {
        return new WorkflowNode(id, typeId, enabled, params);
    }

    /** ofRawType 的简化版：默认启用、无参数（测试/手工建图常用）。 */
    public static WorkflowNode ofRawType(String id, String typeId) {
        return new WorkflowNode(id, typeId, true, null);
    }

    /**
     * 真正干活的私有构造（所有公开构造最终汇到这里）。
     * 设计要点：typeId 与 type 双轨——字符串永远保留原文，枚举查得到才有值；
     * 这样加载未知类型的 JSON 不会当场炸，而是带着完整信息走到校验器统一报中文错误。
     */
    private WorkflowNode(String id, String typeId, boolean enabled, Map<String, Object> params) {
        this.id = normalize(id);                       // null → ""、去首尾空格
        this.typeId = typeId == null ? "" : typeId.trim();
        this.type = NodeType.find(this.typeId);        // 查注册表；未知返回 null（不抛）
        this.enabled = enabled;
        if (params != null) {
            this.params.putAll(params);                // 浅拷贝入内部 Map：外部后续改原 Map 不影响节点
        }
    }

    /** 枚举构造的门卫：null 类型属于调用方编程错误，抛 IllegalArgumentException（区别于数据错误的 WorkflowException）。 */
    private static NodeType requireType(NodeType type) {
        if (type == null) {
            throw new IllegalArgumentException("节点类型不能为空");
        }
        return type;
    }

    /** 字符串归一化：null → ""，否则 trim（id/typeId 统一走它，避免空指针和空格脏数据）。 */
    private static String normalize(String value) {
        return value == null ? "" : value.trim();
    }

    // ── 基础 getter/setter 一组：id / type / typeId / enabled 的存取。──
    // 注意 setType/setTypeId 会同步另一轨：改枚举则刷新字符串 id，改字符串则重查枚举，双轨永不脱节。

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = normalize(id);
    }

    /** 节点类型枚举；未知类型时为 null（校验器会报错）。 */
    public NodeType getType() {
        return type;
    }

    /** JSON 里的类型 id 原样（未知类型也能拿到）。 */
    public String getTypeId() {
        return typeId;
    }

    public void setType(NodeType type) {
        requireType(type);          // 枚举 setter 不接受 null（与 ofRawType 的宽容路线相反）
        this.type = type;
        this.typeId = type.getId(); // 同步字符串轨
    }

    public void setTypeId(String typeId) {
        this.typeId = typeId == null ? "" : typeId.trim();
        this.type = NodeType.find(this.typeId); // 同步枚举轨；未知则置 null
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /** 可变的参数表（与节点共用同一个 Map）。 */
    public Map<String, Object> getParams() {
        return params; // 故意返回内部引用：编译器/界面就地改参数即刻生效（性能与便利优先，非不可变设计）
    }

    /** 整体替换参数表：先 clear 再 putAll，保持内部 Map 引用不变（getParams 拿到的旧引用仍指向本节点）。 */
    public void setParams(Map<String, Object> params) {
        this.params.clear();
        if (params != null) {
            this.params.putAll(params);
        }
    }

    // ── 单参数存取一组：getParam / hasParam / setParam / removeParam。──
    // setParam(key, null) 等价于删除该键——「没有这个参数」和「参数值为 null」在本模型里是同一件事。

    public Object getParam(String key) {
        return params.get(key);
    }

    public boolean hasParam(String key) {
        return params.get(key) != null;
    }

    public void setParam(String key, Object value) {
        if (value == null) {
            params.remove(key); // null 视为「取消设置」，让取值逻辑回落默认值
        } else {
            params.put(key, value);
        }
    }

    public void removeParam(String key) {
        params.remove(key);
    }

    // ---------------------------------------------------------------- 参数读取（类型/数字错误也用中文）
    // 这一组 optXxxParam 是编译器读参数的统一入口，共同套路：
    //   按顺序试多个候选键名（兼容新旧字段名）→ 第一个非 null 的值做类型转换
    //   → 类型不对抛中文 WorkflowException（带节点 id 和键名，用户能直接定位）→ 都没有返回 null。
    // 返回包装类型（Integer/Long/...）而非基本类型：null 表示「未配置」，由调用方决定回落默认值。

    /** 依次尝试多个参数名，返回第一个非 null 的字符串；都没有返回 null。 */
    public String optStringParam(String... keys) throws WorkflowException {
        for (String key : keys) {
            if (key == null) {
                continue; // 候选键名本身为 null：跳过（调用方拼数组时可能留空位）
            }
            Object value = params.get(key);
            if (value == null) {
                continue; // 这个键没配：试下一个候选名
            }
            if (value instanceof String s) { // 模式匹配：判型 + 绑定一步完成
                return s;
            }
            // 配了但不是字符串：报错而不是悄悄 toString（数字被当文本往往是用户笔误）
            throw new WorkflowException("节点 " + id + " 的参数 " + key + " 应为字符串，当前是 " + typeName(value));
        }
        return null;
    }

    /** stringParam：optStringParam 加默认值的便捷版（未配置时用 defaultValue，配置了但类型错仍抛异常）。 */
    public String stringParam(String key, String defaultValue) throws WorkflowException {
        String value = optStringParam(key);
        return value == null ? defaultValue : value;
    }

    /** 依次尝试多个参数名；整数值即使写成 832.0 也接受，非整数报中文错误。 */
    public Integer optIntParam(String... keys) throws WorkflowException {
        for (String key : keys) {
            if (key == null) {
                continue;
            }
            Object value = params.get(key);
            if (value == null) {
                continue;
            }
            try {
                if (value instanceof Number || value instanceof String) {
                    // BigDecimal.intValueExact：832.0 这类「数学上是整数」的值放行，
                    // 832.5 或超 int 范围则抛 ArithmeticException——比强转 (int) 严格且无精度暗坑。
                    return new BigDecimal(String.valueOf(value).trim()).intValueExact();
                }
            } catch (ArithmeticException | NumberFormatException e) {
                // 多 catch：小数部分非零/溢出（Arithmetic）与根本不是数字（NumberFormat）统一报「不是整数」
                throw new WorkflowException("节点 " + id + " 的参数 " + key + " 不是整数：" + value);
            }
            // 既不是 Number 也不是 String（比如布尔/对象）：类型就不对
            throw new WorkflowException("节点 " + id + " 的参数 " + key + " 应为整数，当前是 " + typeName(value));
        }
        return null;
    }

    /** optLongParam：与 optIntParam 同构，只是用 longValueExact 收 64 位整数（seed 可达 10 位数，必须用 long）。 */
    public Long optLongParam(String... keys) throws WorkflowException {
        for (String key : keys) {
            if (key == null) {
                continue;
            }
            Object value = params.get(key);
            if (value == null) {
                continue;
            }
            try {
                if (value instanceof Number || value instanceof String) {
                    return new BigDecimal(String.valueOf(value).trim()).longValueExact();
                }
            } catch (ArithmeticException | NumberFormatException e) {
                throw new WorkflowException("节点 " + id + " 的参数 " + key + " 不是整数：" + value);
            }
            throw new WorkflowException("节点 " + id + " 的参数 " + key + " 应为整数，当前是 " + typeName(value));
        }
        return null;
    }

    /** optDoubleParam：浮点版（cfg/denoise 用）；额外拒绝 NaN/Infinity——它们进了 API JSON 会让 ComfyUI 报错。 */
    public Double optDoubleParam(String... keys) throws WorkflowException {
        for (String key : keys) {
            if (key == null) {
                continue;
            }
            Object value = params.get(key);
            if (value == null) {
                continue;
            }
            double number;
            if (value instanceof Number n) {
                number = n.doubleValue(); // JSON 解析出的 Integer/Double 等统一收成 double
            } else if (value instanceof String s) {
                try {
                    number = Double.parseDouble(s.trim()); // 容忍手写 JSON 把数字写成字符串
                } catch (NumberFormatException e) {
                    throw new WorkflowException("节点 " + id + " 的参数 " + key + " 不是数字：" + value);
                }
            } else {
                throw new WorkflowException("节点 " + id + " 的参数 " + key + " 应为数字，当前是 " + typeName(value));
            }
            if (!Double.isFinite(number)) { // isFinite = 非 NaN 且非 ±Infinity
                throw new WorkflowException("节点 " + id + " 的参数 " + key + " 不是有效数字：" + value);
            }
            return number;
        }
        return null;
    }

    /** optBooleanParam：布尔版；接受真布尔和 "true"/"false" 字符串（忽略大小写），其它值报错不猜。 */
    public Boolean optBooleanParam(String... keys) throws WorkflowException {
        for (String key : keys) {
            if (key == null) {
                continue;
            }
            Object value = params.get(key);
            if (value == null) {
                continue;
            }
            if (value instanceof Boolean b) {
                return b;
            }
            if (value instanceof String s) {
                String text = s.trim();
                if (text.equalsIgnoreCase("true")) {
                    return Boolean.TRUE;
                }
                if (text.equalsIgnoreCase("false")) {
                    return Boolean.FALSE;
                }
            }
            // 字符串但不是 true/false，或者压根不是布尔/字符串：一律中文报错
            throw new WorkflowException("节点 " + id + " 的参数 " + key + " 应为 true/false，当前是 " + value);
        }
        return null;
    }

    // ---------------------------------------------------------------- JSON

    /**
     * 序列化成 JSON 友好的 Map（WorkflowGraph#toMap 逐节点调它）。
     * type 写的是字符串轨 typeId（未知类型也能原样存回，不丢信息）；
     * params 复制一份新 LinkedHashMap，避免序列化后外部改动影响输出快照。
     */
    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", id);
        map.put("type", typeId);
        map.put("enabled", enabled);
        map.put("params", new LinkedHashMap<>(params));
        return map;
    }

    /** 错误消息里的类型名：Map/List 说人话（对象/数组），其余用 Java 类简名（String/Integer/Boolean…）。 */
    private static String typeName(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof Map<?, ?>) {
            return "对象";
        }
        if (value instanceof java.util.List<?>) {
            return "数组";
        }
        return value.getClass().getSimpleName();
    }
}