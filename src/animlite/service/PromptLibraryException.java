package animlite.service;

/**
 * ═══ 模块 9 · 词库与润色 ═══
 *
 * 【一句话】提示词库的专用业务异常（非受检）：消息是可以直接展示给用户的中文原因。
 * 【主流程位置】由 PromptLibraryService 在校验失败/保存失败/恢复失败时抛出，
 *              上游 MainFrame（模块 11）的词库对话框 catch 后把 getMessage() 原样弹给用户；
 *              PromptLibrarySelfTest 的 expectFails 也专门断言这个类型和中文消息。
 * 【课程知识点】自定义异常、RuntimeException（非受检）vs 受检异常的取舍、
 *              异常链（cause 保留底层 IOException 便于排查）、serialVersionUID。
 * 【建议读法】两分钟看完：选 RuntimeException 是为了不逼着每个调用方写 throws——
 *              词库错误属于「用户输入/环境问题」，界面统一 catch 弹提示即可。
 *
 * <p>提示词库业务异常（非受检）：消息是可以直接展示给用户的中文原因。</p>
 */
public class PromptLibraryException extends RuntimeException {

    private static final long serialVersionUID = 1L; // 序列化版本号：异常可序列化，显式定版避免编译器自动生成值随编译变化

    /** 只带中文消息（校验失败等「用户能自己改好」的错误）。 */
    public PromptLibraryException(String message) {
        super(message);
    }

    /** 带底层原因（IO 失败等）：中文消息给用户看，cause 留给日志/调试追根因。 */
    public PromptLibraryException(String message, Throwable cause) {
        super(message, cause);
    }
}