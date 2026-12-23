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
 * 离线后端：不依赖 ComfyUI / 显卡 / 网络。
 *
 * 用固定的「轮询 N 次后成功」模拟真实出图耗时，产物是一张占位 PNG。
 * 作用是让整条业务链路在没有模型的机器上也能跑通、能演示。
 */
public class MockBackend implements ImageBackend {

    private static final class Job {
        final String positive;
        final GenParams params;
        int polls;

        Job(String positive, GenParams params) {
            this.positive = positive;
            this.params = params;
        }
    }

    private final Path outputDir;
    private final Map<String, Job> jobs = new ConcurrentHashMap<>();
    private final AtomicInteger seq = new AtomicInteger();
    private final int pollsBeforeDone;
    private final double failureRate;

    public MockBackend(Path outputDir) {
        this(outputDir, 2, 0.0);
    }

    /**
     * @param pollsBeforeDone 需要轮询几次才返回成功（模拟出图耗时）
     * @param failureRate     每次提交模拟失败的概率，0 表示从不失败（答辩演示用 0）
     */
    public MockBackend(Path outputDir, int pollsBeforeDone, double failureRate) {
        this.outputDir = outputDir;
        this.pollsBeforeDone = Math.max(1, pollsBeforeDone);
        this.failureRate = failureRate;
    }

    @Override
    public String name() {
        return "Mock(离线占位)";
    }

    @Override
    public boolean isAvailable() {
        return true;
    }

    @Override
    public String submit(GenerationRequest request) throws BackendException {
        if (Math.random() < failureRate) {
            throw new BackendException("模拟故障：本次提交被丢弃");
        }
        if (!request.getLoras().isEmpty()) {
            Log.debug("离线模式忽略 %d 条 LoRA：%s", request.getLoras().size(), request.getLoras());
        }
        String handle = "mock-" + seq.incrementAndGet();
        jobs.put(handle, new Job(request.getPositive(), request.getParams()));
        Log.debug("Mock 收到任务 %s：%s", handle, request.getPositive());
        return handle;
    }

    @Override
    public TaskResult poll(String handle) throws BackendException {
        Job job = jobs.get(handle);
        if (job == null) {
            throw new BackendException("未知的任务句柄：" + handle);
        }
        job.polls++;
        if (job.polls < pollsBeforeDone) {
            return TaskResult.running();
        }
        try {
            Files.createDirectories(outputDir);
            Path file = outputDir.resolve(handle + ".png");
            Files.write(file, Placeholder.pngBytes());
            jobs.remove(handle);
            return TaskResult.success(file.toAbsolutePath().toString());
        } catch (IOException e) {
            throw new BackendException("写占位图失败：" + outputDir, e);
        }
    }
}
