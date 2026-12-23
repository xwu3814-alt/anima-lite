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
 * 历史档案：每完成一个任务就往 history.jsonl 追加一行 JSON。
 *
 * 选 JSONL（一行一个 JSON）而不是整体重写文件，好处是：
 *   - 追加写入不会因中途崩溃而毁掉已有记录
 *   - 读的时候逐行解析，某一行坏掉只跳过那一行
 */
public class HistoryStore {

    private final Path file;

    public HistoryStore(Path file) {
        this.file = file;
    }

    public Path getFile() {
        return file;
    }

    /** 追加一条记录（写失败只记日志，不能影响主流程）。 */
    public void append(TaskRecord record) {
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                writer.write(Json.stringify(record.toJsonObject()));
                writer.newLine();
            }
        } catch (IOException e) {
            Log.error("写历史文件失败：%s", e.getMessage());
        }
    }

    /** 读回全部记录，坏行跳过。 */
    public List<TaskRecord> loadAll() {
        List<TaskRecord> records = new ArrayList<>();
        if (!Files.isRegularFile(file)) {
            return records;
        }
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (line.isBlank()) {
                    continue;
                }
                try {
                    records.add(fromJson(Json.asObject(Json.parse(line))));
                } catch (RuntimeException e) {
                    Log.warn("跳过一条损坏的历史记录：%s", e.getMessage());
                }
            }
        } catch (IOException e) {
            Log.error("读历史文件失败：%s", e.getMessage());
        }
        return records;
    }

    /** 只看某个角色的记录。 */
    public List<TaskRecord> findByCard(String cardId) {
        List<TaskRecord> out = new ArrayList<>();
        for (TaskRecord r : loadAll()) {
            if (r.getCardId().equals(cardId)) {
                out.add(r);
            }
        }
        return out;
    }

    /** 按耗时从长到短排序（Comparator 的使用点之一）。 */
    public List<TaskRecord> sortedByDurationDesc(List<TaskRecord> input) {
        List<TaskRecord> copy = new ArrayList<>(input);
        copy.sort(Comparator.comparingLong(TaskRecord::durationMs).reversed());
        return copy;
    }

    private TaskRecord fromJson(Map<String, Object> map) {
        // creative 是新字段；旧 history.jsonl 里是 sceneId（旧场景预设 id），读出来只做展示，不参与编排。
        String creative = Json.string(map, "creative", "");
        if (creative.isBlank()) {
            creative = Json.string(map, "sceneId", "");
        }
        TaskRecord record = new TaskRecord(
            Json.string(map, "taskId", "unknown"),
            Json.string(map, "cardId", ""),
            creative);
        String stateName = Json.string(map, "state", "FAILED");
        try {
            record.setState(TaskRecord.State.valueOf(stateName));
        } catch (IllegalArgumentException e) {
            record.setState(TaskRecord.State.FAILED);
        }
        record.setAttempt(Json.integer(map, "attempt", 0));
        record.setStartedAt(Json.longValue(map, "startedAt", 0L));
        record.setFinishedAt(Json.longValue(map, "finishedAt", 0L));
        record.setOutputPath(Json.string(map, "outputPath"));
        record.setMessage(Json.string(map, "message", ""));
        return record;
    }
}
