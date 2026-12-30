package animlite.backend;

import animlite.exception.BackendException;

import java.util.List;

/**
 * ═══ 模块 6 · 出图后端 ═══
 *
 * 【一句话】出图后端的统一契约（多态的核心）：submit 提交拿轮询句柄、poll 查状态、
 *           isAvailable 探活，外加一组「可配置后端」才需要的默认方法。
 * 【主流程位置】上游：模块 5 TaskQueue#runTask 调 submit/poll 真正出图，
 *              模块 1 Main#createBackend 选实现并探活，模块 11 MainFrame#refreshBackendOptions
 *              与下拉框监听、ConsoleMenu#showBackendInfo 读名称/列表/可用性；
 *              下游：两个实现——ComfyUIBackend（真实 HTTP 出图）/ MockBackend（离线占位图）。
 * 【课程知识点】接口多态（上层只认接口）、default 默认方法（Java 8+，离线后端免实现）、
 *              AutoCloseable + try-with-resources、受检异常 BackendException 作统一失败通道。
 * 【建议读法】先读四个核心方法（name/isAvailable/submit/poll），再读默认方法组，
 *              最后按 ComfyUIBackend → MockBackend 的顺序读两个实现。
 *
 * <p>模块小引：出图这件事有两种完全不同的做法——联网调 ComfyUI 画真图，或离线写一张
 * 占位 PNG。本模块把两者收敛到同一个接口后面：上层队列只懂「submit 返回轮询句柄、
 * poll 返回 TaskResult」，不知道也不关心背后是 HTTP 还是本地文件。于是无显卡/断网的
 * 机房能演示整条链路，连上 ComfyUI 就真出图，业务代码一行不改。输入是 GenerationRequest
 * （订单），输出是 TaskResult（状态 + 图路径）。新增后端（比如换成别的平台）只需要
 * 再写一个实现类，业务代码一行都不用改。</p>
 *
 * <p>实现约定：
 *   - ComfyUIBackend  真实调用 http://127.0.0.1:8188
 *   - MockBackend     不联网，直接产出一张占位图
 * 失败统一抛 BackendException（模块 3），由模块 5 TaskQueue 的重试循环接住。</p>
 */
public interface ImageBackend extends AutoCloseable {

    /**
     * 后端名称，用于日志和菜单展示。
     * 调用方：模块 1 Main#main 的 Log.info、模块 11 ConsoleMenu#showBackendInfo。
     * 纯展示，无失败行为。
     */
    String name();

    /**
     * 当前是否可用。联网后端会做一次探测请求（ComfyUIBackend 探 /system_stats），
     * MockBackend 恒 true。调用方：模块 1 Main#createBackend 据此决定回退 Mock。
     * 约定不抛异常：探测失败返回 false。
     */
    boolean isAvailable();

    /**
     * 提交一次生成任务，返回轮询句柄（ComfyUI 里就是 prompt_id，Mock 里是 mock-N）。
     * 调用方：模块 5 TaskQueue#runTask（工作线程里调，失败由其重试循环接住）。
     * @param request 出图订单（正/负提示词 + 参数 + LoRA）
     * @return 轮询句柄，交给 poll 反复查询直到终态
     * @throws BackendException 连不上/被拒绝/模型缺失等任何提交失败
     */
    String submit(GenerationRequest request) throws BackendException;

    /**
     * 查询一次任务状态。提交后需要反复调用它（模块 5 TaskQueue#awaitResult 每 400ms 一次），
     * 直到返回终态（TaskResult#isFinal）。
     * @param handle submit 返回的轮询句柄
     * @throws BackendException 网络失败/响应解析失败/未知句柄等
     */
    TaskResult poll(String handle) throws BackendException;

    // ──── 以下为「可配置后端」才需要的可选方法，离线后端用默认空实现 ────

    /**
     * 服务器上可选的工作流（GUI 用来填下拉框）。
     * 调用方：模块 11 MainFrame#refreshBackendOptions；默认空列表 = 离线后端无可选项。
     */
    default List<String> availableWorkflows() {
        return List.of();
    }

    /**
     * 切换工作流。调用方：模块 11 MainFrame 的 workflowBox 监听。
     * 默认空实现：离线后端没有工作流概念，静默忽略。
     */
    default void selectWorkflow(String name) {
    }

    /**
     * 服务器上可选的底模（checkpoint / unet 合并列表）。
     * 调用方：模块 11 MainFrame#refreshBackendOptions；默认空列表。
     */
    default List<String> availableModels() {
        return List.of();
    }

    /**
     * 切换底模。调用方：模块 1 Main#createBackend（--ckpt=）、模块 11 MainFrame 的 modelBox 监听。
     * 默认空实现：离线后端不关心模型。
     */
    default void selectModel(String name) {
    }

    /** 当前使用的底模名字（GUI 展示/回填下拉框用）；默认 "-" 表示无。 */
    default String currentModel() {
        return "-";
    }

    /**
     * 释放资源（HttpClient 之类）；默认什么都不用做。
     * 继承 AutoCloseable：模块 1 Main#main 用 try-with-resources 自动调。
     */
    @Override
    default void close() {
    }
}