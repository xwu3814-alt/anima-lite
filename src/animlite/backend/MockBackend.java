package animlite.backend;

import animlite.exception.BackendException;
import animlite.model.GenParams;
import animlite.util.Log;
import animlite.util.Placeholder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * ═══ 模块 6 · 出图后端 ═══
 *
 * 【一句话】离线后端：不依赖 ComfyUI/显卡/网络，用「轮询 N 次后成功」模拟出图，产出一张占位 PNG。
 * 【主流程位置】与 ComfyUIBackend 实现同一接口 ImageBackend；模块1 Main#createBackend 在
 *              连不上 ComfyUI 或 --offline 时选它；上游同样是模块5 TaskQueue#runTask。
 * 【课程知识点】接口多态（同一接口两种实现）、ConcurrentHashMap、AtomicInteger、模拟耗时/故障注入。
 * 【建议读法】submit()（登记任务）→ poll()（轮询计数，到次数写占位图）→ 内部类 Job。
 *
 * <p>离线后端：不依赖 ComfyUI / 显卡 / 网络。
 *
 * 用固定的「轮询 N 次后成功」模拟真实出图耗时，产物是一张占位 PNG。
 * 作用是让整条业务链路在没有模型的机器上也能跑通、能演示。</p>
 */
public class MockBackend implements ImageBackend {

    /** 一个模拟任务的档案：记住提示词/参数，以及已被轮询几次。 */
    private static final class Job {
        final String positive;
        final GenParams params;
        int polls; // 已轮询次数，达到 pollsBeforeDone 就「画完」

        Job(String positive, GenParams params) {
            this.positive = positive;
            this.params = params;
        }
    }

    private final Path outputDir;                              // 占位图输出目录
    private final Map<String, Job> jobs = new ConcurrentHashMap<>(); // 句柄 → 任务（工作线程并发读写）
    private final AtomicInteger seq = new AtomicInteger();     // 句柄编号计数器
    private final int pollsBeforeDone;                         // 轮询几次才算完成（模拟耗时）
    private final double failureRate;                          // 模拟失败概率（演示用 0）

    /** 便捷构造：默认轮询 2 次完成、从不失败。 */
    public MockBackend(Path outputDir) {
        this(outputDir, 2, 0.0);
    }

    /**
     * @param pollsBeforeDone 需要轮询几次才返回成功（模拟出图耗时）
     * @param failureRate     每次提交模拟失败的概率，0 表示从不失败（答辩演示用 0）
     */
    public MockBackend(Path outputDir, int pollsBeforeDone, double failureRate) {
        this.outputDir = outputDir;
        this.pollsBeforeDone = Math.max(1, pollsBeforeDone); // 至少 1 次，避免立刻完成
        this.failureRate = failureRate;
    }

    /** 后端显示名。 */
    @Override
    public String name() {
        return "Mock(离线占位)";
    }

    /** 离线后端永远「可用」（不需要网络）。 */
    @Override
    public boolean isAvailable() {
        return true;
    }

    /**
     * 提交：按 failureRate 概率模拟失败；否则登记一个 Job，返回 mock-N 句柄。
     * 离线模式忽略 LoRA（没有真实模型可挂）。
     */
    @Override
    public String submit(GenerationRequest request) throws BackendException {
        if (Math.random() < failureRate) {
            throw new BackendException("模拟故障：本次提交被丢弃"); // 故障注入，测试重试链路
        }
        if (!request.getLoras().isEmpty()) {
            Log.debug("离线模式忽略 %d 条 LoRA：%s", request.getLoras().size(), request.getLoras());
        }
        String handle = "mock-" + seq.incrementAndGet();
        jobs.put(handle, new Job(request.getPositive(), request.getParams()));
        Log.debug("Mock 收到任务 %s：%s", handle, request.getPositive());
        return handle;
    }

    /**
     * 轮询：每调一次 polls+1；未到次数返回 running，到了就写占位 PNG 并返回 success。
     * 这样 TaskQueue 的「提交→轮询→成功」链路在无显卡机器上也能完整走一遍。
     */
    @Override
    public TaskResult poll(String handle) throws BackendException {
        Job job = jobs.get(handle);
        if (job == null) {
            throw new BackendException("未知的任务句柄：" + handle);
        }
        job.polls++;
        if (job.polls < pollsBeforeDone) {
            return TaskResult.running(); // 还没「画完」
        }
        try {
            Files.createDirectories(outputDir);
            Path file = outputDir.resolve(handle + ".png");
            Files.write(file, Placeholder.pngBytes()); // 写内置占位图（模块2 Placeholder）
            jobs.remove(handle); // 完成即清理，避免内存累积
            return TaskResult.success(file.toAbsolutePath().toString());
        } catch (IOException e) {
            throw new BackendException("写占位图失败：" + outputDir, e);
        }
    }
}