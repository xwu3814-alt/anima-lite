package animlite.backend;

/**
 * ═══ 模块 6 · 出图后端 ═══
 *
 * 【一句话】后端单次轮询的返回值：任务还没好 / 好了（带图路径）/ 失败了（带原因），
 *           四态状态机 + 不可变值对象。
 * 【主流程位置】生产方：模块 6 ComfyUIBackend#poll / MockBackend#poll 用静态工厂构造；
 *              消费方：模块 5 TaskQueue#awaitResult 靠 isFinal 退出轮询循环，
 *              #runTask 读 state/outputPath/message 决定写档案与重试。
 * 【课程知识点】enum 状态机、静态工厂方法（构造器私有，命名比 new 更达意）、不可变对象。
 * 【建议读法】State 枚举（四态）→ 四个静态工厂 → isFinal（轮询退出判据）→ getter/toString。
 *
 * <p>PENDING 与 RUNNING 的区别：PENDING = 后端还不认识这个轮询句柄（ComfyUI 的 /history
 * 里还没有它）；RUNNING = 已认识但还没画完。两者都不是终态，队列会继续轮询。</p>
 */
public final class TaskResult {

    /** 单次轮询的四态：两态「还没好」+ 两态终态。 */
    public enum State {
        PENDING,  // 还没开始：后端尚不认识该句柄（/history 查无此 id）
        RUNNING,  // 正在画：已认识但还没有产物
        SUCCESS,  // 终态：画完了，outputPath 有图
        FAILED    // 终态：失败，message 有原因
    }

    // ── 三字段构造后不可改：状态 + 产物路径 + 失败原因 ──
    private final State state;
    private final String outputPath; // 仅 SUCCESS 非 null
    private final String message;    // 仅 FAILED 非空，其余为 ""

    /** 私有构造：只允许下面四个静态工厂创建，保证「状态与字段搭配」永远合法。 */
    private TaskResult(State state, String outputPath, String message) {
        this.state = state;
        this.outputPath = outputPath;
        this.message = message;
    }

    /** 工厂：还没开始（/history 里查无此 id）。调用方：ComfyUIBackend#poll。 */
    public static TaskResult pending() {
        return new TaskResult(State.PENDING, null, "");
    }

    /** 工厂：正在画（有历史记录但还没图）。调用方：两个后端的 poll。 */
    public static TaskResult running() {
        return new TaskResult(State.RUNNING, null, "");
    }

    /** 工厂：成功，带上产物绝对路径。调用方：两个后端的 poll（下载/写盘完成后）。 */
    public static TaskResult success(String outputPath) {
        return new TaskResult(State.SUCCESS, outputPath, "");
    }

    /** 工厂：失败，带上中文原因。调用方：ComfyUIBackend#poll（status_str=error）。 */
    public static TaskResult failed(String message) {
        return new TaskResult(State.FAILED, null, message);
    }

    /** 当前状态（模块 5 TaskQueue#runTask 据此分流成功/重试）。 */
    public State getState() {
        return state;
    }

    /** 产物图片绝对路径；非 SUCCESS 时为 null。 */
    public String getOutputPath() {
        return outputPath;
    }

    /** 失败原因；非 FAILED 时为 ""。 */
    public String getMessage() {
        return message;
    }

    /**
     * 是否已经到终态（成功或失败），轮询循环据此退出。
     * 调用方：模块 5 TaskQueue#awaitResult——true 就返回，false 就睡 400ms 再问。
     */
    public boolean isFinal() {
        return state == State.SUCCESS || state == State.FAILED;
    }

    /** 日志/自检展示用：状态 +（图路径）+（:失败原因），空字段自动省略。 */
    @Override
    public String toString() {
        return state + (outputPath == null ? "" : "(" + outputPath + ")") + (message.isEmpty() ? "" : ":" + message);
    }
}