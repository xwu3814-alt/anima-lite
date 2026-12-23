package animlite.backend;

import animlite.exception.BackendException;
import animlite.model.CollectTask;
import animlite.util.Json;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Anima 采集后端的 HTTP 客户端（Java 侧「采集系统」只做客户端，不重写四源采集）。
 *
 * 依赖 Anima 大项目的 FastAPI 后端（默认 http://127.0.0.1:8000）：
 *   POST /api/collect                         建任务
 *   GET  /api/collect/tasks/{id}              任务详情（含 verify_report / draft_files）
 *   GET  /api/collect/confirmations/{id}/draft 查看草稿文件
 *   POST /api/collect/confirm/{id}            确认入库（本客户端只发 finalize:false = 暂时落库）
 *   POST /api/collect/tasks/{id}/retry        重提炼
 *   POST /api/collect/tasks/{id}/source/{src} 单源补采
 *
 * 所有方法都是阻塞的，调用方必须在后台线程里调；Swing 界面请在 EDT 外调用、把回调切回 EDT。
 */
public class AnimaClient {

    private final String baseUrl;
    private final HttpClient http;

    /** POST /api/collect 的结果；alreadyInLibrary=true 时 taskId 为空（不建任务）。 */
    public static final class StartResult {
        private final String taskId;
        private final String status;
        private final String character;
        private final String series;
        private final String note;
        private final boolean alreadyInLibrary;

        StartResult(String taskId, String status, String character, String series,
                    String note, boolean alreadyInLibrary) {
            this.taskId = taskId;
            this.status = status;
            this.character = character;
            this.series = series;
            this.note = note;
            this.alreadyInLibrary = alreadyInLibrary;
        }

        public String getTaskId() { return taskId; }
        public String getStatus() { return status; }
        public String getCharacter() { return character; }
        public String getSeries() { return series; }
        public String getNote() { return note; }
        public boolean isAlreadyInLibrary() { return alreadyInLibrary; }
    }

    public AnimaClient(String baseUrl) {
        String b = (baseUrl == null || baseUrl.isBlank()) ? "http://127.0.0.1:8000" : baseUrl.trim();
        this.baseUrl = b.endsWith("/") ? b.substring(0, b.length() - 1) : b;
        // Anima 后端是 uvicorn + h11（只吃 HTTP/1.1）：必须显式 HTTP/1.1，
        // 否则 JDK HttpClient 默认 HTTP/2 会发 h2c upgrade → 400 Invalid HTTP request received。
        this.http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(4))
            .build();
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    /** 探测 /api/health；失败不抛异常（界面用来显示在线/离线）。 */
    public boolean isAvailable() {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/api/health"))
                .timeout(Duration.ofSeconds(3)).GET().build();
            return http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode() == 200;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    public StartResult startCollect(String character, String series, String jpName) throws BackendException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("character", character == null ? "" : character.trim());
        if (series != null && !series.isBlank()) {
            body.put("series", series.trim());
        }
        if (jpName != null && !jpName.isBlank()) {
            body.put("jp_name", jpName.trim());
        }
        HttpResponse<String> response = postJson("/api/collect", Json.stringify(body), 120);
        Map<String, Object> root;
        try {
            root = Json.asObject(Json.parse(response.body()));
        } catch (RuntimeException e) {
            throw new BackendException("解析 /api/collect 响应失败：" + shorten(response.body()), e);
        }
        String status = Json.string(root, "status", "");
        String taskId = Json.string(root, "task_id");
        return new StartResult(
            taskId,
            status,
            Json.string(root, "character", character),
            Json.string(root, "series", series),
            Json.string(root, "note", ""),
            "already_in_library".equals(status));
    }

    public CollectTask fetchTask(String taskId) throws BackendException {
        HttpResponse<String> response = getJson("/api/collect/tasks/" + path(taskId), 30);
        try {
            Map<String, Object> detail = Json.asObject(Json.parse(response.body()));
            return CollectTask.fromDetail(detail);
        } catch (RuntimeException e) {
            throw new BackendException("解析采集任务响应失败：" + shorten(response.body()), e);
        }
    }

