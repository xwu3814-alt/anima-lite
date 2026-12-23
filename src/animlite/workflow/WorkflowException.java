package animlite.workflow;

/**
 * 工作流加载、校验、编译失败。message 一律是可直接展示给用户的中文说明。
 */
public class WorkflowException extends Exception {

    private static final long serialVersionUID = 1L;

    public WorkflowException(String message) {
        super(message);
    }

    public WorkflowException(String message, Throwable cause) {
        super(message, cause);
    }
}
