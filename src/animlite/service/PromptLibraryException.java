package animlite.service;

/**
 * 提示词库业务异常（非受检）：消息是可以直接展示给用户的中文原因。
 */
public class PromptLibraryException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public PromptLibraryException(String message) {
        super(message);
    }

    public PromptLibraryException(String message, Throwable cause) {
        super(message, cause);
    }
}
