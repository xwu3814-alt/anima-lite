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
 * ═══ 模块 5 · 任务队列与历史 ═══
 *
 * 【一句话】把「提交出图」变成后台任务：调用方立刻拿到任务号返回，真正的提交、轮询、
 *           重试、写历史都在工作线程里完成，界面不会被网络请求卡住。
 * 【主流程位置】上游：MainFrame#submitTask / ConsoleMenu（模块 11）调用 submit()；
 *              下游：ImageBackend#submit / poll（模块 6）真正发 HTTP；
 *              任务到达终态后写 HistoryStore（本模块）落盘 data/history.jsonl。
 * 【课程知识点】线程池 ExecutorService、并发集合 ConcurrentHashMap / ConcurrentLinkedDeque、
 *              AtomicInteger 无锁计数、任务状态机（QUEUED→RUNNING→SUCCESS/FAILED）、失败重试。
 * 【建议读法】submit()（入口，先看它）→ runTask()（重试循环，核心）→ awaitResult()（轮询）
 *              → snapshot()（界面怎么读任务表）→ close()（优雅退出）。
 *
 * <p>模块小引：出图是慢操作（提交后要等 ComfyUI 画完，几十秒起步）。如果在界面线程里
 * 同步等结果，窗口会假死。本模块的解法是「提交与执行分离」：submit() 只做登记并把活
 * 丢进线程池就返回；工作线程慢慢跑，界面用定时器每 400ms 调 snapshot() 读最新状态。
 * 输入是 PromptBundle（模块 4 编排好的提示词），输出是 TaskRecord 状态 + 历史文件一行。</p>
 *
 * <p>多线程要点：
 *   - 主线程（菜单/界面）只负责 submit，立刻返回任务号，不卡界面
 *   - 真正的提交与轮询跑在工作线程里
 *   - 共享状态用 ConcurrentHashMap / volatile，避免加锁写错
 * </p>
 */
public class TaskQueue implements AutoCloseable {

    // ── 依赖（构造时注入，之后不变）──
    private final ImageBackend backend;   // 出图后端接口：不关心是 ComfyUI 还是离线 Mock（多态，见模块 6）
    private final HistoryStore history;   // 历史落盘：任务到终态后追加一行 JSON（见本模块 HistoryStore）
    private final ExecutorService pool;   // 固定大小线程池：真正干活的工作线程在这里

    // ── 共享状态（界面线程和工作线程会同时读写，所以必须用并发容器）──
    private final Map<String, TaskRecord> records = new ConcurrentHashMap<>();  // 任务号 → 任务档案
    private final Deque<String> order = new ConcurrentLinkedDeque<>();          // 提交顺序（Map 不保序，靠它还原先后）
    private final AtomicInteger seq = new AtomicInteger();                      // 任务号计数器，incrementAndGet 原子自增

    // ── 重试与轮询参数（写死的策略常量，答辩可讲「为什么是这些数」）──
    private final int maxAttempts = 3;        // 一个任务最多试 3 次（网络抖动兜底，不是无限重试）
    private final int maxPolls = 600;         // 最多轮询 600 次 × 400ms = 240 秒，超过按超时失败
    private final long pollIntervalMs = 400L; // 每 400ms 问一次后端「画完没」，太频繁会压垮服务器

    /**
     * 建队列。threads 是工作线程数（Main 里传 2：同时最多画两张）。
     * 调用方：Main#main 装配时 new 一次，全程共用。
     */
    public TaskQueue(ImageBackend backend, int threads, HistoryStore history) {
        this.backend = backend;
        this.history = history;
        // newFixedThreadPool：固定线程数的线程池，多提交的任务在池里排队，不会无限开线程。
        // 第二个参数是 ThreadFactory（线程工厂）：自定义线程的名字和属性。
        this.pool = Executors.newFixedThreadPool(Math.max(1, threads), runnable -> {
            Thread thread = new Thread(runnable, "gen-worker"); // 起名 gen-worker，调试/看日志时一眼认出
            thread.setDaemon(true); // 守护线程：JVM 退出时不等它们，避免「窗口关了进程还挂着」
            return thread;
        });
    }

