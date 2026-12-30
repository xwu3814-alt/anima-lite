package animlite.exception;

/**
 * ═══ 模块 3 · 数据模型与角色库 ═══
 *
 * 【一句话】出图后端相关失败的受检异常：连不上、提交被拒、轮询超时、模型缺失等统一用它包装，
 *           上层（队列重试 / 入口装配）按同一类型接住处理。
 * 【主流程位置】抛出方：模块 6 ComfyUIBackend / MockBackend（submit / poll / 下载 / 模型校验）、
 *              模块 1 Main#createBackend（缺节点图）、模块 5 TaskQueue#awaitResult（轮询超时）；
 *              接住方：模块 5 TaskQueue#runTask 的重试循环（最多 3 次）、模块 1 Main#createBackend 的回退分支。
 * 【课程知识点】受检异常（extends Exception）、异常链（cause）、统一异常类型简化上层 catch。
 * 【建议读法】两个构造器 → 去模块 5 TaskQueue#runTask 看「接住 → 退避 → 重试 → 终态 FAILED」全链路。
 *
 * <p>出图后端相关异常：连不上、提交失败、轮询超时等统一用它包装。
 * 消息一律中文，可直接展示给用户；底层网络 / 解析异常通过 cause 保留。</p>
 */
public class BackendException extends Exception {

    private static final long serialVersionUID = 1L; // 序列化版本号：显式声明保证跨版本序列化兼容

    /** 只带中文消息的构造。调用方：模块 6 后端各失败点、模块 5 TaskQueue#awaitResult（超时）。 */
    public BackendException(String message) {
        super(message);
    }

    /**
     * 带原因的构造（异常链）：包装底层 IOException / InterruptedException / 解析异常等，
     * 保留原始异常供排错。调用方：模块 6 ComfyUIBackend#post / #get / #download 等。
     */
    public BackendException(String message, Throwable cause) {
        super(message, cause);
    }
}
