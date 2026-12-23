package animlite.service;

import animlite.backend.GenerationRequest;
import animlite.backend.ImageBackend;
import animlite.backend.TaskResult;
import animlite.exception.BackendException;
import animlite.model.TaskRecord;
import animlite.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 任务队列：提交 -> 线程池执行 -> 轮询后端 -> 写历史。
 *
 * 多线程要点：
 *   - 主线程（菜单/界面）只负责 submit，立刻返回任务号，不卡界面
 *   - 真正的提交与轮询跑在工作线程里
 *   - 共享状态用 ConcurrentHashMap / volatile，避免加锁写错
 */
public class TaskQueue implements AutoCloseable {

    private final ImageBackend backend;
    private final HistoryStore history;
    private final ExecutorService pool;
    private final Map<String, TaskRecord> records = new ConcurrentHashMap<>();
    private final Deque<String> order = new ConcurrentLinkedDeque<>();
    private final AtomicInteger seq = new AtomicInteger();

    private final int maxAttempts = 3;
    private final int maxPolls = 600;
    private final long pollIntervalMs = 400L;

    public TaskQueue(ImageBackend backend, int threads, HistoryStore history) {
        this.backend = backend;
        this.history = history;
        this.pool = Executors.newFixedThreadPool(Math.max(1, threads), runnable -> {
            Thread thread = new Thread(runnable, "gen-worker");
            thread.setDaemon(true);
            return thread;
        });
    }

    /** 提交一个任务，立刻返回任务号。creative 是创作词摘要（只用于历史展示）。 */
    public String submit(PromptBundle prompt, String cardId, String creative) {
        // 统一的文本校验：不管从 GUI 还是控制台提交，出图前都再检查一次；
        // 命中就抛 IllegalArgumentException（调用方已有中文提示），不排队、不提交。
        SafetyGuard.Result guard = SafetyGuard.checkAll(prompt.getPositive(), prompt.getNegative());
        if (guard.isBlocked()) {
            throw new IllegalArgumentException(guard.getMessage());
        }
        String taskId = String.format("T%03d", seq.incrementAndGet());
        TaskRecord record = new TaskRecord(taskId, cardId, creative);
        records.put(taskId, record);
        order.addLast(taskId);
        GenerationRequest request = new GenerationRequest(
            prompt.getPositive(), prompt.getNegative(), prompt.getParams(), prompt.getLoras());
        pool.submit(() -> runTask(record, request));
        return taskId;
    }

    private void runTask(TaskRecord record, GenerationRequest request) {
        record.setStartedAt(System.currentTimeMillis());
        record.setState(TaskRecord.State.RUNNING);
        BackendException lastError = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            record.setAttempt(attempt);
            try {
                String handle = backend.submit(request);
                TaskResult result = awaitResult(handle);
                if (result.getState() == TaskResult.State.SUCCESS) {
                    record.setOutputPath(result.getOutputPath());
                    record.setState(TaskRecord.State.SUCCESS);
                    record.setFinishedAt(System.currentTimeMillis());
                    record.setMessage("");
                    history.append(record);
                    Log.info("任务 %s 完成：%s", record.getTaskId(), result.getOutputPath());
                    return;
                }
                lastError = new BackendException(result.getMessage());
            } catch (BackendException e) {
                lastError = e;
                Log.warn("任务 %s 第 %d 次尝试失败：%s", record.getTaskId(), attempt, e.getMessage());
            }
            sleep(200L * attempt);
        }
        record.setState(TaskRecord.State.FAILED);
        record.setFinishedAt(System.currentTimeMillis());
        record.setMessage(lastError == null ? "未知错误" : lastError.getMessage());
        history.append(record);
        Log.error("任务 %s 最终失败：%s", record.getTaskId(), record.getMessage());
    }

    /** 轮询直到终态或超时。 */
    private TaskResult awaitResult(String handle) throws BackendException {
        for (int i = 0; i < maxPolls; i++) {
            TaskResult result = backend.poll(handle);
            if (result.isFinal()) {
                return result;
            }
            sleep(pollIntervalMs);
        }
        throw new BackendException("轮询超时（" + (maxPolls * pollIntervalMs / 1000) + " 秒）");
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** 按提交顺序返回所有任务快照。 */
    public List<TaskRecord> snapshot() {
        List<TaskRecord> list = new ArrayList<>();
        for (String id : order) {
            TaskRecord record = records.get(id);
            if (record != null) {
                list.add(record);
            }
        }
        return Collections.unmodifiableList(list);
    }

    public TaskRecord get(String taskId) {
        return records.get(taskId);
    }

    public int runningCount() {
        int count = 0;
        for (TaskRecord record : snapshot()) {
            if (record.getState() == TaskRecord.State.QUEUED || record.getState() == TaskRecord.State.RUNNING) {
                count++;
            }
        }
        return count;
    }

    /** 等所有任务结束（自检 / 演示用）。 */
    public boolean awaitIdle(long timeoutSeconds) {
        long deadline = System.currentTimeMillis() + timeoutSeconds * 1000;
        while (System.currentTimeMillis() < deadline) {
            if (runningCount() == 0) {
                return true;
            }
            sleep(100);
        }
        return false;
    }

    @Override
    public void close() {
        pool.shutdown();
        try {
            if (!pool.awaitTermination(5, TimeUnit.SECONDS)) {
                pool.shutdownNow();
            }
        } catch (InterruptedException e) {
            pool.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
