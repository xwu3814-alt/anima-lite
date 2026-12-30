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
 * ═══ 模块 10 · 本地模型扫描 ═══
 *
 * 【一句话】本地模型目录（{@code comfyRoot/models}）的扫描器与不可变快照：递归扫磁盘上的模型文件，
 *           按类别整理成 ModelEntry 列表，支持只读查询与「重扫 + 指纹比对 + 差异报告」；不请求 ComfyUI。
 * 【主流程位置】上游：模块 1 Main#main 从 AppSettings 读 comfyRoot 后 new 它（构造即扫描），
 *              模块 11 MainFrame 构造时共享同一实例；
 *              下游：模块 6 ComfyUIBackend#availableModels / #ensureModel 用扫描结果填「底模」下拉、
 *              提交前校验模型仍在目录里；模块 11 MainFrame#refreshBackendOptions 与本模块
 *              ModelCatalogDialog#fill 读快照渲染界面；本模块 ModelRefreshService#refreshNow
 *              每 20 秒调 refresh() 比对变化。
 * 【课程知识点】Files.walkFileTree + SimpleFileVisitor 递归目录扫描（回调）、枚举 EnumMap、
 *              volatile 不可变快照整体替换、synchronized 串行锁、SHA-256 指纹（路径+大小+mtime）、
 *              Comparator 链式排序、List.copyOf 不可变副本。
 * 【建议读法】构造方法（构造即扫描）→ refresh()（刷新主线：前置检查 → 扫描 → 指纹比对 → 换快照出差异）
 *              → scanAll()（递归扫描怎么收文件）→ fingerprint() / diff()（比对怎么算）
 *              → get() / contains() 等只读 API（后端和界面怎么消费结果）。
 *
 * <p>模块小引：出图前得先知道「本机有哪些模型」。向 ComfyUI 服务器要列表，离线时就失败了；
 * 本模块改为直接扫磁盘上的 ComfyUI/models 目录：输入是 data/settings.json 配置的 comfyRoot，
 * 输出是按 UNET/CLIP/VAE/LORA/UPSCALE 分类的模型清单（名字/相对路径/大小/mtime）加一枚
 * 用于变化比对的指纹。目录不存在或未配置也不崩——空列表 + 中文状态说明。
 * 界面「底模」下拉、后端提交前校验、每 20 秒的定时刷新，吃的都是这份快照。</p>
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

    /** 模型文件扩展名白名单（比较前文件名已转小写，大小写不敏感）；只有这些后缀才收进快照。 */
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

    private final Path comfyRoot;   // ComfyUI 根目录（规范化绝对路径；未配置为 null）
    private final Path modelsDir;   // comfyRoot/models，扫描总根（未配置为 null）
    /** refresh() 的串行锁；读操作不拿这把锁。 */
    private final Object scanLock = new Object();
    /** 不可变快照，整体替换。 */
    private volatile Snapshot snapshot;

    /**
     * 构造并立即同步扫描一次（构造即扫描：new 完就能读结果）。
     * 调用方：模块 1 Main#main 装配时、模块 11 MainFrame 构造（未传入共享实例时自建）、
     * 本模块 LocalModelCatalogSelfTest 造假目录后。
     * 步骤：规范化路径 → 先放一个空快照 → refresh() 同步扫一次。
     * 目录不存在/未配置不抛异常：列表为空、isAvailable()=false，原因写进 getStatus()。
     *
     * @param comfyRoot 含 models/ 的 ComfyUI 根目录；为 null 时按「未配置」处理（不抛异常）
     */
    public LocalModelCatalog(Path comfyRoot) {
        // 规范化：转绝对路径并消掉 . / ..，保证 getComfyRoot() 返回稳定可比较的路径
        this.comfyRoot = comfyRoot == null ? null : comfyRoot.toAbsolutePath().normalize();
        this.modelsDir = this.comfyRoot == null ? null : this.comfyRoot.resolve("models").normalize();
        this.snapshot = Snapshot.initial(); // 先放空快照：即使首次扫描失败也有可读的初始状态
        refresh(); // 构造即扫描（同步一次）：失败不抛异常，原因写进快照状态
    }

    // ---------------------------------------------------------------- 扫描 / 刷新

    /**
     * 同步重新扫描，与上一次成功快照比较，原子替换快照并返回差异。
     * 调用方：本模块 ModelRefreshService#refreshNow（定时/手动刷新）、
     * 模块 6 ComfyUIBackend#ensureModel（提交前校验发现模型缺失时重扫一次）、本类构造方法。
     *
     * <p>没有变化时返回 {@link ChangeSummary#empty(long)}（hasChanges=false），扫描时间仍会更新。
     * models 目录不存在属于「空结果」：清空列表、isAvailable=false、状态写明原因，并返回 removed。
     * 遍历过程中的 I/O / 运行时异常会记录到日志与 {@link #getStatus()}，保留上一次成功快照，返回
     * {@link ChangeSummary#failed(long, String)}，不向外抛。</p>
     */
    public ChangeSummary refresh() {
        synchronized (scanLock) { // 串行锁：定时刷新、手动刷新、提交前重扫不会同时改快照
            // ── 第 1 步：记下旧快照与本次扫描时间（差异要和「上一次」比）──
            Snapshot before = snapshot;
            long now = System.currentTimeMillis();
            // ── 第 2 步：前置检查——未配置 / 目录不存在都按「空结果」处理，不抛异常 ──
            if (modelsDir == null) {
                return setUnavailable(before, now, "未配置 ComfyUI 根目录（comfyRoot 为空）");
            }
            if (!Files.isDirectory(modelsDir)) {
                return setUnavailable(before, now, "模型目录不存在：" + modelsDir);
            }
            try {
                // ── 第 3 步：全量扫描 → 算指纹 → 与旧指纹比对 ──
                List<ModelEntry> entries = scanAll();
                String fingerprint = fingerprint(entries);
                if (fingerprint.equals(before.fingerprint)) {
                    // 指纹（路径 + 大小 + mtime）没变：不重建列表、不返回差异；只刷新扫描时间和状态。
                    snapshot = new Snapshot(before.byKind, before.all, now, true,
                        "模型目录可用：" + modelsDir, fingerprint, null);
                    return ChangeSummary.empty(now);
                }
                // ── 第 4 步：指纹变了——重建快照、一次性替换，再算新增/删除/修改差异 ──
                Snapshot after = buildSnapshot(entries, now, true, "模型目录可用：" + modelsDir, null);
                snapshot = after; // volatile 整体替换：读方要么看到旧版本要么看到新版本，不会看到半成品
                return diff(before, after, now);
            } catch (IOException | RuntimeException e) {
                // ── 第 5 步：异常兜底——保留上一次成功快照的内容，只把状态标记为失败 ──
                String message = describeError(e);
                snapshot = new Snapshot(before.byKind, before.all, now, false,
                    "扫描失败（保留上次快照 " + before.all.size() + " 个模型）：" + message,
                    before.fingerprint, message);
                Log.warn("模型目录扫描失败，保留上次成功快照：%s", message);
                return ChangeSummary.failed(now, message);
            }
        }
    }

    /**
     * 「目录不可用」的统一出口：建一个空列表、available=false 的新快照替换当前快照，
     * 并返回差异（原来有模型的话全部算 removed）。只被 refresh() 的两个前置检查分支调用。
     */
    private ChangeSummary setUnavailable(Snapshot before, long now, String status) {
        Snapshot after = buildSnapshot(List.of(), now, false, status, null);
        snapshot = after;
        return diff(before, after, now);
    }

    /**
     * 全量扫描：按 ModelKind 声明顺序 × 每类的根目录顺序递归遍历，过滤后收进列表并统一排序。
     * 只被 refresh() 调用；I/O 异常向上抛，由 refresh() 兜底保留旧快照。
     */
    private List<ModelEntry> scanAll() throws IOException {
        List<ModelEntry> entries = new ArrayList<>();
        // ComfyUI 的模型名是 kind 内的相对名；多根目录同名时只算一个可选项（目录按优先级遍历，先到先得）。
        Set<String> seenNames = new HashSet<>();
        // ── 双层循环：外层 5 个类别（枚举声明顺序），内层该类的每个根目录（ComfyUI 查找优先级顺序）──
        for (ModelKind kind : ModelKind.values()) {
            for (String directory : kind.getDirectories()) {
                Path root = modelsDir.resolve(directory);
                if (!Files.isDirectory(root)) {
                    continue; // 这类根目录不存在就跳过（比如没放放大模型），不影响其它类别
                }
                // walkFileTree 递归遍历：回调 preVisitDirectory（进目录前）/ visitFile（遇到文件）
                Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
                    @Override
                    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                        // 隐藏目录整棵跳过（SKIP_SUBTREE）；扫描根本身不检查，否则根被隐藏就全空了
                        if (!dir.equals(root) && isHiddenPath(dir)) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                        if (!isCandidateFile(file, attrs)) {
                            return FileVisitResult.CONTINUE; // 不收的文件直接跳过，继续遍历
                        }
                        Path absFile = file.toAbsolutePath().normalize();
                        // name = 相对「该 kind 根目录」的名字（ComfyUI 期望的写法，不带 diffusion_models/ 等前缀）
                        String name = root.relativize(absFile).toString();
                        if (!seenNames.add(kind.name() + "|" + name)) {
                            return FileVisitResult.CONTINUE; // add 返回 false = 优先根目录已收过同名模型，去重
                        }
                        // relativePath = 相对 models 目录（带 loras/ 等前缀），用于日志与 contains 宽松匹配
                        String relativePath = modelsDir.relativize(absFile).toString();
                        long size;
                        long mtime;
                        if (attrs.isRegularFile()) {
                            size = attrs.size(); // 普通文件：遍历时的属性快照里直接有大小/mtime，不用再查磁盘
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
        // ── 统一排序：类别声明顺序 → 忽略大小写展示名 → 原样展示名（保证指纹与界面顺序稳定）──
        entries.sort(ENTRY_ORDER);
        return entries;
    }

    /**
     * 判断遍历到的文件是否该收进快照：非忽略名/非隐藏、是普通文件（或指向普通文件的符号链接）、
     * 扩展名在白名单内。只被 scanAll() 的 visitFile 回调调用。
     */
    private static boolean isCandidateFile(Path file, BasicFileAttributes attrs) {
        Path fileNamePath = file.getFileName();
        if (fileNamePath == null) {
            return false; // 根路径没有文件名，无从判断，不收
        }
        String fileName = fileNamePath.toString();
        if (isIgnoredName(fileName) || isHiddenPath(file)) {
            return false; // 临时文件/备份/隐藏文件一律不收
        }
        if (!attrs.isRegularFile()) {
            if (!attrs.isSymbolicLink() || !Files.isRegularFile(file)) {
                return false; // 目录符号链接不跟随（防环），目标不是普通文件的也跳过
            }
        }
        return hasSupportedExtension(fileName.toLowerCase(Locale.ROOT));
    }

    /**
     * 文件名是否该忽略：点开头（隐藏）、~ 结尾（备份）、含临时标记（.part/.tmp 等，
     * 出现在结尾或中间段都算，如 foo.tmp.safetensors）。被 isCandidateFile 调用；
     * 包级可见（无 private 修饰），同包代码可直接调用。
     */
    static boolean isIgnoredName(String fileName) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (lower.startsWith(".")) {
            return true; // 点开头 = 隐藏文件
        }
        if (lower.endsWith("~")) {
            return true; // ~ 结尾 = 编辑器备份
        }
        for (String marker : TEMP_MARKERS) {
            // 两种形态都拦：x.safetensors.part（下载中）与 z.part.safetensors（中间态）
            if (lower.endsWith(marker) || lower.contains(marker + ".")) {
                return true;
            }
        }
        return false;
    }

    /** 扩展名白名单匹配（入参须已转小写）；被 isCandidateFile 调用。 */
    private static boolean hasSupportedExtension(String lowerFileName) {
        for (String extension : SUPPORTED_EXTENSIONS) {
            if (lowerFileName.endsWith(extension)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 路径是否隐藏：文件名点开头，或系统隐藏属性（Files.isHidden，对应 Windows 的 hidden 属性）。
     * 被 scanAll 的目录回调与 isCandidateFile 调用；查询失败时按「不隐藏」处理，宁可多收不漏收。
     */
    private static boolean isHiddenPath(Path path) {
        Path fileName = path.getFileName();
        if (fileName != null && fileName.toString().startsWith(".")) {
            return true; // 点开头跨平台都算隐藏
        }
        try {
            return Files.isHidden(path);
        } catch (IOException e) {
            return false; // 查不到属性就当不隐藏，不因属性查询失败丢模型
        }
    }

    // ---------------------------------------------------------------- 快照 / 指纹 / 差异

    /**
     * 把扫描结果打包成不可变快照：总列表 List.copyOf、按类别分组进 EnumMap、再算整体指纹。
     * 被 refresh()（指纹变化时）与 setUnavailable()（空快照）调用。
     */
    private static Snapshot buildSnapshot(List<ModelEntry> entries, long scanTime, boolean available,
                                          String status, String error) {
        // ── 第 1 步：总列表做不可变副本（调用方拿到后改不动）──
        List<ModelEntry> all = List.copyOf(entries);
        // ── 第 2 步：按类别分组（EnumMap 以枚举为键，比 HashMap 更省更快）──
        EnumMap<ModelKind, List<ModelEntry>> byKind = new EnumMap<>(ModelKind.class);
        for (ModelKind kind : ModelKind.values()) {
            List<ModelEntry> list = new ArrayList<>();
            for (ModelEntry entry : all) {
                if (entry.getKind() == kind) {
                    list.add(entry);
                }
            }
            byKind.put(kind, List.copyOf(list)); // 每个分类列表也是不可变副本
        }
        // ── 第 3 步：Map 再包只读壳，组装快照（指纹此刻计算，与列表内容一一对应）──
        Map<ModelKind, List<ModelEntry>> immutableByKind = Collections.unmodifiableMap(byKind);
        return new Snapshot(immutableByKind, all, scanTime, available, status, fingerprint(all), error);
    }

    /**
     * 对「(kind, 相对 models 路径, size, mtime)」按稳定顺序做 SHA-256。
     * entries 必须已按 ENTRY_ORDER 排序。
     * 被 refresh()（与旧指纹比对）和 buildSnapshot()（写入快照）调用；
     * 指纹相同 = 目录内容没变，可跳过重建列表与差异通知。
     */
    private static String fingerprint(List<ModelEntry> entries) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (ModelEntry entry : entries) {
                // 每条模型一行「类别\t路径\t大小\tmtime」；顺序固定 → 同样的目录必得同样的指纹
                String line = entry.getKind().name() + '\t'
                    + entry.getRelativePath() + '\t'
                    + entry.getSize() + '\t'
                    + entry.getMtime() + '\n';
                digest.update(line.getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(digest.digest()); // 摘要转十六进制文本，方便 equals 比对
        } catch (NoSuchAlgorithmException e) {
            // 标准 JDK 必带 SHA-256；这里只是退化路径，仍然提供可比较的文本指纹。
            StringBuilder fallback = new StringBuilder();
            for (ModelEntry entry : entries) {
                fallback.append(entry.getFingerprint()).append('\n');
            }
            return fallback.toString();
        }
    }

    /**
     * 比较新旧快照，产出 ChangeSummary：新出现 = added；同路径但 size/mtime 变了 = changed
     * （附 before/after 对照）；旧有新无 = removed。被 refresh() 与 setUnavailable() 调用。
     */
    private static ChangeSummary diff(Snapshot before, Snapshot after, long scanTime) {
        // ── 第 1 步：新旧列表各按「kind|相对路径」建索引，便于快速查「以前有没有」──
        Map<String, ModelEntry> oldByKey = indexByPath(before.all);
        Map<String, ModelEntry> newByKey = indexByPath(after.all);
        List<ModelEntry> added = new ArrayList<>();
        List<ModelEntry> changed = new ArrayList<>();
        List<ChangeSummary.Modification> modifications = new ArrayList<>();
        // ── 第 2 步：遍历新列表——旧索引没有 = 新增；有但大小/mtime 变了 = 修改 ──
        // 套一层 TreeMap 按键排序：差异输出顺序稳定，不受 HashMap 无序影响
        for (Map.Entry<String, ModelEntry> en : new TreeMap<>(newByKey).entrySet()) {
            ModelEntry previous = oldByKey.get(en.getKey());
            ModelEntry next = en.getValue();
            if (previous == null) {
                added.add(next);
            } else if (previous.getSize() != next.getSize() || previous.getMtime() != next.getMtime()) {
                // 路径没变但内容变了：changed 存「变更后」条目，modifications 存前后对照
                changed.add(next);
                modifications.add(new ChangeSummary.Modification(previous, next));
            }
        }
        // ── 第 3 步：遍历旧列表——新索引里没有 = 被删除 ──
        List<ModelEntry> removed = new ArrayList<>();
        for (Map.Entry<String, ModelEntry> en : new TreeMap<>(oldByKey).entrySet()) {
            if (!newByKey.containsKey(en.getKey())) {
                removed.add(en.getValue());
            }
        }
        // ── 第 4 步：打包差异（error=null 表示本次扫描成功）──
        return new ChangeSummary(scanTime, added, removed, changed, modifications, null);
    }

    /** 按「kind|相对 models 路径」建索引，供 diff() 快速判断条目新旧。 */
    private static Map<String, ModelEntry> indexByPath(List<ModelEntry> entries) {
        Map<String, ModelEntry> map = new HashMap<>();
        for (ModelEntry entry : entries) {
            // relativePath 已包含类别目录（loras/... 等），这里再带 kind 更保险。
            map.put(entry.getKind().name() + "|" + entry.getRelativePath(), entry);
        }
        return map;
    }

    /** 异常 → 「类名：消息」的简述，写进状态与日志（消息为空时只留类名）。 */
    private static String describeError(Throwable error) {
        String message = error.getMessage();
        return error.getClass().getSimpleName() + (message == null || message.isBlank() ? "" : "：" + message);
    }

    // ---------------------------------------------------------------- 只读 API

    // 以下只读 API 全部直接读当前 volatile 快照：不加锁，也不会读到「扫了一半」的中间状态。

    /**
     * 某个类别的模型（不可变列表，可能为空；kind 为 null 时返回空列表）。
     * 消费方：模块 6 ComfyUIBackend#availableModels / #refreshLocalChoices（底模下拉与默认选择）、
     * 模块 11 MainFrame 与本模块 ModelCatalogDialog#fill（界面展示）。
     */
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
     * 调用方：模块 6 ComfyUIBackend#ensureModel 提交前校验「模型仍在目录里」，
     * 本模块 LocalModelCatalogSelfTest 也用它断言扫描结果。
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
            // 两种写法都认：展示名（kind 相对、正斜杠）或 models 相对路径（同样规范化后比）
            if (entry.getDisplayName().equals(wanted) || normalizeName(entry.getRelativePath()).equals(wanted)) {
                return true;
            }
        }
        return false;
    }

    /** 去首尾空白 + 反斜杠转正斜杠，让 contains 对两种写法、两种分隔符都能比。 */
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
        // 七个字段一起构成「某个时刻的完整扫描结果」；全部 final，构造后不可改
        final Map<ModelKind, List<ModelEntry>> byKind;
        final List<ModelEntry> all;
        final long lastScanTime;
        final boolean available;
        final String status;
        final String fingerprint;
        final String lastError;

        /** 只做字段赋值；「不可变」靠 final 字段 + 外部传入的不可变集合共同保证。 */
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

        /** 构造时的起点快照：各类别空列表、时间 0、状态「尚未扫描」；紧接着的 refresh() 会替换它。 */
        static Snapshot initial() {
            EnumMap<ModelKind, List<ModelEntry>> empty = new EnumMap<>(ModelKind.class);
            for (ModelKind kind : ModelKind.values()) {
                empty.put(kind, List.of());
            }
            return new Snapshot(Collections.unmodifiableMap(empty), List.of(), 0L, false, "尚未扫描", "", null);
        }
    }
}
