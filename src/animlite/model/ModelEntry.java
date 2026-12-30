package animlite.model;

import java.nio.file.Path;
import java.util.Objects;

/**
 * ═══ 模块 3 · 数据模型与角色库 ═══
 *
 * 【一句话】扫描到的一个本地模型文件（不可变值对象）：类别 + 三种路径名 + 大小 / 修改时间，
 *           区分「提交给 ComfyUI 的名」与「界面展示名」，大小 + mtime 构成变化指纹。
 * 【主流程位置】上游：模块 10 LocalModelCatalog#scanAll 递归扫盘构造它；
 *              下游：模块 6 ComfyUIBackend#refreshLocalChoices / #ensureModel 用 getName() 选模 / 校验，
 *              模块 10 LocalModelCatalog#diff / #fingerprint 用大小 / mtime / getFingerprint 做变化检测，
 *              模块 11 ModelCatalogDialog / Main#printLocalModels 用 getDisplayName() 展示。
 * 【课程知识点】不可变值对象、Objects.requireNonNull 防御式校验、instanceof 模式匹配（Java 16+）、
 *              equals / hashCode 成对覆写（值语义）、路径分隔符处理。
 * 【建议读法】类头 ul 列表（三种名字的区别，重点）→ 构造器（校验 + displayName 换算）
 *              → getFingerprint()（变化检测）→ equals / hashCode（值语义）。
 *
 * <ul>
 *   <li>{@link #getName()}：可直接交给 ComfyUI 的模型名，相对该 kind 的模型根目录。
 *       例如 LoraLoader 的 lora_name 是 {@code Anima\工具\加速\x.safetensors}
 *       （Windows 上保留反斜杠，且不含 {@code loras\ } 前缀），UNETLoader 的
 *       unet_name 是 {@code anima_baseV10.safetensors}（不含 {@code diffusion_models\} 前缀）。</li>
 *   <li>{@link #getDisplayName()}：name 换成正斜杠后的展示名，只用于界面；提交给 ComfyUI 用 getName()。</li>
 *   <li>{@link #getRelativePath()}：相对 {@code comfyRoot/models} 的路径（含 {@code loras\} 这一层，
 *       例如 {@code loras\Anima\工具\加速\x.safetensors}），用于日志、排错和 contains 的宽松匹配。</li>
 *   <li>{@link #getFile()}：磁盘上的绝对路径（规范化）。</li>
 *   <li>{@link #getSize()} / {@link #getMtime()}：字节数与最后修改时间（epoch 毫秒），一起构成变化指纹。</li>
 * </ul>
 */
public final class ModelEntry {

    // ── 全 final：扫描结果一旦构造就冻结，重扫产出新实例而非改旧实例 ──
    private final ModelKind kind;        // 模型类别（决定扫描根目录与提交节点类型）
    private final String name;           // ComfyUI 期望名：相对该 kind 根目录，保留本机分隔符
    private final String displayName;    // 正斜杠展示名：构造时由 name 换算，仅供界面
    private final String relativePath;   // 相对 comfyRoot/models 的路径（含类别目录层）
    private final Path file;             // 磁盘绝对路径（规范化）
    private final long size;             // 文件字节数
    private final long mtime;            // 最后修改时间（epoch 毫秒）

    /**
     * 构造一个模型条目。调用方：模块 10 LocalModelCatalog#scanAll（扫盘时逐个 new）。
     *
     * @param kind         模型类别
     * @param name         ComfyUI 期望的模型名（相对该 kind 的扫描根目录，保留本机分隔符）
     * @param relativePath 相对 models 目录的路径（保留本机分隔符）
     * @param file         模型文件的绝对路径
     * @param size         文件字节数
     * @param mtime        最后修改时间（epoch 毫秒）
     */
    public ModelEntry(ModelKind kind, String name, String relativePath, Path file, long size, long mtime) {
        // ── 防御式校验：引用字段用 requireNonNull（null 即抛 NPE 带字段名），名字 / 大小用中文 IAE ──
        this.kind = Objects.requireNonNull(kind, "kind");
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("模型名不能为空");
        }
        this.name = name;
        this.displayName = name.replace('\\', '/'); // 反斜杠 → 正斜杠：界面展示统一风格（提交仍用 name）
        this.relativePath = Objects.requireNonNull(relativePath, "relativePath");
        this.file = Objects.requireNonNull(file, "file");
        if (size < 0) {
            throw new IllegalArgumentException("size 不能为负数：" + size);
        }
        this.size = size;
        this.mtime = mtime; // mtime 不校验：文件系统给什么存什么
    }

    /** 琐碎 getter 一组（getKind / getSize）：返回 final 字段，无副作用。 */
    public ModelKind getKind() {
        return kind;
    }

    /** ComfyUI 期望的模型名（原生分隔符；Windows 上是反斜杠）。 */
    public String getName() {
        return name;
    }

    /** 正斜杠展示名（仅供界面显示；不要拿它提交到 Windows 上的 ComfyUI）。 */
    public String getDisplayName() {
        return displayName;
    }

    /** 相对 comfyRoot/models 的路径（原生分隔符）。 */
    public String getRelativePath() {
        return relativePath;
    }

    /** 模型文件的绝对路径（规范化）。 */
    public Path getFile() {
        return file;
    }

    public long getSize() {
        return size;
    }

    /** 最后修改时间，epoch 毫秒。 */
    public long getMtime() {
        return mtime;
    }

    /** getMtime() 的别名，语义更直白。 */
    public long getMtimeMillis() {
        return mtime;
    }

    /**
     * 单条目的变化指纹文本：类别 + 相对 models 路径 + 大小 + mtime。
     * 调用方：模块 10 LocalModelCatalog#fingerprint（无哈希可用时的逐条拼接兜底）——
     * 文件内容 / 时间任一变化，指纹文本就变，据此判断「模型库变没变」。
     */
    public String getFingerprint() {
        return kind.name() + "|" + relativePath + "|" + size + "|" + mtime;
    }

    /**
     * 值语义相等：六个字段全同才算同一条目（大小 / mtime 变 = 内容变 = 不相等）。
     * instanceof 模式匹配（Java 16+）：类型判断 + 强转 + 绑定变量 other 一步完成。
     * 与 hashCode 成对覆写：保证「相等对象哈希必同」，可安全进 HashMap / HashSet。
     */
    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true; // 自反：同一引用直接相等
        }
        if (!(o instanceof ModelEntry other)) {
            return false; // 类型不符（含 null）直接不等
        }
        // 先比基本类型（廉价），再比字符串 / 路径（较贵）——短路求值省开销
        return size == other.size
            && mtime == other.mtime
            && kind == other.kind
            && name.equals(other.name)
            && relativePath.equals(other.relativePath)
            && file.equals(other.file);
    }

    /** 与 equals 配套：六字段一起哈希（Objects.hash 自动处理 null）。 */
    @Override
    public int hashCode() {
        return Objects.hash(kind, name, relativePath, file, size, mtime);
    }

    /** 日志 / 自检打印：「[类别] 展示名 (大小 B, mtime=…)」。 */
    @Override
    public String toString() {
        return "[" + kind + "] " + displayName + " (" + size + " B, mtime=" + mtime + ")";
    }
}
