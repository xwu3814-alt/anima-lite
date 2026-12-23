package animlite.backend;

import animlite.exception.BackendException;

import java.util.List;

/**
 * 出图后端接口（多态的核心）。
 *
 * 上层服务只认这个接口，不知道背后是真实的 ComfyUI 还是离线 Mock：
 *   - ComfyUIBackend  真实调用 http://127.0.0.1:8188
 *   - MockBackend     不联网，直接产出一张占位图
 *
 * 新增后端（比如换成别的平台）只需要再写一个实现类，业务代码一行都不用改。
 */
public interface ImageBackend extends AutoCloseable {

    /** 后端名称，用于日志和菜单展示。 */
    String name();

    /** 当前是否可用（联网后端会做一次探测请求）。 */
    boolean isAvailable();

    /** 提交一次生成任务，返回后端句柄（ComfyUI 里就是 prompt_id）。 */
    String submit(GenerationRequest request) throws BackendException;

    /** 查询任务状态。提交后需要反复调用它，直到返回终态。 */
    TaskResult poll(String handle) throws BackendException;

    // ---- 下面三个是「可配置后端」才需要的，离线后端用默认空实现 ----

    /** 服务器上可选的工作流（GUI 用来填下拉框）。 */
    default List<String> availableWorkflows() {
        return List.of();
    }

    /** 切换工作流。 */
    default void selectWorkflow(String name) {
    }

    /** 服务器上可选的底模（checkpoint / unet 合并列表）。 */
    default List<String> availableModels() {
        return List.of();
    }

    /** 切换底模。 */
    default void selectModel(String name) {
    }

    /** 当前使用的底模名字。 */
    default String currentModel() {
        return "-";
    }

    /** 释放资源（HttpClient 之类）；默认什么都不用做。 */
    @Override
    default void close() {
    }
}
