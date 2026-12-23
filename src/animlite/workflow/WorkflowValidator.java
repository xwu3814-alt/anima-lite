package animlite.workflow;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工作流校验：schema、节点 id、未知类型、固定槽位数量、起始节点、输出 sink、显式 edges
 * 的端口类型与环；参数（数值范围、模型名、提示词等）由编译器按 CompileContext 解析后校验。
 *
 * <p>第一版连线由类型自动决定；edges 可以为空，写了就做结构校验，不参与编译接线。</p>
 */
public final class WorkflowValidator {

    private WorkflowValidator() {
    }

    /**
     * 只校验图本身：结构 + 节点 params（用默认上下文；模型名不要求，因为模型来自运行时扫描）。
     * 如果 img2img/upscale/adetailer 的图片或模型名只打算通过 CompileContext 提供，
     * 请用 {@link #validate(WorkflowGraph, CompileContext)}。
     */
    public static void validate(WorkflowGraph graph) throws WorkflowException {
        validateStructure(graph);
        CompileContext probe = new CompileContext()
            .setUnetName("(validate-unet)")
            .setClipName("(validate-clip)")
            .setVaeName("(validate-vae)");
        WorkflowCompiler.resolveForValidation(graph, probe);
    }

    /** 用真实运行时上下文做完整校验（模型名/图片名/denoise 等覆盖都会被考虑）。 */
    public static void validate(WorkflowGraph graph, CompileContext ctx) throws WorkflowException {
        validateStructure(graph);
        WorkflowCompiler.resolveForValidation(graph, ctx == null ? new CompileContext() : ctx);
    }

    static void validateStructure(WorkflowGraph graph) throws WorkflowException {
        if (graph == null) {
            throw new WorkflowException("工作流为空（graph 为 null）");
        }
        if (!WorkflowGraph.SCHEMA.equals(graph.getSchema())) {
            throw new WorkflowException("不支持的工作流 schema：" + graph.getSchema()
                + "（仅支持 " + WorkflowGraph.SCHEMA + "）");
        }
        List<WorkflowNode> nodes = graph.getNodes();
        if (nodes == null || nodes.isEmpty()) {
            throw new WorkflowException("工作流没有任何节点：至少需要一个起始节点（txt2img / img2img）和输出节点");
        }

        Map<String, WorkflowNode> ids = new LinkedHashMap<>();
        for (int i = 0; i < nodes.size(); i++) {
            WorkflowNode node = nodes.get(i);
            if (node == null) {
                throw new WorkflowException("第 " + (i + 1) + " 个节点为空");
            }
            String id = node.getId();
            if (id == null || id.isBlank()) {
                throw new WorkflowException("存在缺少 id 的节点（位置 " + (i + 1) + "）：每个节点都必须有唯一 id");
            }
            if (ids.containsKey(id)) {
                throw new WorkflowException("节点 id 重复：" + id + "（每个节点的 id 必须唯一）");
            }
            ids.put(id, node);
            if (node.getType() == null) {
                String raw = node.getTypeId() == null || node.getTypeId().isBlank() ? "（空）" : node.getTypeId();
                throw new WorkflowException("未知节点类型：" + raw + "（节点 " + id + "）");
            }
        }

        Map<NodeType, List<WorkflowNode>> enabled = new EnumMap<>(NodeType.class);
        for (WorkflowNode node : nodes) {
            if (node.isEnabled()) {
                enabled.computeIfAbsent(node.getType(), key -> new ArrayList<>()).add(node);
            }
        }
        List<WorkflowNode> starters = new ArrayList<>();
        starters.addAll(enabled.getOrDefault(NodeType.TXT2IMG, List.of()));
        starters.addAll(enabled.getOrDefault(NodeType.IMG2IMG, List.of()));
        if (starters.isEmpty()) {
            throw new WorkflowException("缺少起始节点：请启用一个 txt2img（文生图）或 img2img（图生图）节点");
        }
        if (starters.size() > 1) {
            throw new WorkflowException("第一版只允许启用一个起始节点（txt2img 或 img2img），当前启用了 "
                + starters.size() + " 个：" + describe(starters));
        }

        for (NodeType type : NodeType.values()) {
            if (type == NodeType.TXT2IMG || type == NodeType.IMG2IMG) {
                continue; // 起始节点已合并检查
            }
            List<WorkflowNode> list = enabled.getOrDefault(type, List.of());
            if (list.size() > 1) {
                throw new WorkflowException("第一版固定槽位只允许启用一个 " + type.getId() + " 节点，当前启用了 "
                    + list.size() + " 个：" + describe(list));
            }
        }
        for (NodeType promptType : List.of(NodeType.PROMPT_POSITIVE, NodeType.PROMPT_NEGATIVE)) {
            if (enabled.getOrDefault(promptType, List.of()).isEmpty()) {
                throw new WorkflowException("缺少启用的提示词节点：" + promptType.getId()
                    + "（" + promptType.getDisplayName() + "）");
            }
        }

        int comfySinks = enabled.getOrDefault(NodeType.PREVIEW_IMAGE, List.of()).size()
            + enabled.getOrDefault(NodeType.SAVE_IMAGE, List.of()).size();
        if (comfySinks == 0) {
            if (!enabled.getOrDefault(NodeType.COMPARE_IMAGE, List.of()).isEmpty()) {
                throw new WorkflowException("仅有 compare_image 不能出图：compare_image 的对比合成图还需要接到 "
                    + "preview_image 或 save_image 才能显示/保存");
            }
            throw new WorkflowException("没有启用的输出节点：请至少启用 preview_image（预览）或 save_image（保存）");
        }

        validateEdges(graph, ids);
    }

