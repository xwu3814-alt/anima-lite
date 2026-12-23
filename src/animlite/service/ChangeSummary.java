package animlite.service;

import animlite.model.ModelEntry;

import java.util.List;

/**
 * 一次模型扫描相对上一次成功快照的差异（不可变）。
 *
 * <ul>
 *   <li>{@link #getAdded()}：新出现的模型条目（kind + 模型名以前没有）。</li>
 *   <li>{@link #getRemoved()}：消失的模型条目（上一次快照里有、这次没有）。</li>
 *   <li>{@link #getChanged()}：同一路径但 size 或 mtime 变了的「变更后」新条目。</li>
 *   <li>{@link #getModifications()}：与 changed 一一对应的 before/after 对照。</li>
 *   <li>{@link #getError()}：扫描失败时的中文错误信息；成功为 null。</li>
 * </ul>
 *
 * 扫描失败（I/O 异常）不是「有变化」：此时 added/removed/changed 均为空，
 * {@link #hasChanges()} 为 false，{@link #isFailed()} 为 true。
 */
public final class ChangeSummary {

    private final long scanTime;
    private final List<ModelEntry> added;
    private final List<ModelEntry> removed;
    private final List<ModelEntry> changed;
    private final List<Modification> modifications;
    private final String error;

    public ChangeSummary(long scanTime, List<ModelEntry> added, List<ModelEntry> removed,
                         List<ModelEntry> changed, List<Modification> modifications, String error) {
        this.scanTime = scanTime;
        this.added = added == null ? List.of() : List.copyOf(added);
        this.removed = removed == null ? List.of() : List.copyOf(removed);
        this.changed = changed == null ? List.of() : List.copyOf(changed);
        this.modifications = modifications == null ? List.of() : List.copyOf(modifications);
        this.error = error;
    }

    /** 没有变化、也没有失败的空差异（例如 refreshNow 时指纹未变）。 */
    public static ChangeSummary empty(long scanTime) {
        return new ChangeSummary(scanTime, List.of(), List.of(), List.of(), List.of(), null);
    }

    /** 扫描失败的差异：没有任何变化列表，只有 error。 */
    public static ChangeSummary failed(long scanTime, String error) {
        String message = error == null || error.isBlank() ? "未知错误" : error;
        return new ChangeSummary(scanTime, List.of(), List.of(), List.of(), List.of(), message);
    }

    /** 本次扫描完成时间（epoch 毫秒）。 */
    public long getScanTime() {
        return scanTime;
    }

    public List<ModelEntry> getAdded() {
        return added;
    }

    public List<ModelEntry> getRemoved() {
        return removed;
    }

    /** 变更后的新条目（变更前见 {@link #getModifications()}）。 */
    public List<ModelEntry> getChanged() {
        return changed;
    }

    /** 与 changed 同序的 before/after 对照。 */
    public List<Modification> getModifications() {
        return modifications;
    }

    public int getAddedCount() {
        return added.size();
    }

    public int getRemovedCount() {
        return removed.size();
    }

    public int getChangedCount() {
        return changed.size();
    }

    /** added + removed + changed 的总条数（不是去重后的文件数）。 */
    public int getTotalCount() {
        return added.size() + removed.size() + changed.size();
    }

    /** 是否有新增/删除/修改（失败时恒为 false）。 */
    public boolean hasChanges() {
        return !added.isEmpty() || !removed.isEmpty() || !changed.isEmpty();
    }

    /** 是否扫描失败（error != null）。 */
    public boolean isFailed() {
        return error != null;
    }

    public String getError() {
        return error;
    }

    @Override
    public String toString() {
        if (error != null) {
            return "ChangeSummary{failed=" + error + "}";
        }
        return "ChangeSummary{scanTime=" + scanTime
            + ", added=" + added.size()
            + ", removed=" + removed.size()
            + ", changed=" + changed.size() + "}";
    }

    /** 同一路径条目的变化前后对照。 */
    public static final class Modification {
        private final ModelEntry before;
        private final ModelEntry after;

        public Modification(ModelEntry before, ModelEntry after) {
            this.before = before;
            this.after = after;
        }

        public ModelEntry getBefore() {
            return before;
        }

        public ModelEntry getAfter() {
            return after;
        }

        @Override
        public String toString() {
            return String.valueOf(before) + " -> " + after;
        }
    }
}
