package animlite.exception;

/** 出图后端相关异常：连不上、提交失败、轮询超时等统一用它包装。 */
public class BackendException extends Exception {

    private static final long serialVersionUID = 1L;

    public BackendException(String message) {
        super(message);
    }

    public BackendException(String message, Throwable cause) {
        super(message, cause);
    }
}