    /**
     * 提交一个出图任务，立刻返回任务号（不等出图）。
     * 调用方：MainFrame#submitTask、ConsoleMenu、Main#runSelftest。
     * 步骤：安全校验 → 编号建档 → 打包请求 → 丢进线程池。
     *
     * @param prompt   模块 4 编排好的提示词包（正面/负面/参数/LoRA）
     * @param cardId   角色卡 id，记进档案用于追溯「这张图是哪个角色」
     * @param creative 创作词摘要，只用于历史展示，不参与出图
     * @return 任务号（T001、T002…），界面拿它显示和查询
     * @throws IllegalArgumentException 提示词命中 SafetyGuard 黑名单时抛出——任务根本不进队列
     */
    public String submit(PromptBundle prompt, String cardId, String creative) {
        // ── 第 1 步：安全校验 ──
        // 统一的文本校验：不管从 GUI 还是控制台提交，出图前都再检查一次；
        // 命中就抛 IllegalArgumentException（调用方已有中文提示），不排队、不提交。
        SafetyGuard.Result guard = SafetyGuard.checkAll(prompt.getPositive(), prompt.getNegative());
        if (guard.isBlocked()) {
            throw new IllegalArgumentException(guard.getMessage());
        }

        // ── 第 2 步：编号、建档 ──
        // AtomicInteger 保证两个界面同时点提交也不会撞号；T%03d 补零成定长，方便排序。
        String taskId = String.format("T%03d", seq.incrementAndGet());
        // TaskRecord 是任务的「档案」：状态、起止时间、输出路径都记在它身上，界面表格读的就是它。
        TaskRecord record = new TaskRecord(taskId, cardId, creative);
        records.put(taskId, record);  // 按编号查档案（ConcurrentHashMap：两类线程同时读写也安全）
        order.addLast(taskId);        // 另存一条提交顺序，snapshot() 按它还原先后（Map 本身不保序）

        // ── 第 3 步：打包请求、丢进线程池 ──
        // GenerationRequest 是「给后端看的订单」：只带出图需要的字段，不带界面信息。
        GenerationRequest request = new GenerationRequest(
            prompt.getPositive(), prompt.getNegative(), prompt.getParams(), prompt.getLoras());
        // pool.submit 立刻返回：runTask 在工作线程里异步执行，submit 到此就返回任务号了。
        pool.submit(() -> runTask(record, request));
        return taskId;
    }

    /**
     * 工作线程里真正干活的方法：提交 → 轮询 → 成功写历史 / 失败重试。
     * 只被 submit() 里的 pool.submit 调用，运行在 gen-worker 线程（不是界面线程）。
     * 状态流转：RUNNING →（成功）SUCCESS /（3 次都失败）FAILED，两种终态都写历史。
     */
    private void runTask(TaskRecord record, GenerationRequest request) {
        // ── 开工登记：记开始时间、把档案状态拨到 RUNNING（界面表格立刻能看到「运行中」）──
        record.setStartedAt(System.currentTimeMillis());
        record.setState(TaskRecord.State.RUNNING);
        BackendException lastError = null; // 记住最后一次错误，3 次都失败时写进档案给用户看

        // ── 重试循环：最多 maxAttempts(3) 次 ──
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            record.setAttempt(attempt); // 档案里记「这是第几次尝试」，界面可显示
            try {
                // 两阶段：先 submit 拿到轮询句柄（ComfyUI 的 prompt_id），再 awaitResult 等它画完。
                String handle = backend.submit(request);
                TaskResult result = awaitResult(handle);
                if (result.getState() == TaskResult.State.SUCCESS) {
                    // ── 成功分支：把产物路径/完成时间写进档案，落历史，直接 return 结束 ──
                    record.setOutputPath(result.getOutputPath());
                    record.setState(TaskRecord.State.SUCCESS);
                    record.setFinishedAt(System.currentTimeMillis());
                    record.setMessage("");
                    history.append(record); // 成功也写历史：一行 JSON 追加到 data/history.jsonl
                    Log.info("任务 %s 完成：%s", record.getTaskId(), result.getOutputPath());
                    return;
                }
                // 后端返回了终态但不是 SUCCESS（比如 ComfyUI 报错）：包成异常走下面的重试。
                lastError = new BackendException(result.getMessage());
            } catch (BackendException e) {
                // 网络失败 / 超时 / 后端报错都在这接住：记下来，睡一会儿再试下一次。
                lastError = e;
                Log.warn("任务 %s 第 %d 次尝试失败：%s", record.getTaskId(), attempt, e.getMessage());
            }
            // 退避等待：第 1 次失败睡 200ms、第 2 次 400ms……越失败等越久，给服务器喘息。
            sleep(200L * attempt);
        }

