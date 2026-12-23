package animlite.workflow;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一条显式连线（第一版仅作结构/端口类型/环校验与将来画布预留，编译按固定槽位自动连线）。
 */
public class WorkflowEdge {

    private String fromNode = "";
    private String fromPort = "";
    private String toNode = "";
    private String toPort = "";

    public WorkflowEdge() {
    }

    public WorkflowEdge(String fromNode, String fromPort, String toNode, String toPort) {
        this.fromNode = fromNode == null ? "" : fromNode.trim();
        this.fromPort = fromPort == null ? "" : fromPort.trim();
        this.toNode = toNode == null ? "" : toNode.trim();
        this.toPort = toPort == null ? "" : toPort.trim();
    }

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

    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("fromNode", fromNode);
        map.put("fromPort", fromPort);
        map.put("toNode", toNode);
        map.put("toPort", toPort);
        return map;
    }

    @Override
    public String toString() {
        return fromNode + "." + fromPort + " → " + toNode + "." + toPort;
    }
}
