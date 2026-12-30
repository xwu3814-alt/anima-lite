package animlite.workflow;

import animlite.util.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ═══ 模块 7 · 节点工作流编译 ═══
 *
 * 【一句话】节点化工作流图（animlite.workflow.v1）：用「节点 + 连线」描述一条出图流水线，
 *           并负责与 data/workflow_defs/*.json 之间的读写往返。
 * 【主流程位置】上游：Main#loadWorkflowGraph（模块 1）启动时 load() 默认图 anima_default.json；
 *              下游：ComfyUIBackend（模块 6）拿这张图交给 WorkflowCompiler 编译成 ComfyUI API JSON
 *              再提交；WorkflowValidator 在编译前先做结构校验。
 * 【课程知识点】数据建模（图 = 节点列表 + 边列表）、JSON 序列化/反序列化、
 *              LinkedHashMap 保序、instanceof 模式匹配、防御式解析（字段形状不对就抛中文异常）。
 * 【建议读法】先看字段和 addNode/findNode（图长什么样）→ fromMap()（JSON 怎么变成图，核心）
 *              → toMap()/toJson()（图怎么写回 JSON）→ load()/copy()（文件入口与深拷贝）。
 *
 * <p>模块小引：ComfyUI 的 API JSON 是「一堆带编号的节点互相引用」，手写极易出错。本模块把
 * 它抽象成人能读懂的「节点图」：每个节点有 id / 类型 / 是否启用 / 参数表，边把输出端口连到
 * 输入端口。解决的是「用户改工作流不用碰原始 API JSON」的问题。
 * 输入 → 输出：data/workflow_defs/*.json（节点图定义）→ WorkflowGraph.load() 读进内存
 * → WorkflowValidator 校验 → WorkflowCompiler 编译 → ComfyUI API JSON（真正提交给服务器的格式）。</p>
 *
 * <p>注意：data/workflows/*.json 是 ComfyUI API 模板；这里是 data/workflow_defs/*.json
 * 的 Java 节点图，由 {@link WorkflowCompiler} 编译成 ComfyUI API JSON。两者不要混放。</p>
 */
public class WorkflowGraph {

    // schema 版本号：加载时严格比对，防止旧版/别家格式的 JSON 被误读（见 fromMap）。
    public static final String SCHEMA = "animlite.workflow.v1";

    private String id = "";                            // 图的唯一标识（也是保存文件名 <id>.json）
    private String name = "";                          // 展示名（界面下拉框里显示的文字）
    private String schema = SCHEMA;                    // 恒为 v1；setter 虽开放但 fromMap 会强制归一
    private List<WorkflowNode> nodes = new ArrayList<>(); // 节点列表：ArrayList 保持定义顺序（编译按此排槽位）
    private List<WorkflowEdge> edges = new ArrayList<>(); // 显式连线列表：可为空（第一版编译按固定槽位自动接线）

    /** 无参构造：给 JSON 反序列化和「先建空图再逐个 addNode」的场景用。 */
    public WorkflowGraph() {
    }

    /** 带 id/name 建图；null 一律归一成空串，避免后续拼接/比较时 NPE。调用方：fromMap、界面新建图。 */
    public WorkflowGraph(String id, String name) {
        this.id = id == null ? "" : id;
        this.name = name == null ? "" : name;
    }

