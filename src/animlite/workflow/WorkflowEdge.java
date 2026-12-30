package animlite.workflow;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * ═══ 模块 7 · 节点工作流编译 ═══
 *
 * 【一句话】一条显式连线：从「某节点的某输出端口」指向「另一节点的某输入端口」，
 *           四个字符串就是它的全部数据。
 * 【主流程位置】上游：WorkflowGraph#fromMap 解析 edges 数组时创建、界面画布连线时创建；
 *              下游：WorkflowValidator#validateEdges 校验两端存在性/端口类型/无环。
 *              注意：第一版编译器按固定槽位自动接线，本类暂不参与实际编译，属画布功能预留。
 * 【课程知识点】值对象建模（四元组）、null 归一化防御、toString 用于错误消息拼接。
 * 【建议读法】看四个字段 + 全参构造即可，其余是标准 getter/setter 和 toMap；
 *              真正的逻辑在校验器那边（validateEdges / dfs 查环）。
 *
 * <p>一条显式连线（第一版仅作结构/端口类型/环校验与将来画布预留，编译按固定槽位自动连线）。</p>
 */
public class WorkflowEdge {

    // 四元组：起点节点 id + 起点输出端口名 → 终点节点 id + 终点输入端口名。
    // 全部用字符串而非对象引用：JSON 里就是这么存的，解引用（找节点/查端口）交给校验器做。
    private String fromNode = "";
    private String fromPort = "";
    private String toNode = "";
    private String toPort = "";

    /** 无参构造：给 JSON 反序列化/先建后填的场景。 */
    public WorkflowEdge() {
    }

    /** 全参构造：四个字段统一 null → ""、去首尾空格（脏输入不炸，留给校验器报「缺少起点或终点」）。 */
    public WorkflowEdge(String fromNode, String fromPort, String toNode, String toPort) {
        this.fromNode = fromNode == null ? "" : fromNode.trim();
        this.fromPort = fromPort == null ? "" : fromPort.trim();
        this.toNode = toNode == null ? "" : toNode.trim();
        this.toPort = toPort == null ? "" : toPort.trim();
    }

    // ── 四个字段的 getter/setter 一组：约定同构造——null 归一成 ""，写入前 trim。──

    public String getFromNode() {
        return fromNode;
    }

    public void setFromNode(String fromNode) {
        this.fromNode = fromNode == null ? "" : fromNode.trim();
    }

    public String getFromPort() {
        return fromPort;
    }

    public void setFromPort(String fromPort) {
        this.fromPort = fromPort == null ? "" : fromPort.trim();
    }

    public String getToNode() {
        return toNode;
    }

    public void setToNode(String toNode) {
        this.toNode = toNode == null ? "" : toNode.trim();
    }

    public String getToPort() {
        return toPort;
    }

    public void setToPort(String toPort) {
        this.toPort = toPort == null ? "" : toPort.trim();
    }

    /** 序列化成 JSON Map（键序固定 fromNode/fromPort/toNode/toPort），WorkflowGraph#toMap 逐边调用。 */
    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("fromNode", fromNode);
        map.put("fromPort", fromPort);
        map.put("toNode", toNode);
        map.put("toPort", toPort);
        return map;
    }

    /** 人类可读形式「a.image → b.image」：校验器的中文错误消息直接拼它，用户一眼看懂哪条线出错。 */
    @Override
    public String toString() {
        return fromNode + "." + fromPort + " → " + toNode + "." + toPort;
    }
}