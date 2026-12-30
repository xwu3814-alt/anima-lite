package animlite.workflow;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ═══ 模块 7 · 节点工作流编译 ═══
 *
 * 【一句话】工作流校验器：编译前把图「体检」一遍——schema、节点 id 唯一、类型已知、
 *           起始/输出节点齐备、每类槽位不超一个、显式连线端口匹配且无环，任何一项不合格
 *           都抛中文 WorkflowException，绝不让坏图流到 ComfyUI。
 * 【主流程位置】上游：ComfyUIBackend（模块 6）提交前调 validate(graph, ctx)；
 *              界面保存图时调 validate(graph) 做纯结构检查；
 *              内部：结构自查后委托 WorkflowCompiler.resolveForValidation 试解析参数
 *              （数值范围/模型名等「值」层面的校验在编译器那边）。
 * 【课程知识点】EnumMap（枚举键专用 Map）、computeIfAbsent 惰性建列表、
 *              图的邻接表表示、DFS 三色标记法查环（白 0/灰 1/黑 2）、工具类私有构造。
 * 【建议读法】validateStructure()（主检查清单，从上往下）→ validateEdges()（连线四查）
 *              → dfs()（三色查环，答辩亮点）→ 两个 validate 重载（探针上下文的区别）。
 *
 * <p>工作流校验：schema、节点 id、未知类型、固定槽位数量、起始节点、输出 sink、显式 edges
 * 的端口类型与环；参数（数值范围、模型名、提示词等）由编译器按 CompileContext 解析后校验。</p>
 *
 * <p>第一版连线由类型自动决定；edges 可以为空，写了就做结构校验，不参与编译接线。</p>
 */
public final class WorkflowValidator {

    private WorkflowValidator() {
        // 私有构造：纯静态工具类，不允许实例化（同 Main 的惯例）。
    }

    /**
     * 只校验图本身：结构 + 节点 params（用默认上下文；模型名不要求，因为模型来自运行时扫描）。
     * 如果 img2img/upscale/adetailer 的图片或模型名只打算通过 CompileContext 提供，
     * 请用 {@link #validate(WorkflowGraph, CompileContext)}。
     */
    public static void validate(WorkflowGraph graph) throws WorkflowException {
        validateStructure(graph);
        // 探针上下文：塞三个假模型名骗过「模型名必填」检查——本入口只关心图和参数形状，
        // 真实模型名要等运行时本地扫描才知道，这里不该拦。
        CompileContext probe = new CompileContext()
            .setUnetName("(validate-unet)")
            .setClipName("(validate-clip)")
            .setVaeName("(validate-vae)");
        WorkflowCompiler.resolveForValidation(graph, probe);
    }

    /** 用真实运行时上下文做完整校验（模型名/图片名/denoise 等覆盖都会被考虑）。 */
    public static void validate(WorkflowGraph graph, CompileContext ctx) throws WorkflowException {
        validateStructure(graph);
        // ctx 为 null 时退化成空上下文（而不是 NPE）：模型名缺失会由编译器报中文错误。
        WorkflowCompiler.resolveForValidation(graph, ctx == null ? new CompileContext() : ctx);
    }

    /**
     * 结构校验主清单（包内可见，编译器也可复用）。按顺序检查：
     * schema → 节点非空/id 唯一/类型已知 → 恰好一个起始节点 → 每类槽位至多一个
     * → 正负提示词节点齐备 → 至少一个输出 sink → 连线合法性。
     * 任何一步失败立即抛异常终止（fail-fast，第一条错误就够用户改的了）。
     */
    static void validateStructure(WorkflowGraph graph) throws WorkflowException {
        // ── 第 1 步：图与 schema 基本门禁 ──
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

        // ── 第 2 步：逐节点查 id 与类型，顺手建 id→节点 索引（后面查连线两端要用）──
        // LinkedHashMap：保持节点定义顺序，报错列举时次序稳定。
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
            if (ids.containsKey(id)) { // 索引里已有同名 id = 重复
                throw new WorkflowException("节点 id 重复：" + id + "（每个节点的 id 必须唯一）");
            }
            ids.put(id, node);
            if (node.getType() == null) { // 枚举轨为 null = NodeType.find 没查到 = 未知类型
                String raw = node.getTypeId() == null || node.getTypeId().isBlank() ? "（空）" : node.getTypeId();
                throw new WorkflowException("未知节点类型：" + raw + "（节点 " + id + "）");
            }
        }