    /** 读取草稿文件（相对路径 -> 文本）；失败抛 BackendException，调用方可以当成“暂不可看”。 */
    public Map<String, String> draftFiles(String taskId) throws BackendException {
        HttpResponse<String> response =
            getJson("/api/collect/confirmations/" + path(taskId) + "/draft", 30);
        Map<String, Object> root;
        try {
            root = Json.asObject(Json.parse(response.body()));
        } catch (RuntimeException e) {
            throw new BackendException("解析草稿响应失败：" + shorten(response.body()), e);
        }
        Map<String, String> files = new LinkedHashMap<>();
        Object raw = root.get("files");
        if (raw instanceof Map<?, ?>) {
            for (Map.Entry<String, Object> e : Json.asObject(raw).entrySet()) {
                files.put(e.getKey(), e.getValue() == null ? "" : String.valueOf(e.getValue()));
            }
        }
        return files;
    }

    /**
     * 确认入库。finalize 固定 false：只做「暂时落库」，可回改；正式定稿是 Anima 采集页里
     * 人工做三件事之后的操作，Java 课程项目不触发。
     */
    public String confirm(String taskId, String note) throws BackendException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("decision", "approved");
        body.put("finalize", false);
        body.put("note", note == null ? "" : note);
        HttpResponse<String> response =
            postJson("/api/collect/confirm/" + path(taskId), Json.stringify(body), 300);
        try {
            Map<String, Object> root = Json.asObject(Json.parse(response.body()));
            return Json.string(root, "status", "");
        } catch (RuntimeException e) {
            throw new BackendException("解析确认响应失败：" + shorten(response.body()), e);
        }
    }

    public void retryDistill(String taskId) throws BackendException {
        HttpResponse<String> response = postJson("/api/collect/tasks/" + path(taskId) + "/retry",
            "{\"mode\":\"distill\"}", 300);
        checkRetryStatus(response.body());
    }

    public void recaptureSource(String taskId, String source) throws BackendException {
        HttpResponse<String> response = postJson(
            "/api/collect/tasks/" + path(taskId) + "/source/" + path(source) + "?distill=0", "{}", 150);
        checkRetryStatus(response.body());
    }

    private void checkRetryStatus(String body) throws BackendException {
        try {
            Map<String, Object> root = Json.asObject(Json.parse(body));
            String status = Json.string(root, "status", "");
            if ("error".equals(status)) {
                throw new BackendException("Anima 采集操作失败：" + Json.string(root, "error", shorten(body)));
            }
        } catch (RuntimeException e) {
            throw new BackendException("解析 Anima 响应失败：" + shorten(body), e);
        }
    }

    // ---------------------------------------------------------------- HTTP

    private HttpResponse<String> getJson(String path, int timeoutSeconds) throws BackendException {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(timeoutSeconds)).GET().build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new BackendException("Anima 后端 HTTP " + response.statusCode()
                    + "：" + shorten(response.body()));
            }
            return response;
        } catch (IOException e) {
            throw new BackendException("连不上 Anima 后端：" + baseUrl + "（先启动 Anima 的 backend）", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BackendException("请求 Anima 后端被中断", e);
        }
    }

    private HttpResponse<String> postJson(String path, String body, int timeoutSeconds) throws BackendException {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new BackendException("Anima 后端 HTTP " + response.statusCode()
                    + "：" + shorten(response.body()));
            }
            return response;
        } catch (IOException e) {
            throw new BackendException("连不上 Anima 后端：" + baseUrl + "（先启动 Anima 的 backend）", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BackendException("请求 Anima 后端被中断", e);
        }
    }

    private static String path(String s) {
        return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String shorten(String body) {
        if (body == null) {
            return "";
        }
        String s = body.replace('\r', ' ').replace('\n', ' ').trim();
        return s.length() <= 300 ? s : s.substring(0, 300) + "…";
    }
}
