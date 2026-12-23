package animlite.model;

import java.util.LinkedHashMap;
import java.util.Map;

/** 一次出图任务的完整记录：既在内存里跑队列，也负责写进历史文件。 */
public class TaskRecord {

    /** 任务状态机：排队 -> 运行 -> 成功 / 失败。 */
    public enum State {
        QUEUED("排队"),
        RUNNING("运行中"),
        SUCCESS("成功"),
        FAILED("失败");

        private final String label;

        State(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }
    }

    private final String taskId;
    private final String cardId;
    /** 创作词摘要（场景/光照/动作等；旧版这里存的是场景 id，HistoryStore 读旧记录时做兼容）。 */
    private final String creative;
    private volatile State state = State.QUEUED;
    private volatile long startedAt;
    private volatile long finishedAt;
    private volatile String outputPath;
    private volatile String message = "";
    private volatile int attempt;

    public TaskRecord(String taskId, String cardId, String creative) {
        this.taskId = taskId;
        this.cardId = cardId;
        this.creative = creative == null ? "" : creative;
    }

    public String getTaskId() {
        return taskId;
    }

    public String getCardId() {
        return cardId;
    }

    public String getCreative() {
        return creative;
    }

    public State getState() {
        return state;
    }

    public void setState(State state) {
        this.state = state;
    }

    public long getStartedAt() {
        return startedAt;
    }

    public void setStartedAt(long startedAt) {
        this.startedAt = startedAt;
    }

    public long getFinishedAt() {
        return finishedAt;
    }

    public void setFinishedAt(long finishedAt) {
        this.finishedAt = finishedAt;
    }

    public String getOutputPath() {
        return outputPath;
    }

    public void setOutputPath(String outputPath) {
        this.outputPath = outputPath;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message == null ? "" : message;
    }

    public int getAttempt() {
        return attempt;
    }

    public void setAttempt(int attempt) {
        this.attempt = attempt;
    }

    /** 耗时（毫秒）；未结束返回 0。 */
    public long durationMs() {
        if (startedAt == 0 || finishedAt == 0) {
            return 0;
        }
        return finishedAt - startedAt;
    }

    public Map<String, Object> toJsonObject() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("taskId", taskId);
        map.put("cardId", cardId);
        map.put("creative", creative);
        map.put("state", state.name());
        map.put("attempt", attempt);
        map.put("startedAt", startedAt);
        map.put("finishedAt", finishedAt);
        map.put("durationMs", durationMs());
        map.put("outputPath", outputPath);
        map.put("message", message);
        return map;
    }

    @Override
    public String toString() {
        return "[" + state.getLabel() + "] " + taskId + " " + cardId + " | " + creative
            + (outputPath == null ? "" : " -> " + outputPath)
            + (message.isEmpty() ? "" : " (" + message + ")");
    }
}
