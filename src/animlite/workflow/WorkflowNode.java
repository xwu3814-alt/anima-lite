package animlite.workflow;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 节点实例：id（唯一）、类型、是否启用、params。
 *
 * <p>type 保存原始 id 字符串，便于把未知类型作为校验错误报告出来；
 * 已知类型同时有 {@link NodeType} 枚举。params 保持 JSON 友好的
 * Map / List / String / Number / Boolean 形态。</p>
 */
public final class WorkflowNode {

    private String id;
    private String typeId;
    private NodeType type;
    private boolean enabled = true;
    private Map<String, Object> params = new LinkedHashMap<>();

    public WorkflowNode(String id, NodeType type) {
        this(id, type, true, null);
    }

    public WorkflowNode(String id, NodeType type, Map<String, Object> params) {
        this(id, type, true, params);
    }

    public WorkflowNode(String id, NodeType type, boolean enabled, Map<String, Object> params) {
        this(id, requireType(type).getId(), enabled, params);
    }

    /** 用原始 type id 建节点；未知类型也能建，留给 WorkflowValidator 报中文错误。 */
    public static WorkflowNode ofRawType(String id, String typeId, boolean enabled, Map<String, Object> params) {
        return new WorkflowNode(id, typeId, enabled, params);
    }

    public static WorkflowNode ofRawType(String id, String typeId) {
        return new WorkflowNode(id, typeId, true, null);
    }

    private WorkflowNode(String id, String typeId, boolean enabled, Map<String, Object> params) {
        this.id = normalize(id);
        this.typeId = typeId == null ? "" : typeId.trim();
        this.type = NodeType.find(this.typeId);
        this.enabled = enabled;
        if (params != null) {
            this.params.putAll(params);
        }
    }

    private static NodeType requireType(NodeType type) {
        if (type == null) {
            throw new IllegalArgumentException("节点类型不能为空");
        }
        return type;
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim();
    }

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
        requireType(type);
        this.type = type;
        this.typeId = type.getId();
    }

    public void setTypeId(String typeId) {
        this.typeId = typeId == null ? "" : typeId.trim();
        this.type = NodeType.find(this.typeId);
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /** 可变的参数表（与节点共用同一个 Map）。 */
    public Map<String, Object> getParams() {
        return params;
    }

    public void setParams(Map<String, Object> params) {
        this.params.clear();
        if (params != null) {
            this.params.putAll(params);
        }
    }

    public Object getParam(String key) {
        return params.get(key);
    }

    public boolean hasParam(String key) {
        return params.get(key) != null;
    }

    public void setParam(String key, Object value) {
        if (value == null) {
            params.remove(key);
        } else {
            params.put(key, value);
        }
    }

    public void removeParam(String key) {
        params.remove(key);
    }

    // ---------------------------------------------------------------- 参数读取（类型/数字错误也用中文）

    /** 依次尝试多个参数名，返回第一个非 null 的字符串；都没有返回 null。 */
    public String optStringParam(String... keys) throws WorkflowException {
        for (String key : keys) {
            if (key == null) {
                continue;
            }
            Object value = params.get(key);
            if (value == null) {
                continue;
            }
            if (value instanceof String s) {
                return s;
            }
            throw new WorkflowException("节点 " + id + " 的参数 " + key + " 应为字符串，当前是 " + typeName(value));
        }
        return null;
    }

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
                    return new BigDecimal(String.valueOf(value).trim()).intValueExact();
                }
            } catch (ArithmeticException | NumberFormatException e) {
                throw new WorkflowException("节点 " + id + " 的参数 " + key + " 不是整数：" + value);
            }
            throw new WorkflowException("节点 " + id + " 的参数 " + key + " 应为整数，当前是 " + typeName(value));
        }
        return null;
    }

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
                number = n.doubleValue();
            } else if (value instanceof String s) {
                try {
                    number = Double.parseDouble(s.trim());
                } catch (NumberFormatException e) {
                    throw new WorkflowException("节点 " + id + " 的参数 " + key + " 不是数字：" + value);
                }
            } else {
                throw new WorkflowException("节点 " + id + " 的参数 " + key + " 应为数字，当前是 " + typeName(value));
            }
            if (!Double.isFinite(number)) {
                throw new WorkflowException("节点 " + id + " 的参数 " + key + " 不是有效数字：" + value);
            }
            return number;
        }
        return null;
    }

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
            throw new WorkflowException("节点 " + id + " 的参数 " + key + " 应为 true/false，当前是 " + value);
        }
        return null;
    }

    // ---------------------------------------------------------------- JSON

    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", id);
        map.put("type", typeId);
        map.put("enabled", enabled);
        map.put("params", new LinkedHashMap<>(params));
        return map;
    }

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
