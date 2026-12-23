package animlite.service;

import animlite.util.Log;

import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 本地模型的定时刷新服务：一个 daemon 定时线程按固定间隔（默认 20 秒）调用
 * {@link LocalModelCatalog#refresh()}，并只在有新增/删除/修改时通知监听器。
 *
 * <p>用法：</p>
 * <pre>{@code
 * LocalModelCatalog catalog = new LocalModelCatalog(comfyRoot);
 * ModelRefreshService refresh = new ModelRefreshService(catalog);   // 默认 20s
 * refresh.addListener(summary -> SwingUtilities.invokeLater(() -> updateModelUi(catalog, summary)));
 * refresh.start();                       // 后台每 20s 扫一次
 * ...
 * ChangeSummary now = refresh.refreshNow(); // 手动按钮：同步扫 + 比较，返回差异
 * refresh.close();                       // 退出时关线程池
 * }</pre>
 *
 * <p><b>回调线程</b>：定时刷新触发的监听器回调运行在名为 {@code animlite-model-refresh} 的后台 daemon 线程；
 * {@link #refreshNow()} 是同步调用，它触发的回调运行在调用它的线程（如果在 EDT 上调用，就是 EDT）。
 * 因此监听器里不要直接改 Swing 组件，统一用 {@code SwingUtilities.invokeLater(...)} 转到 EDT 再刷新下拉框，
 * 然后从 {@code catalog.get(kind)} / {@code catalog.all()} 读最新快照。监听器应尽快返回，不要做耗时工作。</p>
 *
 * <p><b>异常</b>：单次扫描异常或某个监听器抛异常都会被捕获并记日志，不会杀掉定时任务；
 * 扫描失败时 {@link LocalModelCatalog#refresh()} 会保留上一次成功快照并返回 failed 的 ChangeSummary
 * （failed 不算有变化，不通知监听器），下一次定时仍会继续。</p>
 *
 * <p>线程安全：{@link #start()}、{@link #close()}、{@link #refreshNow()} 都可以从任意线程调用，
 * 扫描 + 比较 + 通知按调用顺序串行（内部锁）；{@link #close()} 幂等，关闭后不能再 {@link #start()}。</p>
 */
public final class ModelRefreshService implements AutoCloseable {

    /** 默认扫描间隔：20 秒。 */
    public static final long DEFAULT_INTERVAL_MILLIS = 20_000L;

    /** 定时线程名（测试/日志可用来识别）。 */
    public static final String THREAD_NAME = "animlite-model-refresh";

    private final LocalModelCatalog catalog;
    private final long intervalMillis;
    private final CopyOnWriteArrayList<Consumer<ChangeSummary>> listeners = new CopyOnWriteArrayList<>();
    private final Object lifecycleLock = new Object();
    /** 保证扫描、比较、通知串行，避免定时线程和手动刷新同时改快照/乱序通知。 */
    private final Object refreshLock = new Object();

    private ScheduledExecutorService executor;
    private ScheduledFuture<?> future;
    private volatile boolean closed;
    private volatile boolean started;

    /** 默认 20 秒间隔。 */
    public ModelRefreshService(LocalModelCatalog catalog) {
        this(catalog, DEFAULT_INTERVAL_MILLIS);
    }

    /**
     * @param catalog        要刷新的模型目录
     * @param intervalMillis 扫描间隔（毫秒），必须 &gt; 0；测试可注入 20~50ms 的短间隔
     */
    public ModelRefreshService(LocalModelCatalog catalog, long intervalMillis) {
        if (catalog == null) {
            throw new IllegalArgumentException("catalog 不能为空");
        }
        if (intervalMillis <= 0) {
            throw new IllegalArgumentException("扫描间隔必须大于 0 毫秒：" + intervalMillis);
        }
        this.catalog = catalog;
        this.intervalMillis = intervalMillis;
    }

    public LocalModelCatalog getCatalog() {
        return catalog;
    }

    public long getIntervalMillis() {
        return intervalMillis;
    }

    /**
     * 启动 daemon 定时线程（幂等）。构造后不会自动启动；第一次调用才会创建线程池。
     * 采用 scheduleWithFixedDelay（上一轮结束后再等 interval），首轮延迟 0（启动后很快先扫一次，无变化不通知）。
     *
     * @throws IllegalStateException 已经 close() 过
     */
    public void start() {
        synchronized (lifecycleLock) {
            if (closed) {
                throw new IllegalStateException("ModelRefreshService 已关闭，不能重新 start()");
            }
            if (started) {
                return;
            }
            ThreadFactory factory = runnable -> {
                Thread thread = new Thread(runnable, THREAD_NAME);
                thread.setDaemon(true);
                return thread;
            };
            executor = Executors.newSingleThreadScheduledExecutor(factory);
            future = executor.scheduleWithFixedDelay(this::scheduledRefresh, 0L, intervalMillis, TimeUnit.MILLISECONDS);
            started = true;
        }
    }

    private void scheduledRefresh() {
        try {
            refreshNow();
        } catch (Throwable t) {
            // 定时任务抛出的异常会被 ScheduledExecutorService 吞掉并停止后续执行，这里必须全兜住。
            Log.warn("模型定时刷新异常（定时器继续运行）：%s", t);
        }
    }

    /**
     * 同步扫描一次 + 与上次快照比较，返回 ChangeSummary。有变化时（仅当 added/removed/changed 非空）
     * 按注册顺序通知监听器；无变化或扫描失败不通知。
     *
     * <p>通知发生在调用线程（定时任务里就是后台刷新线程）。监听器异常单独捕获，不影响其它监听器与返回值。</p>
     */
    public ChangeSummary refreshNow() {
        synchronized (refreshLock) {
            ChangeSummary summary;
            try {
                summary = catalog.refresh();
            } catch (RuntimeException e) {
                // LocalModelCatalog.refresh() 自己会兜底并保留旧快照；这里只是最后一道保险。
                String message = "模型扫描异常：" + e;
                Log.warn("%s", message);
                return ChangeSummary.failed(System.currentTimeMillis(), message);
            }
            if (summary == null) {
                return ChangeSummary.empty(System.currentTimeMillis());
            }
            if (summary.isFailed()) {
                Log.warn("模型扫描失败（保留上次成功快照）：%s", summary.getError());
                return summary;
            }
            if (summary.hasChanges()) {
                for (Consumer<ChangeSummary> listener : listeners) {
                    try {
                        listener.accept(summary);
                    } catch (RuntimeException e) {
                        Log.warn("模型刷新监听器异常（忽略并继续）：%s", e);
                    }
                }
            }
            return summary;
        }
    }

    /**
     * 注册变化监听器。只在有变化时回调（不是每次扫描都回调）。
     * 回调线程：定时刷新在后台 daemon 线程；手动 refreshNow() 在调用线程。
     * Swing UI 请在自己的监听器里用 {@code SwingUtilities.invokeLater(...)} 再更新组件。
     *
     * @return 无返回值；重复注册同一个对象会被调用多次
     */
    public void addListener(Consumer<ChangeSummary> listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    /** 注销监听器；返回是否移除了注册。 */
    public boolean removeListener(Consumer<ChangeSummary> listener) {
        return listener != null && listeners.remove(listener);
    }

    /** 已 start() 且未 close()（定时线程已创建）时为 true。 */
    public boolean isRunning() {
        synchronized (lifecycleLock) {
            return started && !closed;
        }
    }

    /**
     * 停止定时刷新并关闭线程池（幂等）。取消未执行的定时任务并 shutdownNow；
     * 会短暂等待后台线程结束（最多 2 秒），若在刷新线程内调用则不等待自身。close() 之后再 start() 会抛异常。
     */
    @Override
    public void close() {
        ScheduledExecutorService toClose;
        synchronized (lifecycleLock) {
            if (closed) {
                return;
            }
            closed = true;
            started = false;
            if (future != null) {
                future.cancel(false);
                future = null;
            }
            toClose = executor;
            executor = null;
        }
        if (toClose == null) {
            return;
        }
        toClose.shutdownNow();
        if (THREAD_NAME.equals(Thread.currentThread().getName())) {
            return; // 从监听器（刷新线程）里 close 自己：不能等待自己结束
        }
        try {
            if (!toClose.awaitTermination(2, TimeUnit.SECONDS)) {
                Log.warn("模型刷新线程未在 2 秒内结束");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
