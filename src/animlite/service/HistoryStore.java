package animlite.service;

import animlite.model.TaskRecord;
import animlite.util.Json;
import animlite.util.Log;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * ═══ 模块 5 · 任务队列与历史 ═══
 *
 * 【一句话】历史档案：每完成一个任务就往 data/history.jsonl 追加一行 JSON；也能读回/筛选/排序。
 * 【主流程位置】上游：模块5 TaskQueue#runTask 在任务到终态时调 append()；
 *              下游：模块11 HistoryDialog / Main#runSelftest 调 loadAll()/findByCard() 展示。
 * 【课程知识点】字符流 BufferedWriter、追加写（APPEND）、JSONL 逐行解析、Comparator 排序、容错跳过坏行。
 * 【建议读法】append()（追加写）→ loadAll()（逐行读、坏行跳过）→ fromJson()（反序列化）→ 筛选/排序助手。
 *
 * <p>历史档案：每完成一个任务就往 history.jsonl 追加一行 JSON。
 *
 * 选 JSONL（一行一个 JSON）而不是整体重写文件，好处是：
 *   - 追加写入不会因中途崩溃而毁掉已有记录
 *   - 读的时候逐行解析，某一行坏掉只跳过那一行</p>
 */
public class HistoryStore {

    private final Path file; // history.jsonl 路径

    public HistoryStore(Path file) {
        this.file = file;
    }

    public Path getFile() {
        return file;
    }

    /**
     * 追加一条记录（写失败只记日志，不能影响主流程）。
     * 用 CREATE+APPEND：文件不存在就建，存在就在末尾追加，绝不覆盖已有记录。
     */
    public void append(TaskRecord record) {
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent()); // 确保 data/ 目录存在
            }
            // try-with-resources 自动关流；APPEND 保证追加而非重写
            try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                writer.write(Json.stringify(record.toJsonObject())); // 一行一个 JSON
                writer.newLine();
            }
        } catch (IOException e) {
            Log.error("写历史文件失败：%s", e.getMessage()); // 历史写失败不阻断出图主流程
        }
    }

    /**
     * 读回全部记录，坏行跳过。逐行解析：某行 JSON 损坏只跳过它，不影响其余记录。
     * 文件不存在返回空列表（首次运行还没有历史）。
     */
    public List<TaskRecord> loadAll() {
        List<TaskRecord> records = new ArrayList<>();
        if (!Files.isRegularFile(file)) {
            return records;
        }
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (line.isBlank()) {
                    continue; // 跳过空行
                }
                try {
                    records.add(fromJson(Json.asObject(Json.parse(line))));
                } catch (RuntimeException e) {
                    Log.warn("跳过一条损坏的历史记录：%s", e.getMessage()); // 单行坏不致命
                }
            }
        } catch (IOException e) {
            Log.error("读历史文件失败：%s", e.getMessage());
        }
        return records;
    }

    /** 只看某个角色的记录（按 cardId 过滤）。 */
    public List<TaskRecord> findByCard(String cardId) {
        List<TaskRecord> out = new ArrayList<>();
        for (TaskRecord r : loadAll()) {
            if (r.getCardId().equals(cardId)) {
                out.add(r);
            }
        }
        return out;
    }

    /** 按耗时从长到短排序（Comparator 的使用点之一）；不改动入参，返回副本。 */
    public List<TaskRecord> sortedByDurationDesc(List<TaskRecord> input) {
        List<TaskRecord> copy = new ArrayList<>(input);
        copy.sort(Comparator.comparingLong(TaskRecord::durationMs).reversed());
        return copy;
    }

    /**
     * 把一行 JSON 反序列化成 TaskRecord。字段缺失给缺省值；state 非法兜底 FAILED。
     * 兼容旧格式：creative 是新字段，旧文件里是 sceneId，读出来只做展示。
     */
    private TaskRecord fromJson(Map<String, Object> map) {
        // creative 是新字段；旧 history.jsonl 里是 sceneId（旧场景预设 id），读出来只做展示，不参与编排。
        String creative = Json.string(map, "creative", "");
        if (creative.isBlank()) {
            creative = Json.string(map, "sceneId", ""); // 旧字段兜底
        }
        TaskRecord record = new TaskRecord(
            Json.string(map, "taskId", "unknown"),
            Json.string(map, "cardId", ""),
            creative);
        String stateName = Json.string(map, "state", "FAILED");
        try {
            record.setState(TaskRecord.State.valueOf(stateName)); // 枚举名转状态
        } catch (IllegalArgumentException e) {
            record.setState(TaskRecord.State.FAILED); // 非法状态兜底 FAILED
        }
        record.setAttempt(Json.integer(map, "attempt", 0));
        record.setStartedAt(Json.longValue(map, "startedAt", 0L));
        record.setFinishedAt(Json.longValue(map, "finishedAt", 0L));
        record.setOutputPath(Json.string(map, "outputPath"));
        record.setMessage(Json.string(map, "message", ""));
        return record;
    }
}