        // ── 3 次全失败：拨到 FAILED，把最后一次错误写进档案，仍然落历史（失败也要留痕）──
        record.setState(TaskRecord.State.FAILED);
        record.setFinishedAt(System.currentTimeMillis());
        record.setMessage(lastError == null ? "未知错误" : lastError.getMessage());
        history.append(record);
        Log.error("任务 %s 最终失败：%s", record.getTaskId(), record.getMessage());
    }

    /**
     * 轮询直到终态或超时：每 400ms 调一次 backend.poll(handle)，最多 600 次（240 秒）。
     * 「轮询」= 客户端反复问服务器「好了没」；ComfyUI 没有推送，只能这么等。
     * 超时抛 BackendException，由 runTask 的重试循环接住。
     */
    private TaskResult awaitResult(String handle) throws BackendException {
        for (int i = 0; i < maxPolls; i++) {
            TaskResult result = backend.poll(handle);
            if (result.isFinal()) { // 终态 = SUCCESS 或 FAILED；还在画就继续睡
                return result;
            }
            sleep(pollIntervalMs);
        }
        throw new BackendException("轮询超时（" + (maxPolls * pollIntervalMs / 1000) + " 秒）");
    }

    /**
     * 睡一会儿的包装：Thread.sleep 会抛受检异常 InterruptedException，
     * 这里接住并「恢复中断标记」——这是 Java 并发礼仪，让上层还能感知到中断请求。
     */
    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // 不吞掉中断：把标记补回去
        }
    }

    /**
     * 按提交顺序返回所有任务快照，供界面表格刷新（MainFrame 的 400ms 定时器调它）。
     * 返回不可变列表：界面只能读不能改，防止误改队列内部状态。
     */
    public List<TaskRecord> snapshot() {
        List<TaskRecord> list = new ArrayList<>();
        // 按 order 里记录的提交顺序遍历（而不是遍历 Map，Map 无序）。
        for (String id : order) {
            TaskRecord record = records.get(id);
            if (record != null) {
                list.add(record);
            }
        }
        return Collections.unmodifiableList(list); // 包一层只读壳，调用方 add/remove 会抛异常
    }

    /** 按任务号查单个任务档案（界面双击某行看详情时用）。 */
    public TaskRecord get(String taskId) {
        return records.get(taskId);
    }

    /** 数一数还有几个任务没到终态（QUEUED 或 RUNNING 都算「在跑」）。 */
    public int runningCount() {
        int count = 0;
        for (TaskRecord record : snapshot()) {
            if (record.getState() == TaskRecord.State.QUEUED || record.getState() == TaskRecord.State.RUNNING) {
                count++;
            }
        }
        return count;
    }

    /**
     * 阻塞等所有任务结束（自检 / 演示用）：每 100ms 看一次 runningCount，
     * 到 0 返回 true；超过 timeoutSeconds 还没跑完返回 false。
     * 注意：只该在自检/命令行里调，界面线程里调会卡窗口。
     */
    public boolean awaitIdle(long timeoutSeconds) {
        long deadline = System.currentTimeMillis() + timeoutSeconds * 1000; // 算出截止时刻
        while (System.currentTimeMillis() < deadline) {
            if (runningCount() == 0) {
                return true;
            }
            sleep(100);
        }
        return false;
    }

    /**
     * 优雅关闭（AutoCloseable，Main 里 try-with-resources 自动调）：
     * 先 shutdown 拒收新任务、等存量任务最多 5 秒；等不完就 shutdownNow 强制中断。
     */
    @Override
    public void close() {
        pool.shutdown(); // 温和关闭：不再接新活，已提交的继续跑
        try {
            if (!pool.awaitTermination(5, TimeUnit.SECONDS)) {
                pool.shutdownNow(); // 5 秒还没跑完：强制中断（演示程序不值得无限等）
            }
        } catch (InterruptedException e) {
            pool.shutdownNow();
            Thread.currentThread().interrupt(); // 同样恢复中断标记
        }
    }
}