    private static void validateEdges(WorkflowGraph graph, Map<String, WorkflowNode> ids) throws WorkflowException {
        Map<String, List<String>> adjacency = new LinkedHashMap<>();
        for (String id : ids.keySet()) {
            adjacency.put(id, new ArrayList<>());
        }
        List<WorkflowEdge> edges = graph.getEdges();
        if (edges == null) {
            return;
        }
        for (WorkflowEdge edge : edges) {
            if (edge == null) {
                throw new WorkflowException("工作流连线列表里存在空项");
            }
            String fromId = edge.getFromNode();
            String toId = edge.getToNode();
            if (fromId == null || fromId.isBlank() || toId == null || toId.isBlank()) {
                throw new WorkflowException("连线缺少起点或终点：" + edge);
            }
            WorkflowNode from = ids.get(fromId);
            if (from == null) {
                throw new WorkflowException("连线引用了不存在的起点节点：" + fromId + "（" + edge + "）");
            }
            WorkflowNode to = ids.get(toId);
            if (to == null) {
                throw new WorkflowException("连线引用了不存在的终点节点：" + toId + "（" + edge + "）");
            }
            NodeType fromType = from.getType();
            NodeType toType = to.getType();
            NodeType.Port outPort = fromType.findOutput(edge.getFromPort());
            if (outPort == null) {
                throw new WorkflowException("节点 " + fromId + "（" + fromType.getId() + "）没有输出端口 "
                    + portLabel(edge.getFromPort()) + "（可用：" + portNames(fromType.getOutputs()) + "）");
            }
            NodeType.Port inPort = toType.findInput(edge.getToPort());
            if (inPort == null) {
                throw new WorkflowException("节点 " + toId + "（" + toType.getId() + "）没有输入端口 "
                    + portLabel(edge.getToPort()) + "（可用：" + portNames(toType.getInputs()) + "）");
            }
            if (outPort.type() != inPort.type()) {
                throw new WorkflowException("连线端口类型不匹配：" + fromId + "." + outPort.name() + "（" + outPort.type()
                    + "）→ " + toId + "." + inPort.name() + "（" + inPort.type() + "）");
            }
            adjacency.get(fromId).add(toId);
        }

        Map<String, Integer> color = new HashMap<>();
        List<String> path = new ArrayList<>();
        for (String id : adjacency.keySet()) {
            if (color.getOrDefault(id, 0) == 0) {
                dfs(id, adjacency, color, path);
            }
        }
    }

    private static void dfs(String id, Map<String, List<String>> adjacency, Map<String, Integer> color,
                            List<String> path) throws WorkflowException {
        color.put(id, 1);
        path.add(id);
        for (String next : adjacency.getOrDefault(id, List.of())) {
            int state = color.getOrDefault(next, 0);
            if (state == 0) {
                dfs(next, adjacency, color, path);
            } else if (state == 1) {
                int start = path.indexOf(next);
                List<String> cycle = new ArrayList<>(path.subList(start, path.size()));
                cycle.add(next);
                throw new WorkflowException("工作流连线存在环：" + String.join(" → ", cycle));
            }
        }
        path.remove(path.size() - 1);
        color.put(id, 2);
    }

    private static String describe(List<WorkflowNode> nodes) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < nodes.size(); i++) {
            if (i > 0) {
                sb.append("、");
            }
            WorkflowNode node = nodes.get(i);
            sb.append(node.getId()).append("(").append(node.getTypeId()).append(")");
        }
        return sb.toString();
    }

    private static String portLabel(String name) {
        return name == null || name.isBlank() ? "（空）" : name;
    }

    private static String portNames(List<NodeType.Port> ports) {
        if (ports.isEmpty()) {
            return "（无）";
        }
        StringBuilder sb = new StringBuilder();
        for (NodeType.Port port : ports) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(port.name());
        }
        return sb.toString();
    }
}
