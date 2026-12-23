package animlite.service;

import animlite.backend.AnimaClient;
import animlite.exception.BackendException;
import animlite.model.CollectTask;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * 采集任务轮询服务：后台定时线程每 3 秒拉一次 /api/collect/tasks/{id}，
 * 把状态回调给界面（回调在后台线程，Swing 端需要自己 SwingUtilities.invokeLater 回 EDT）。
 *
 * 线程模型（答辩可讲）：
 *   - 这里用 ScheduledExecutorService（单线程 daemon），不阻塞 EDT；
 *   - 到 awaiting_confirmation / deployed_tentative / failed / rejected 就停；
 *   - 10 分钟没结果给超时提示。
 */
public class CollectService implements AutoCloseable {

    /** 监听器：onTask 每次轮询回调；onError 表示轮询本身失败或超时。 */
    public interface Listener {
        void onTask(CollectTask task);
        void onError(String message);
    }

    private static final long POLL_INTERVAL_MS = 3000L;
    private static final long POLL_TIMEOUT_MS = 10 * 60 * 1000L;

    private final AnimaClient client;
    private final ScheduledExecutorService scheduler;
    private ScheduledFuture<?> current;

    public CollectService(AnimaClient client) {
        this.client = client;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "anima-collect-poll");
            t.setDaemon(true);
            return t;
        });
    }

    public synchronized void watch(String taskId, Listener listener) {
        stop();
        final long deadline = System.currentTimeMillis() + POLL_TIMEOUT_MS;
        current = scheduler.scheduleWithFixedDelay(() -> {
            try {
                CollectTask task = client.fetchTask(taskId);
                listener.onTask(task);
                if (task.isTerminal()) {
                    stop();
                } else if (System.currentTimeMillis() > deadline) {
                    listener.onError("轮询超时（超过 10 分钟）；任务可能仍在 Anima 后台运行，可稍后重新查询。");
                    stop();
                }
            } catch (BackendException e) {
                listener.onError(e.getMessage());
                stop();
            } catch (RuntimeException e) {
                listener.onError("轮询采集任务异常：" + e);
                stop();
            }
        }, 0, POLL_INTERVAL_MS, TimeUnit.MILLISECONDS);
    }

    public synchronized void stop() {
        if (current != null) {
            current.cancel(false);
            current = null;
        }
    }

    @Override
    public void close() {
        stop();
        scheduler.shutdownNow();
    }
}
