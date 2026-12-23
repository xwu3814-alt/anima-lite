package animlite.backend;

/** 后端单次轮询的返回值：任务还没好 / 好了（带图路径） / 失败了（带原因）。 */
public final class TaskResult {

    public enum State {
        PENDING,
        RUNNING,
        SUCCESS,
        FAILED
    }

    private final State state;
    private final String outputPath;
    private final String message;

    private TaskResult(State state, String outputPath, String message) {
        this.state = state;
        this.outputPath = outputPath;
        this.message = message;
    }

    public static TaskResult pending() {
        return new TaskResult(State.PENDING, null, "");
    }

    public static TaskResult running() {
        return new TaskResult(State.RUNNING, null, "");
    }

    public static TaskResult success(String outputPath) {
        return new TaskResult(State.SUCCESS, outputPath, "");
    }

    public static TaskResult failed(String message) {
        return new TaskResult(State.FAILED, null, message);
    }

    public State getState() {
        return state;
    }

    public String getOutputPath() {
        return outputPath;
    }

    public String getMessage() {
        return message;
    }

    /** 是否已经到终态（成功或失败），轮询循环据此退出。 */
    public boolean isFinal() {
        return state == State.SUCCESS || state == State.FAILED;
    }

    @Override
    public String toString() {
        return state + (outputPath == null ? "" : "(" + outputPath + ")") + (message.isEmpty() ? "" : ":" + message);
    }
}