        // ── 第 3 步：把启用的节点按类型分桶 ──
        // EnumMap：键是枚举的专用 Map，内部按 ordinal 数组存储，比 HashMap 更快更省；
        // computeIfAbsent：该类型第一次出现才 new 列表，避免为 10 种类型各建空列表。
        Map<NodeType, List<WorkflowNode>> enabled = new EnumMap<>(NodeType.class);
        for (WorkflowNode node : nodes) {
            if (node.isEnabled()) { // 禁用的节点完全不参与校验（用户临时关掉的环节不算数）
                enabled.computeIfAbsent(node.getType(), key -> new ArrayList<>()).add(node);
            }
        }
        // 起始节点 = txt2img + img2img 两桶合并（二选一，但必须恰好一个）。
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

        // ── 第 4 步：固定槽位约束——除起始外每类型至多启用一个 ──
        // 第一版编译按「每类一个槽位」自动接线，同类多个无法确定谁接谁，干脆禁止。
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
        // ── 第 5 步：必需节点——正负提示词都得有（缺一个 ComfyUI 采样器就没条件输入）──
        for (NodeType promptType : List.of(NodeType.PROMPT_POSITIVE, NodeType.PROMPT_NEGATIVE)) {
            if (enabled.getOrDefault(promptType, List.of()).isEmpty()) {
                throw new WorkflowException("缺少启用的提示词节点：" + promptType.getId()
                    + "（" + promptType.getDisplayName() + "）");
            }
        }

        // ── 第 6 步：输出终点——preview/save 至少一个；只有 compare 不算（它还要接 SINK 才能落地）──
        int comfySinks = enabled.getOrDefault(NodeType.PREVIEW_IMAGE, List.of()).size()
            + enabled.getOrDefault(NodeType.SAVE_IMAGE, List.of()).size();
        if (comfySinks == 0) {
            if (!enabled.getOrDefault(NodeType.COMPARE_IMAGE, List.of()).isEmpty()) {
                // 特判给出更精准的提示：用户摆了 compare 却忘了接输出，是最常见的漏配。
                throw new WorkflowException("仅有 compare_image 不能出图：compare_image 的对比合成图还需要接到 "
                    + "preview_image 或 save_image 才能显示/保存");
            }
            throw new WorkflowException("没有启用的输出节点：请至少启用 preview_image（预览）或 save_image（保存）");
        }

