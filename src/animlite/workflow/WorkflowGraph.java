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
 * 节点化工作流图（animlite.workflow.v1）。
 *
 * <p>注意：data/workflows/*.json 是 ComfyUI API 模板；这里是 data/workflow_defs/*.json
 * 的 Java 节点图，由 {@link WorkflowCompiler} 编译成 ComfyUI API JSON。两者不要混放。</p>
 */
public class WorkflowGraph {

    public static final String SCHEMA = "animlite.workflow.v1";

    private String id = "";
    private String name = "";
    private String schema = SCHEMA;
    private List<WorkflowNode> nodes = new ArrayList<>();
    private List<WorkflowEdge> edges = new ArrayList<>();

    public WorkflowGraph() {
    }

    public WorkflowGraph(String id, String name) {
        this.id = id == null ? "" : id;
        this.name = name == null ? "" : name;
    }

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

    public WorkflowNode addNode(WorkflowNode node) {
        nodes.add(node);
        return node;
    }

    public WorkflowEdge addEdge(WorkflowEdge edge) {
        edges.add(edge);
        return edge;
    }

    public WorkflowNode findNode(String id) {
        for (WorkflowNode node : nodes) {
            if (node != null && node.getId().equals(id)) {
                return node;
            }
        }
        return null;
    }

    /** 按类型筛选节点；enabledOnly=true 时只看启用的。 */
    public List<WorkflowNode> nodesOfType(NodeType type, boolean enabledOnly) {
        List<WorkflowNode> out = new ArrayList<>();
        for (WorkflowNode node : nodes) {
            if (node != null && node.getType() == type && (!enabledOnly || node.isEnabled())) {
                out.add(node);
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- JSON

    /** 转成可直接写入 data/workflow_defs/<id>.json 的 Map（仍保留 Java 图的语义）。 */
    public Map<String, Object> toMap() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("schema", schema);
        root.put("id", id);
        root.put("name", name);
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

    public static WorkflowGraph fromJson(String json) throws WorkflowException {
        if (json == null || json.isBlank()) {
            throw new WorkflowException("工作流 JSON 为空：无法加载节点图");
        }
        Map<String, Object> root;
        try {
            root = Json.asObject(Json.parse(json));
        } catch (RuntimeException e) {
            throw new WorkflowException("工作流 JSON 解析失败：" + e.getMessage(), e);
        }
        return fromMap(root);
    }

    /** 从已解析的 JSON Map 建图（schema、节点/边字段形状不对时抛中文 WorkflowException）。 */
    public static WorkflowGraph fromMap(Map<String, Object> root) throws WorkflowException {
        if (root == null) {
            throw new WorkflowException("工作流 JSON 内容为空（应为对象）");
        }
        Object schemaRaw = root.get("schema");
        if (!(schemaRaw instanceof String schemaText) || schemaText.isBlank()) {
            throw new WorkflowException("工作流缺少 schema：应为 " + SCHEMA);
        }
        if (!SCHEMA.equals(schemaText.trim())) {
            throw new WorkflowException("不支持的工作流 schema：" + schemaText + "（仅支持 " + SCHEMA + "）");
        }

        WorkflowGraph graph = new WorkflowGraph(text(root.get("id")), text(root.get("name")));
        graph.schema = SCHEMA;

        Object nodesRaw = root.get("nodes");
        if (!(nodesRaw instanceof List<?> rawNodes)) {
            throw new WorkflowException("工作流缺少 nodes 数组：无法读取节点");
        }
        int index = 0;
        for (Object item : rawNodes) {
            index++;
            if (!(item instanceof Map<?, ?>)) {
                throw new WorkflowException("第 " + index + " 个节点不是 JSON 对象");
            }
            Map<String, Object> raw = Json.asObject(item);
            String nodeId = text(raw.get("id"));
            String typeId = text(raw.get("type"));
            boolean enabled = true;
            Object enabledRaw = raw.get("enabled");
            if (enabledRaw != null) {
                if (enabledRaw instanceof Boolean b) {
                    enabled = b;
                } else if (enabledRaw instanceof String s
                    && (s.trim().equalsIgnoreCase("true") || s.trim().equalsIgnoreCase("false"))) {
                    enabled = Boolean.parseBoolean(s.trim());
                } else {
                    throw new WorkflowException("节点 " + (nodeId.isBlank() ? "（无 id）" : nodeId)
                        + " 的 enabled 应为 true/false，当前是：" + enabledRaw);
                }
            }
            Map<String, Object> params = new LinkedHashMap<>();
            Object paramsRaw = raw.get("params");
            if (paramsRaw != null) {
                if (!(paramsRaw instanceof Map<?, ?>)) {
                    throw new WorkflowException("节点 " + nodeId + " 的 params 必须是 JSON 对象");
                }
                params.putAll(Json.asObject(paramsRaw));
            }
            graph.nodes.add(WorkflowNode.ofRawType(nodeId, typeId, enabled, params));
        }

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
                graph.edges.add(new WorkflowEdge(
                    text(raw.get("fromNode")), text(raw.get("fromPort")),
                    text(raw.get("toNode")), text(raw.get("toPort"))));
            }
        }
        return graph;
    }

    public static WorkflowGraph load(Path file) throws WorkflowException {
        if (file == null) {
            throw new WorkflowException("工作流文件路径为空");
        }
        String json;
        try {
            json = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new WorkflowException("读取工作流文件失败：" + file + "（" + e.getMessage() + "）", e);
        }
        try {
            return fromJson(json);
        } catch (WorkflowException e) {
            throw new WorkflowException("加载工作流文件失败：" + file + "：" + e.getMessage(), e);
        }
    }

    /** JSON 往返复制，改副本不影响原图。 */
    public WorkflowGraph copy() throws WorkflowException {
        return fromJson(toJson());
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
