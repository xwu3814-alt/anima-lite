package animlite.model;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * ═══ 模块 3 · 数据模型与角色库 ═══
 *
 * 【一句话】一次出图任务的完整档案：身份三字段（任务号 / 角色 id / 创作摘要）不可变，
 *           状态与过程字段用 volatile 跨线程共享——工作线程写、界面线程读。
 * 【主流程位置】上游：模块 5 TaskQueue#submit 建档、#runTask 在工作线程里拨状态 / 记时间 / 写产物；
 *              下游：模块 11 TaskTableModel 每 400ms 读它刷新表格、模块 5 HistoryStore#append
 *              调 toJsonObject() 落盘 data/history.jsonl、#fromJson 读回（creative/sceneId 兼容）。
 * 【课程知识点】枚举带字段（State 中文标签）、volatile 可见性（无锁跨线程读）、
 *              状态机（QUEUED→RUNNING→SUCCESS/FAILED）、LinkedHashMap 保序序列化。
 * 【建议读法】State 枚举（状态机）→ volatile 字段区（为什么用 volatile）→ toJsonObject()（落盘格式）
 *              → durationMs() / toString()（展示助手）。
 *
 * <p>一次出图任务的完整记录：既在内存里跑队列，也负责写进历史文件。
 * 终态只有 SUCCESS / FAILED 两种，两种终态都会写历史（失败也留痕）。</p>
 */
public class TaskRecord {

    /**
     * 任务状态机：排队 -> 运行 -> 成功 / 失败。
     * QUEUED / RUNNING 是「在跑」，SUCCESS / FAILED 是终态（模块 5 TaskQueue#runningCount 据此计数）。
     * 每个枚举常量带一个中文标签，界面表格直接显示 getLabel()，落盘则用 name()（机器可读）。
     */
    public enum State {
        QUEUED("排队"),
        RUNNING("运行中"),
        SUCCESS("成功"),
        FAILED("失败");

        private final String label; // 中文展示名：与枚举名分离，改文案不动逻辑

        State(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }
    }

    // ── 身份三字段（final：建档后不变）──
    private final String taskId;   // 任务号 T001/T002…：模块 5 TaskQueue#submit 原子编号
    private final String cardId;   // 角色卡 id：追溯「这张图是哪个角色」
    /** 创作词摘要（场景/光照/动作等；旧版这里存的是场景 id，HistoryStore 读旧记录时做兼容）。 */
    private final String creative;

    // ── 过程字段（volatile：gen-worker 工作线程写、界面定时器线程读，保证可见性；单字段读写无需加锁）──
    private volatile State state = State.QUEUED; // 初始排队；runTask 拨 RUNNING，终态拨 SUCCESS/FAILED
    private volatile long startedAt;   // 开工时刻（epoch 毫秒）；0 = 还没开工
    private volatile long finishedAt;  // 终态时刻；0 = 还没结束
    private volatile String outputPath; // 产物图片路径；成功才有值
    private volatile String message = ""; // 错误消息；成功时清空，失败时存最后一次错误
    private volatile int attempt;      // 当前是第几次尝试（重试循环里递增，界面可显示）

    /**
     * 建档。调用方：模块 5 TaskQueue#submit（新任务）、HistoryStore#fromJson（读历史）。
     * creative 为 null 归一成空串；状态默认 QUEUED，时间戳默认 0。
     */
    public TaskRecord(String taskId, String cardId, String creative) {
        this.taskId = taskId;
        this.cardId = cardId;
        this.creative = creative == null ? "" : creative;
    }

    /** 琐碎 getter 一组（taskId / cardId / creative / state / startedAt / finishedAt / outputPath / message / attempt）：直接读字段。 */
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

    /** setMessage 特殊兜底：null 归一成空串，保证 toString / 落盘永远不出现 null 文本。 */
    public void setMessage(String message) {
        this.message = message == null ? "" : message;
    }

    public int getAttempt() {
        return attempt;
    }

    public void setAttempt(int attempt) {
        this.attempt = attempt;
    }

    /**
     * 耗时（毫秒）；未结束返回 0。
     * 调用方：模块 11 TaskTableModel（0 显示「-」）、模块 5 HistoryStore#sortedByDurationDesc 排序。
     * 起止任一为 0（没开工 / 没结束）都返回 0，避免算出负数或「从 1970 年到现在」的假耗时。
     */
    public long durationMs() {
        if (startedAt == 0 || finishedAt == 0) {
            return 0;
        }
        return finishedAt - startedAt;
    }

    /**
     * 序列化成落盘用的 Map（模块 5 HistoryStore#append 调 Json.stringify 写成一行 JSONL）。
     * LinkedHashMap 保序：字段顺序稳定，历史文件可读、可比对。
     * state 存枚举名 name()（如 SUCCESS）而非中文标签——机器可读，读回时 State.valueOf 还原；
     * durationMs 是算出来的冗余字段，方便直接看历史不用重算。
     */
    public Map<String, Object> toJsonObject() {
        Map<String, Object> map = new LinkedHashMap<>(); // 保序：落盘字段顺序 = 这里 put 的顺序
        map.put("taskId", taskId);
        map.put("cardId", cardId);
        map.put("creative", creative);
        map.put("state", state.name()); // 枚举名（非中文标签）：HistoryStore#fromJson 用 valueOf 还原
        map.put("attempt", attempt);
        map.put("startedAt", startedAt);
        map.put("finishedAt", finishedAt);
        map.put("durationMs", durationMs());
        map.put("outputPath", outputPath);
        map.put("message", message);
        return map;
    }

    /**
     * 控制台 / 自检打印用：「[状态] 任务号 角色 | 创作摘要 (-> 产物) (错误消息)」。
     * 产物 / 消息可选拼接：null / 空则省略对应段（三目控制）。
     */
    @Override
    public String toString() {
        return "[" + state.getLabel() + "] " + taskId + " " + cardId + " | " + creative
            + (outputPath == null ? "" : " -> " + outputPath)
            + (message.isEmpty() ? "" : " (" + message + ")");
    }
}