    // ── 基础 getter/setter 一组：id/name/schema/nodes/edges 的存取。──
    // 共同约定：字符串 setter 把 null 归一成 ""；集合 setter 把 null 换成新空列表，
    // 保证 getNodes()/getEdges() 永远非 null，调用方可以放心遍历。

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id == null ? "" : id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name == null ? "" : name;
    }

    public String getSchema() {
        return schema;
    }

    public void setSchema(String schema) {
        this.schema = schema;
    }

    public List<WorkflowNode> getNodes() {
        return nodes;
    }

    public void setNodes(List<WorkflowNode> nodes) {
        this.nodes = nodes == null ? new ArrayList<>() : nodes;
    }

    public List<WorkflowEdge> getEdges() {
        return edges;
    }

    public void setEdges(List<WorkflowEdge> edges) {
        this.edges = edges == null ? new ArrayList<>() : edges;
    }

    /** 追加一个节点并原样返回它（方便链式写法：graph.addNode(new ...) 后继续配参数）。不做查重，重复 id 由校验器拦。 */
    public WorkflowNode addNode(WorkflowNode node) {
        nodes.add(node);
        return node;
    }

    /** 追加一条连线并原样返回；同样不在此校验端口合法性（那是 WorkflowValidator 的职责）。 */
    public WorkflowEdge addEdge(WorkflowEdge edge) {
        edges.add(edge);
        return edge;
    }

    /**
     * 按 id 线性查找节点；找不到返回 null（不抛异常）。
     * 调用方：编译器/校验器解析连线两端时用。节点数是个位数到十几个，线性扫足够，不必上 Map 索引。
     */
    public WorkflowNode findNode(String id) {
        for (WorkflowNode node : nodes) {
            if (node != null && node.getId().equals(id)) { // 跳过 null 项，防脏数据 NPE
                return node;
            }
        }
        return null;
    }

    /** 按类型筛选节点；enabledOnly=true 时只看启用的。 */
    public List<WorkflowNode> nodesOfType(NodeType type, boolean enabledOnly) {
        List<WorkflowNode> out = new ArrayList<>();
        for (WorkflowNode node : nodes) {
            // 三个条件与在一起：非 null、类型相等（枚举用 == 比较）、且（不要求启用 或 确实启用）
            if (node != null && node.getType() == type && (!enabledOnly || node.isEnabled())) {
                out.add(node);
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- JSON

    /** 转成可直接写入 data/workflow_defs/<id>.json 的 Map（仍保留 Java 图的语义）。 */
    public Map<String, Object> toMap() {
        // LinkedHashMap：键按插入顺序输出（schema/id/name/nodes/edges），文件可读且 diff 稳定。
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("schema", schema);
        root.put("id", id);
        root.put("name", name);
        // 节点/边各自委托自己的 toMap()；null 项原样写 null（读回来时 fromMap 会报错，不静默吞）。
        List<Object> rawNodes = new ArrayList<>();
        for (WorkflowNode node : nodes) {
            rawNodes.add(node == null ? null : node.toMap());
        }
        root.put("nodes", rawNodes);
        List<Object> rawEdges = new ArrayList<>();
        for (WorkflowEdge edge : edges) {
            rawEdges.add(edge == null ? null : edge.toMap());
        }
        root.put("edges", rawEdges);
        return root;
    }

    /** 单行 JSON，往返后结构与参数保持一致。 */
    public String toJson() {
        return Json.stringify(toMap());
    }

    /**
     * 从 JSON 文本建图。调用方：load()（文件入口）、copy()（深拷贝）、界面导入。
     * 失败行为：空文本 / 解析失败 / 字段形状不对都抛中文 WorkflowException（不返回半张图）。
     */
    public static WorkflowGraph fromJson(String json) throws WorkflowException {
        if (json == null || json.isBlank()) {
            throw new WorkflowException("工作流 JSON 为空：无法加载节点图");
        }
        Map<String, Object> root;
        try {
            root = Json.asObject(Json.parse(json)); // 先 parse 成通用对象，再断言最外层必须是 JSON 对象
        } catch (RuntimeException e) {
            // Json 工具抛的是运行时异常；这里包成受检的 WorkflowException，统一本模块的错误出口。
            throw new WorkflowException("工作流 JSON 解析失败：" + e.getMessage(), e);
        }
        return fromMap(root);
    }

    /** 从已解析的 JSON Map 建图（schema、节点/边字段形状不对时抛中文 WorkflowException）。 */
    public static WorkflowGraph fromMap(Map<String, Object> root) throws WorkflowException {
        // ── 第 1 步：schema 门禁 ──
        // instanceof String schemaText 是 Java 16+ 模式匹配：判类型的同时完成强转和绑定变量。
        if (root == null) {
            throw new WorkflowException("工作流 JSON 内容为空（应为对象）");
        }
        Object schemaRaw = root.get("schema");
        if (!(schemaRaw instanceof String schemaText) || schemaText.isBlank()) {
            throw new WorkflowException("工作流缺少 schema：应为 " + SCHEMA);
        }
        if (!SCHEMA.equals(schemaText.trim())) { // trim 容忍首尾空格，但版本号必须逐字相等
            throw new WorkflowException("不支持的工作流 schema：" + schemaText + "（仅支持 " + SCHEMA + "）");
        }

        WorkflowGraph graph = new WorkflowGraph(text(root.get("id")), text(root.get("name")));
        graph.schema = SCHEMA; // 归一成常量（而不是沿用文件里的原文），保证内存中的图 schema 恒定

        // ── 第 2 步：解析 nodes 数组（必需字段）──
        Object nodesRaw = root.get("nodes");
        if (!(nodesRaw instanceof List<?> rawNodes)) {
            throw new WorkflowException("工作流缺少 nodes 数组：无法读取节点");
        }
        int index = 0; // 从 1 开始计数，报错时说「第 N 个节点」符合人的直觉
        for (Object item : rawNodes) {
            index++;
            if (!(item instanceof Map<?, ?>)) {
                throw new WorkflowException("第 " + index + " 个节点不是 JSON 对象");
            }
            Map<String, Object> raw = Json.asObject(item);
            String nodeId = text(raw.get("id"));
            String typeId = text(raw.get("type"));
            // enabled 缺省视为 true；写了就必须是布尔或 "true"/"false" 字符串，其它值报错而非猜。
            boolean enabled = true;
            Object enabledRaw = raw.get("enabled");
            if (enabledRaw != null) {
                if (enabledRaw instanceof Boolean b) {
                    enabled = b;
                } else if (enabledRaw instanceof String s
                    && (s.trim().equalsIgnoreCase("true") || s.trim().equalsIgnoreCase("false"))) {
                    enabled = Boolean.parseBoolean(s.trim()); // 容忍手写 JSON 把布尔写成字符串
                } else {
                    throw new WorkflowException("节点 " + (nodeId.isBlank() ? "（无 id）" : nodeId)
                        + " 的 enabled 应为 true/false，当前是：" + enabledRaw);
                }
            }
            // params 可选；给了就必须是对象。LinkedHashMap 复制一份，保持参数书写顺序。
            Map<String, Object> params = new LinkedHashMap<>();
            Object paramsRaw = raw.get("params");
            if (paramsRaw != null) {
                if (!(paramsRaw instanceof Map<?, ?>)) {
                    throw new WorkflowException("节点 " + nodeId + " 的 params 必须是 JSON 对象");
                }
                params.putAll(Json.asObject(paramsRaw));
            }
            // ofRawType：未知类型也先收下（type 枚举为 null），留给 WorkflowValidator 统一报中文错误。
            graph.nodes.add(WorkflowNode.ofRawType(nodeId, typeId, enabled, params));
        }

        // ── 第 3 步：解析 edges 数组（可选字段，第一版允许不写连线）──
        Object edgesRaw = root.get("edges");
        if (edgesRaw != null) {
            if (!(edgesRaw instanceof List<?> rawEdges)) {
                throw new WorkflowException("工作流的 edges 必须是数组");
            }
            index = 0;
            for (Object item : rawEdges) {
                index++;
                if (!(item instanceof Map<?, ?>)) {
                    throw new WorkflowException("第 " + index + " 条连线不是 JSON 对象");
                }
                Map<String, Object> raw = Json.asObject(item);
                // 四个字段都是「节点 id + 端口名」；缺失归一空串，由校验器报「连线缺少起点或终点」。
                graph.edges.add(new WorkflowEdge(
                    text(raw.get("fromNode")), text(raw.get("fromPort")),
                    text(raw.get("toNode")), text(raw.get("toPort"))));
            }
        }
        return graph;
    }

    /**
     * 从磁盘文件加载节点图（UTF-8）。调用方：Main#loadWorkflowGraph（模块 1 启动装配）。
     * 失败行为：路径为空 / IO 失败 / JSON 不合法都抛 WorkflowException，且消息里带上文件路径方便定位；
     * Main 接住后降级为 null + 告警（离线 Mock 演示不受影响）。
     */
    public static WorkflowGraph load(Path file) throws WorkflowException {
        if (file == null) {
            throw new WorkflowException("工作流文件路径为空");
        }
        String json;
        try {
            json = Files.readString(file, StandardCharsets.UTF_8); // NIO 一行读全文，显式指定 UTF-8 防平台乱码
        } catch (IOException e) {
            throw new WorkflowException("读取工作流文件失败：" + file + "（" + e.getMessage() + "）", e);
        }
        try {
            return fromJson(json);
        } catch (WorkflowException e) {
            // 再包一层只为把文件路径拼进消息（原始 cause 保留，堆栈可追）。
            throw new WorkflowException("加载工作流文件失败：" + file + "：" + e.getMessage(), e);
        }
    }

    /** JSON 往返复制，改副本不影响原图。 */
    public WorkflowGraph copy() throws WorkflowException {
        // toJson → fromJson 走一遍完整序列化：所有嵌套 Map/List 都是新建的，实现深拷贝；
        // 代价是要求图本身可合法序列化（脏图会在拷贝时暴露问题，也算一种自检）。
        return fromJson(toJson());
    }

    /** 把任意 JSON 值安全转成字符串：null → ""，其余 String.valueOf（数字/布尔也能兜住）。 */
    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}