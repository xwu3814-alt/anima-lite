package animlite.model;

import java.nio.file.Path;
import java.util.Objects;

/**
 * 扫描到的一个本地模型文件（不可变值对象）。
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

    private final ModelKind kind;
    private final String name;
    private final String displayName;
    private final String relativePath;
    private final Path file;
    private final long size;
    private final long mtime;

    /**
     * @param kind         模型类别
     * @param name         ComfyUI 期望的模型名（相对该 kind 的扫描根目录，保留本机分隔符）
     * @param relativePath 相对 models 目录的路径（保留本机分隔符）
     * @param file         模型文件的绝对路径
     * @param size         文件字节数
     * @param mtime        最后修改时间（epoch 毫秒）
     */
    public ModelEntry(ModelKind kind, String name, String relativePath, Path file, long size, long mtime) {
        this.kind = Objects.requireNonNull(kind, "kind");
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("模型名不能为空");
        }
        this.name = name;
        this.displayName = name.replace('\\', '/');
        this.relativePath = Objects.requireNonNull(relativePath, "relativePath");
        this.file = Objects.requireNonNull(file, "file");
        if (size < 0) {
            throw new IllegalArgumentException("size 不能为负数：" + size);
        }
        this.size = size;
        this.mtime = mtime;
    }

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

    /** 单条目的变化指纹文本：类别 + 相对 models 路径 + 大小 + mtime。 */
    public String getFingerprint() {
        return kind.name() + "|" + relativePath + "|" + size + "|" + mtime;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof ModelEntry other)) {
            return false;
        }
        return size == other.size
            && mtime == other.mtime
            && kind == other.kind
            && name.equals(other.name)
            && relativePath.equals(other.relativePath)
            && file.equals(other.file);
    }

    @Override
    public int hashCode() {
        return Objects.hash(kind, name, relativePath, file, size, mtime);
    }

    @Override
    public String toString() {
        return "[" + kind + "] " + displayName + " (" + size + " B, mtime=" + mtime + ")";
    }
}