        // ── 第 7 步：显式连线校验（可为空；写了就查存在性/端口/类型/环）──
        validateEdges(graph, ids);
    }

    /**
     * 连线四查：两端节点存在 → 输出端口存在 → 输入端口存在 → 端口类型一致；
     * 全部通过后建邻接表做 DFS 查环。ids 是上一步建好的 id→节点 索引。
     */
    private static void validateEdges(WorkflowGraph graph, Map<String, WorkflowNode> ids) throws WorkflowException {
        // ── 建邻接表：每个节点先挂一个空的出边列表（含无连线节点，DFS 才能遍历全图）──
        Map<String, List<String>> adjacency = new LinkedHashMap<>();
        for (String id : ids.keySet()) {
            adjacency.put(id, new ArrayList<>());
        }
        List<WorkflowEdge> edges = graph.getEdges();
        if (edges == null) {
            return; // 没有连线列表：第一版合法（编译自动接线），直接放行
        }
        // ── 逐条连线做四查，通过的记入邻接表 ──
        for (WorkflowEdge edge : edges) {
            if (edge == null) {
                throw new WorkflowException("工作流连线列表里存在空项");
            }
            String fromId = edge.getFromNode();
            String toId = edge.getToNode();
            if (fromId == null || fromId.isBlank() || toId == null || toId.isBlank()) {
                throw new WorkflowException("连线缺少起点或终点：" + edge);
            }
            // 查①②：两端节点必须存在（拿索引 O(1) 查）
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
            // 查③：起点必须真有这个输出端口（错误消息顺带列出可用端口，教用户怎么改）
            NodeType.Port outPort = fromType.findOutput(edge.getFromPort());
            if (outPort == null) {
                throw new WorkflowException("节点 " + fromId + "（" + fromType.getId() + "）没有输出端口 "
                    + portLabel(edge.getFromPort()) + "（可用：" + portNames(fromType.getOutputs()) + "）");
            }
            // 查④：终点必须真有这个输入端口
            NodeType.Port inPort = toType.findInput(edge.getToPort());
            if (inPort == null) {
                throw new WorkflowException("节点 " + toId + "（" + toType.getId() + "）没有输入端口 "
                    + portLabel(edge.getToPort()) + "（可用：" + portNames(toType.getInputs()) + "）");
            }
            // 查⑤：两端 PortType 必须相同——IMAGE 接 MODEL 这种「插错口」在这里拦下
            if (outPort.type() != inPort.type()) {
                throw new WorkflowException("连线端口类型不匹配：" + fromId + "." + outPort.name() + "（" + outPort.type()
                    + "）→ " + toId + "." + inPort.name() + "（" + inPort.type() + "）");
            }
            adjacency.get(fromId).add(toId); // 合法边入邻接表（只记节点级方向，查环不需要端口粒度）
        }

        // ── DFS 三色查环：color 缺省视为 0（白=未访问）；对每个白色节点起一次深搜 ──
        Map<String, Integer> color = new HashMap<>();
        List<String> path = new ArrayList<>(); // 当前递归路径（栈），发现环时用来截出环上的节点序列
        for (String id : adjacency.keySet()) {
            if (color.getOrDefault(id, 0) == 0) {
                dfs(id, adjacency, color, path);
            }
        }
    }

    /**
     * 三色标记 DFS：0=白（未访问）、1=灰（在当前递归路径上）、2=黑（已完成）。
     * 遇到灰色邻居 = 沿当前路径又走回了自己 = 有环；截出 path 中从该节点起的片段即是环。
     * 黑色邻居只是「别的路已探完」，不构成环——这是三色比简单 visited 布尔强的地方。
     */
    private static void dfs(String id, Map<String, List<String>> adjacency, Map<String, Integer> color,
                            List<String> path) throws WorkflowException {
        color.put(id, 1);   // 入栈染灰
        path.add(id);
        for (String next : adjacency.getOrDefault(id, List.of())) {
            int state = color.getOrDefault(next, 0);
            if (state == 0) {
                dfs(next, adjacency, color, path); // 白色：继续深入
            } else if (state == 1) {
                // 灰色：next 已在当前路径上 → 环。indexOf 找环起点，subList 截出环身，再补一个 next 闭合显示。
                int start = path.indexOf(next);
                List<String> cycle = new ArrayList<>(path.subList(start, path.size()));
                cycle.add(next);
                throw new WorkflowException("工作流连线存在环：" + String.join(" → ", cycle));
            }
            // state == 2（黑）：已完成的分支，跳过
        }
        path.remove(path.size() - 1); // 回溯：弹出栈顶（remove 尾元素 O(1)，等价 Deque.pop）
        color.put(id, 2);             // 出栈染黑：本节点及其后代都探完了
    }

    /** 把节点列表拼成「id(type)、id(type)」用于错误消息（让用户知道是哪几个节点撞了槽位）。 */
    private static String describe(List<WorkflowNode> nodes) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < nodes.size(); i++) {
            if (i > 0) {
                sb.append("、"); // 中文顿号分隔
            }
            WorkflowNode node = nodes.get(i);
            sb.append(node.getId()).append("(").append(node.getTypeId()).append(")");
        }
        return sb.toString();
    }

    /** 端口名展示：空/null 显示「（空）」，避免错误消息里出现悬空的「没有输出端口 」。 */
    private static String portLabel(String name) {
        return name == null || name.isBlank() ? "（空）" : name;
    }

    /** 把端口列表拼成逗号串（错误消息里列「可用端口」）；空列表显示「（无）」。 */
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