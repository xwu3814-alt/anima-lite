package animlite.workflow;

/**
 * ═══ 模块 7 · 节点工作流编译 ═══
 *
 * 【一句话】本模块统一的受检异常：加载、校验、编译失败都抛它，message 一律是
 *           可直接展示给用户的中文说明。
 * 【主流程位置】抛出方：WorkflowGraph（解析）、WorkflowNode（参数读取）、NodeType#fromId、
 *              WorkflowValidator（结构校验）、WorkflowCompiler（编译）；
 *              接住方：Main#loadWorkflowGraph（模块 1，降级为告警）、ComfyUIBackend（模块 6，
 *              转成 BackendException 或界面错误提示）。
 * 【课程知识点】自定义受检异常（extends Exception 强制调用方处理）、异常链（cause 保留底层原因）、
 *              serialVersionUID 序列化版本号。
 * 【建议读法】两个构造器一眼看完；重点体会「受检」的意义——编译器逼着每个调用点写 catch 或 throws，
 *              工作流错误不可能被静默忽略。
 *
 * <p>工作流加载、校验、编译失败。message 一律是可直接展示给用户的中文说明。</p>
 */
public class WorkflowException extends Exception {

    // 序列化版本 UID：Exception 实现了 Serializable，显式声明避免类结构微调后反序列化失配。
    private static final long serialVersionUID = 1L;

    /** 只带中文消息的构造：绝大多数校验/解析错误用它（用户看得懂就够了）。 */
    public WorkflowException(String message) {
        super(message);
    }

    /** 带底层原因的构造：包装 IOException/RuntimeException 时用，cause 保留原始堆栈便于排查。 */
    public WorkflowException(String message, Throwable cause) {
        super(message, cause);
    }
}