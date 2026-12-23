package animlite.model;

import animlite.util.Json;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Anima 采集任务（GET /api/collect/tasks/{id} 的响应）的只读 DTO。
 *
 * 状态：pending → running → done（可能还在 distill）→ awaiting_confirmation
 *       → deployed_tentative（暂时落库）；失败/驳回：failed / rejected。
 */
public class CollectTask {

    private final String taskId;
    private final String character;
    private final String series;
    private final String status;
    private final String error;
    private final String progressText;
    private final int confirmed;
    private final int tentative;
    private final int blank;
    private final int conflicts;
    private final List<String> tentativeItems;
    private final List<String> conflictItems;
    private final List<String> draftFiles;
    private final boolean awaitingConfirmation;
    private final boolean deployedTentative;

    private CollectTask(String taskId, String character, String series, String status, String error,
                        String progressText, int confirmed, int tentative, int blank, int conflicts,
                        List<String> tentativeItems, List<String> conflictItems, List<String> draftFiles,
                        boolean awaitingConfirmation, boolean deployedTentative) {
        this.taskId = taskId;
        this.character = character;
        this.series = series;
        this.status = status;
        this.error = error;
        this.progressText = progressText;
        this.confirmed = confirmed;
        this.tentative = tentative;
        this.blank = blank;
        this.conflicts = conflicts;
        this.tentativeItems = tentativeItems;
        this.conflictItems = conflictItems;
        this.draftFiles = draftFiles;
        this.awaitingConfirmation = awaitingConfirmation;
        this.deployedTentative = deployedTentative;
    }

    /** 从任务详情响应构造；字段缺失时给安全默认值，不让 UI 崩。 */
    public static CollectTask fromDetail(Map<String, Object> detail) {
        Map<String, Object> task = detail.get("task") instanceof Map<?, ?>
            ? Json.asObject(detail.get("task")) : Map.of();
        Map<String, Object> results = task.get("results") instanceof Map<?, ?>
            ? Json.asObject(task.get("results")) : Map.of();
        Map<String, Object> verify = detail.get("verify_report") instanceof Map<?, ?>
            ? Json.asObject(detail.get("verify_report")) : Map.of();

        String id = Json.string(task, "id", Json.string(task, "taskId", ""));
        String character = Json.string(task, "character", "");
        String series = Json.string(task, "series", "");
        String status = Json.string(task, "status", "");
        String error = Json.string(results, "error", Json.string(task, "error", ""));
        String progress = progressText(task.get("progress"));

        Map<String, Object> summary = verify.get("quality_summary") instanceof Map<?, ?>
            ? Json.asObject(verify.get("quality_summary")) : Map.of();
        int confirmed = Json.integer(summary, "confirmed", 0);
        int tentativeCount = Json.integer(summary, "tentative", 0);
        int blank = Json.integer(summary, "blank", 0);
        int conflictCount = Json.integer(summary, "conflicts", 0);
        if (summary.isEmpty() && verify.get("summary") instanceof Map<?, ?>) {
            Map<String, Object> s2 = Json.asObject(verify.get("summary"));
            confirmed = Json.integer(s2, "confirmed", 0);
            tentativeCount = Json.integer(s2, "tentative", 0);
            blank = Json.integer(s2, "blank", 0);
            conflictCount = Json.integer(s2, "conflicts", 0);
        }

        List<String> tentativeItems = Json.asStringList(verify.get("tentative_items"));
        List<String> conflictItems = Json.asStringList(verify.get("conflicts"));
        List<String> draftFiles = Json.asStringList(detail.get("draft_files"));

        CollectTask result = new CollectTask(id, character, series, status, error, progress,
            confirmed, tentativeCount, blank, conflictCount,
            Collections.unmodifiableList(tentativeItems),
            Collections.unmodifiableList(conflictItems),
            Collections.unmodifiableList(draftFiles),
            "awaiting_confirmation".equals(status),
            "deployed_tentative".equals(status) || "finalized".equals(status));
        return result;
    }

    private static String progressText(Object progressRaw) {
        if (!(progressRaw instanceof Map<?, ?>)) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, Object> e : Json.asObject(progressRaw).entrySet()) {
            parts.add(e.getKey() + "=" + e.getValue());
        }
        return String.join(" · ", parts);
    }

    public String getTaskId() { return taskId; }
    public String getCharacter() { return character; }
    public String getSeries() { return series; }
    public String getStatus() { return status; }
    public String getError() { return error; }
    public String getProgressText() { return progressText; }
    public int getConfirmed() { return confirmed; }
    public int getTentative() { return tentative; }
    public int getBlank() { return blank; }
    public int getConflicts() { return conflicts; }
    public List<String> getTentativeItems() { return tentativeItems; }
    public List<String> getConflictItems() { return conflictItems; }
    public List<String> getDraftFiles() { return draftFiles; }
    public boolean isAwaitingConfirmation() { return awaitingConfirmation; }
    public boolean isDeployedTentative() { return deployedTentative; }

    public boolean isTerminal() {
        return awaitingConfirmation || deployedTentative || "failed".equals(status)
            || "rejected".equals(status) || "finalized".equals(status);
    }

    /** 界面上的一行人话状态。 */
    public String getStatusLabel() {
        switch (status == null ? "" : status) {
            case "pending": return "排队中";
            case "running": return "采集中（四源并行）";
            case "done": return "采集中（等待提炼 / 验证）";
            case "awaiting_confirmation": return "待审阅：可以确认入库";
            case "deployed_tentative": return "已入库（暂时，可回改）";
            case "finalized": return "已正式入库";
            case "failed": return "失败";
            case "rejected": return "已驳回";
            default: return status == null || status.isBlank() ? "未知" : status;
        }
    }

    @Override
    public String toString() {
        return "CollectTask{" + taskId + " " + character + " " + status + "}";
    }
}
