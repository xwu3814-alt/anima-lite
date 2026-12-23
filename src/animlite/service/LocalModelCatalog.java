package animlite.service;

import animlite.model.ModelEntry;
import animlite.model.ModelKind;
import animlite.util.Log;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 本地模型目录（{@code comfyRoot/models}）的扫描结果与不可变快照。
 *
 * <p>扫描范围见 {@link ModelKind}：每个类别递归扫自己的模型根目录，只收
 * {@code .safetensors / .ckpt / .pt / .pth / .bin}（大小写不敏感），忽略隐藏文件
 * （点开头 / Windows hidden 属性）和临时文件（{@code .part/.tmp/.partial/.download/.crdownload}，
 * 例如 {@code x.safetensors.part}）。同一类别多根目录（UNET、CLIP）按 ComfyUI 的名字空间合并去重，
 * 根目录顺序与 ComfyUI 的查找优先级一致。</p>
 *
 * <p><b>线程安全</b>：内部用 volatile 不可变 {@code Snapshot}；读操作（get/all/contains/count/
 * lastScanTime/isAvailable/getStatus）不加锁且总是看到某个完整版本。{@link #refresh()} 内部加锁串行执行，
 * 扫描完成后一次性替换快照；失败时保留上一次成功快照的内容。</p>
 *
 * <p><b>构造即扫描</b>：{@code new LocalModelCatalog(root)} 会同步扫一次。comfyRoot 不存在或没有
 * models/ 时不抛异常：列表为空、{@link #isAvailable()} 为 false，原因写在 {@link #getStatus()}。</p>
 *
 * <p><b>名字</b>：{@link ModelEntry#getName()} 是可直接交给 ComfyUI 的名字（相对该 kind 的根目录），
 * {@link ModelEntry#getDisplayName()} 是其正斜杠展示版，{@link ModelEntry#getRelativePath()} 才是相对
 * models 目录的路径。{@link #contains(ModelKind, String)} 对「kind 相对名」和「相对 models 路径」两种写法、
 * 正反斜杠都接受。</p>
 */
public final class LocalModelCatalog {

    private static final List<String> SUPPORTED_EXTENSIONS =
        List.of(".safetensors", ".ckpt", ".pt", ".pth", ".bin");
    /** 临时文件标记；出现在文件名末尾或中间某个段（如 foo.tmp.safetensors）都算。 */
    private static final List<String> TEMP_MARKERS =
        List.of(".part", ".tmp", ".partial", ".download", ".crdownload");

    /** 总列表与各分类列表统一用这个顺序：先 kind 声明顺序，再忽略大小写的展示名，最后原样展示名。 */
    private static final Comparator<ModelEntry> ENTRY_ORDER =
        Comparator.comparingInt((ModelEntry e) -> e.getKind().ordinal())
            .thenComparing(ModelEntry::getDisplayName, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(ModelEntry::getDisplayName);

    private final Path comfyRoot;
    private final Path modelsDir;
    /** refresh() 的串行锁；读操作不拿这把锁。 */
    private final Object scanLock = new Object();
    /** 不可变快照，整体替换。 */
    private volatile Snapshot snapshot;

    /**
     * 构造并立即同步扫描一次。
     *
     * @param comfyRoot 含 models/ 的 ComfyUI 根目录；为 null 时按「未配置」处理（不抛异常）
     */
    public LocalModelCatalog(Path comfyRoot) {
        this.comfyRoot = comfyRoot == null ? null : comfyRoot.toAbsolutePath().normalize();
        this.modelsDir = this.comfyRoot == null ? null : this.comfyRoot.resolve("models").normalize();
        this.snapshot = Snapshot.initial();
        refresh();
    }

    // ---------------------------------------------------------------- 扫描 / 刷新

    /**
     * 同步重新扫描，与上一次成功快照比较，原子替换快照并返回差异。
     *
     * <p>没有变化时返回 {@link ChangeSummary#empty(long)}（hasChanges=false），扫描时间仍会更新。
     * models 目录不存在属于「空结果」：清空列表、isAvailable=false、状态写明原因，并返回 removed。
     * 遍历过程中的 I/O / 运行时异常会记录到日志与 {@link #getStatus()}，保留上一次成功快照，返回
     * {@link ChangeSummary#failed(long, String)}，不向外抛。</p>
     */
    public ChangeSummary refresh() {
        synchronized (scanLock) {
            Snapshot before = snapshot;
            long now = System.currentTimeMillis();
            if (modelsDir == null) {
                return setUnavailable(before, now, "未配置 ComfyUI 根目录（comfyRoot 为空）");
            }
            if (!Files.isDirectory(modelsDir)) {
                return setUnavailable(before, now, "模型目录不存在：" + modelsDir);
            }
            try {
                List<ModelEntry> entries = scanAll();
                String fingerprint = fingerprint(entries);
                if (fingerprint.equals(before.fingerprint)) {
                    // 指纹（路径 + 大小 + mtime）没变：不重建列表、不返回差异；只刷新扫描时间和状态。
                    snapshot = new Snapshot(before.byKind, before.all, now, true,
                        "模型目录可用：" + modelsDir, fingerprint, null);
                    return ChangeSummary.empty(now);
                }
                Snapshot after = buildSnapshot(entries, now, true, "模型目录可用：" + modelsDir, null);
                snapshot = after;
                return diff(before, after, now);
            } catch (IOException | RuntimeException e) {
                String message = describeError(e);
                snapshot = new Snapshot(before.byKind, before.all, now, false,
                    "扫描失败（保留上次快照 " + before.all.size() + " 个模型）：" + message,
                    before.fingerprint, message);
                Log.warn("模型目录扫描失败，保留上次成功快照：%s", message);
                return ChangeSummary.failed(now, message);
            }
        }
    }

    private ChangeSummary setUnavailable(Snapshot before, long now, String status) {
        Snapshot after = buildSnapshot(List.of(), now, false, status, null);
        snapshot = after;
        return diff(before, after, now);
    }

    private List<ModelEntry> scanAll() throws IOException {
        List<ModelEntry> entries = new ArrayList<>();
        // ComfyUI 的模型名是 kind 内的相对名；多根目录同名时只算一个可选项（目录按优先级遍历，先到先得）。
        Set<String> seenNames = new HashSet<>();
        for (ModelKind kind : ModelKind.values()) {
            for (String directory : kind.getDirectories()) {
                Path root = modelsDir.resolve(directory);
                if (!Files.isDirectory(root)) {
                    continue;
                }
                Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
                    @Override
                    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                        if (!dir.equals(root) && isHiddenPath(dir)) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                        if (!isCandidateFile(file, attrs)) {
                            return FileVisitResult.CONTINUE;
                        }
                        Path absFile = file.toAbsolutePath().normalize();
                        String name = root.relativize(absFile).toString();
                        if (!seenNames.add(kind.name() + "|" + name)) {
                            return FileVisitResult.CONTINUE;
                        }
                        String relativePath = modelsDir.relativize(absFile).toString();
                        long size;
                        long mtime;
                        if (attrs.isRegularFile()) {
                            size = attrs.size();
                            mtime = attrs.lastModifiedTime().toMillis();
                        } else {
                            // 指向普通文件的符号链接：取目标的大小/mtime，和 ComfyUI 能读到的一致。
                            size = Files.size(file);
                            mtime = Files.getLastModifiedTime(file).toMillis();
                        }
                        entries.add(new ModelEntry(kind, name, relativePath, absFile, size, mtime));
                        return FileVisitResult.CONTINUE;
                    }
                });
            }
        }
        entries.sort(ENTRY_ORDER);
        return entries;
    }

    private static boolean isCandidateFile(Path file, BasicFileAttributes attrs) {
        Path fileNamePath = file.getFileName();
        if (fileNamePath == null) {
            return false;
        }
        String fileName = fileNamePath.toString();
        if (isIgnoredName(fileName) || isHiddenPath(file)) {
            return false;
        }
        if (!attrs.isRegularFile()) {
            if (!attrs.isSymbolicLink() || !Files.isRegularFile(file)) {
                return false; // 目录符号链接不跟随（防环），目标不是普通文件的也跳过
            }
        }
        return hasSupportedExtension(fileName.toLowerCase(Locale.ROOT));
    }

    static boolean isIgnoredName(String fileName) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (lower.startsWith(".")) {
            return true;
        }
        if (lower.endsWith("~")) {
            return true;
        }
        for (String marker : TEMP_MARKERS) {
            if (lower.endsWith(marker) || lower.contains(marker + ".")) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasSupportedExtension(String lowerFileName) {
        for (String extension : SUPPORTED_EXTENSIONS) {
            if (lowerFileName.endsWith(extension)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isHiddenPath(Path path) {
        Path fileName = path.getFileName();
        if (fileName != null && fileName.toString().startsWith(".")) {
            return true;
        }
        try {
            return Files.isHidden(path);
        } catch (IOException e) {
            return false;
        }
    }

    // ---------------------------------------------------------------- 快照 / 指纹 / 差异

    private static Snapshot buildSnapshot(List<ModelEntry> entries, long scanTime, boolean available,
                                          String status, String error) {
        List<ModelEntry> all = List.copyOf(entries);
        EnumMap<ModelKind, List<ModelEntry>> byKind = new EnumMap<>(ModelKind.class);
        for (ModelKind kind : ModelKind.values()) {
            List<ModelEntry> list = new ArrayList<>();
            for (ModelEntry entry : all) {
                if (entry.getKind() == kind) {
                    list.add(entry);
                }
            }
            byKind.put(kind, List.copyOf(list));
        }
        Map<ModelKind, List<ModelEntry>> immutableByKind = Collections.unmodifiableMap(byKind);
        return new Snapshot(immutableByKind, all, scanTime, available, status, fingerprint(all), error);
    }

    /**
     * 对「(kind, 相对 models 路径, size, mtime)」按稳定顺序做 SHA-256。
     * entries 必须已按 ENTRY_ORDER 排序。
     */
    private static String fingerprint(List<ModelEntry> entries) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (ModelEntry entry : entries) {
                String line = entry.getKind().name() + '\t'
                    + entry.getRelativePath() + '\t'
                    + entry.getSize() + '\t'
                    + entry.getMtime() + '\n';
                digest.update(line.getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            // 标准 JDK 必带 SHA-256；这里只是退化路径，仍然提供可比较的文本指纹。
            StringBuilder fallback = new StringBuilder();
            for (ModelEntry entry : entries) {
                fallback.append(entry.getFingerprint()).append('\n');
            }
            return fallback.toString();
        }
    }

    private static ChangeSummary diff(Snapshot before, Snapshot after, long scanTime) {
        Map<String, ModelEntry> oldByKey = indexByPath(before.all);
        Map<String, ModelEntry> newByKey = indexByPath(after.all);
        List<ModelEntry> added = new ArrayList<>();
        List<ModelEntry> changed = new ArrayList<>();
        List<ChangeSummary.Modification> modifications = new ArrayList<>();
        for (Map.Entry<String, ModelEntry> en : new TreeMap<>(newByKey).entrySet()) {
            ModelEntry previous = oldByKey.get(en.getKey());
            ModelEntry next = en.getValue();
            if (previous == null) {
                added.add(next);
            } else if (previous.getSize() != next.getSize() || previous.getMtime() != next.getMtime()) {
                changed.add(next);
                modifications.add(new ChangeSummary.Modification(previous, next));
            }
        }
        List<ModelEntry> removed = new ArrayList<>();
        for (Map.Entry<String, ModelEntry> en : new TreeMap<>(oldByKey).entrySet()) {
            if (!newByKey.containsKey(en.getKey())) {
                removed.add(en.getValue());
            }
        }
        return new ChangeSummary(scanTime, added, removed, changed, modifications, null);
    }

    private static Map<String, ModelEntry> indexByPath(List<ModelEntry> entries) {
        Map<String, ModelEntry> map = new HashMap<>();
        for (ModelEntry entry : entries) {
            // relativePath 已包含类别目录（loras/... 等），这里再带 kind 更保险。
            map.put(entry.getKind().name() + "|" + entry.getRelativePath(), entry);
        }
        return map;
    }

    private static String describeError(Throwable error) {
        String message = error.getMessage();
        return error.getClass().getSimpleName() + (message == null || message.isBlank() ? "" : "：" + message);
    }

    // ---------------------------------------------------------------- 只读 API

    /** 某个类别的模型（不可变列表，可能为空；kind 为 null 时返回空列表）。 */
    public List<ModelEntry> get(ModelKind kind) {
        if (kind == null) {
            return List.of();
        }
        List<ModelEntry> list = snapshot.byKind.get(kind);
        return list == null ? List.of() : list;
    }

    /** 全部模型（不可变列表，先按 kind 声明顺序，再按名称稳定排序）。 */
    public List<ModelEntry> all() {
        return snapshot.all;
    }

    /**
     * 该类别是否存在名为 name 的模型。
     * 接受 kind 相对名（如 {@code Anima/工具/x.safetensors}）和 models 相对路径
     * （如 {@code loras/Anima/工具/x.safetensors}），'/' 与 '\' 均可；空值/不存在返回 false。
     */
    public boolean contains(ModelKind kind, String name) {
        if (kind == null || name == null) {
            return false;
        }
        String wanted = normalizeName(name);
        if (wanted.isEmpty()) {
            return false;
        }
        for (ModelEntry entry : get(kind)) {
            if (entry.getDisplayName().equals(wanted) || normalizeName(entry.getRelativePath()).equals(wanted)) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeName(String name) {
        return name.trim().replace('\\', '/');
    }

    /** 模型总数。 */
    public int count() {
        return snapshot.all.size();
    }

    /** 最近一次扫描（含失败/目录不存在）完成的时间，epoch 毫秒；0 表示从未扫描。 */
    public long lastScanTime() {
        return snapshot.lastScanTime;
    }

    /** lastScanTime() 的 JavaBean 风格别名。 */
    public long getLastScanTime() {
        return snapshot.lastScanTime;
    }

    /** 最近一次扫描是否成功且 models 目录存在；目录不存在时列表为空且此值为 false。 */
    public boolean isAvailable() {
        return snapshot.available;
    }

    /** 传入的 ComfyUI 根目录（规范化绝对路径）；传入 null 时为 null。 */
    public Path getComfyRoot() {
        return comfyRoot;
    }

    /** comfyRoot/models 的绝对路径；comfyRoot 为 null 时为 null。 */
    public Path getModelsDir() {
        return modelsDir;
    }

    /** 当前状态的中文说明（包括「模型目录不存在」「未配置」「扫描失败」等原因）。 */
    public String getStatus() {
        return snapshot.status;
    }

    /** 最近一次扫描的异常简述；最近一次扫描没有异常时为 null（目录不存在不算异常）。 */
    public String getLastError() {
        return snapshot.lastError;
    }

    /** 当前快照的指纹（SHA-256 十六进制）；没有模型时也有稳定值。 */
    public String getFingerprint() {
        return snapshot.fingerprint;
    }

    /** 不可变快照。字段只在构造时赋值；整体一次性替换。 */
    private static final class Snapshot {
        final Map<ModelKind, List<ModelEntry>> byKind;
        final List<ModelEntry> all;
        final long lastScanTime;
        final boolean available;
        final String status;
        final String fingerprint;
        final String lastError;

        Snapshot(Map<ModelKind, List<ModelEntry>> byKind, List<ModelEntry> all, long lastScanTime,
                 boolean available, String status, String fingerprint, String lastError) {
            this.byKind = byKind;
            this.all = all;
            this.lastScanTime = lastScanTime;
            this.available = available;
            this.status = status;
            this.fingerprint = fingerprint;
            this.lastError = lastError;
        }

        static Snapshot initial() {
            EnumMap<ModelKind, List<ModelEntry>> empty = new EnumMap<>(ModelKind.class);
            for (ModelKind kind : ModelKind.values()) {
                empty.put(kind, List.of());
            }
            return new Snapshot(Collections.unmodifiableMap(empty), List.of(), 0L, false, "尚未扫描", "", null);
        }
    }
}
