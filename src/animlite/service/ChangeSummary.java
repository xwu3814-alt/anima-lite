package animlite.service;

import animlite.model.ModelEntry;

import java.util.List;

/**
 * ═══ 模块 9 · 词库与润色 ═══
 *
 * 【一句话】一次本地模型扫描相对上一次成功快照的差异报告（不可变）：新增/删除/变更三类
 *           条目清单 + before/after 对照 + 失败原因，「没变化」和「扫描失败」是两种明确区分的状态。
 * 【主流程位置】上游：LocalModelCatalog（模块 2 本地模型目录）扫描后构造它；
 *              下游：模型管理界面按 hasChanges()/isFailed() 决定提示「有 N 项变化」还是「扫描失败」。
 *              （本类属模型扫描链路，随本次注释批次一并覆盖。）
 * 【课程知识点】不可变值对象（final 字段 + List.copyOf）、静态工厂（empty/failed）、
 *              嵌套静态类（Modification 对照对）、失败与空结果的语义区分。
 * 【建议读法】先看类 javadoc 的五个字段语义，再看 empty()/failed() 两个工厂，
 *              然后 hasChanges()/isFailed() 的判定，getter 一组扫过即可。
 *
 * <p>一次模型扫描相对上一次成功快照的差异（不可变）。</p>
 *
 * <ul>
 *   <li>{@link #getAdded()}：新出现的模型条目（kind + 模型名以前没有）。</li>
 *   <li>{@link #getRemoved()}：消失的模型条目（上一次快照里有、这次没有）。</li>
 *   <li>{@link #getChanged()}：同一路径但 size 或 mtime 变了的「变更后」新条目。</li>
 *   <li>{@link #getModifications()}：与 changed 一一对应的 before/after 对照。</li>
 *   <li>{@link #getError()}：扫描失败时的中文错误信息；成功为 null。</li>
 * </ul>
 *
 * <p>扫描失败（I/O 异常）不是「有变化」：此时 added/removed/changed 均为空，
 * {@link #hasChanges()} 为 false，{@link #isFailed()} 为 true。</p>
 */
public final class ChangeSummary {

    // ── 全部 final：构造后不可变；列表一律防御性拷贝成不可变列表 ──
    private final long scanTime;                    // 本次扫描完成时刻（epoch 毫秒）
    private final List<ModelEntry> added;           // 新增条目
    private final List<ModelEntry> removed;         // 删除条目
    private final List<ModelEntry> changed;         // 变更后的新条目（变更前在 modifications 里）
    private final List<Modification> modifications; // 与 changed 同序的 before/after 对照
    private final String error;                     // 失败原因；成功为 null（注意不是空串）

    /**
     * 全参构造：调用方是 LocalModelCatalog 的扫描逻辑及下面两个静态工厂。
     * 四个列表 null 归一为空列表并 List.copyOf（外部后续改原列表不影响本对象）。
     */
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
        // 空白原因兜底成「未知错误」，保证 isFailed() 语义（error != null）成立
        String message = error == null || error.isBlank() ? "未知错误" : error;
        return new ChangeSummary(scanTime, List.of(), List.of(), List.of(), List.of(), message);
    }

    /** 本次扫描完成时间（epoch 毫秒）。 */
    public long getScanTime() {
        return scanTime;
    }

    // ── 只读 getter 一组：各差异清单原样返回（已是不可变列表，直接给引用安全）──

    /** 新增的模型条目。 */
    public List<ModelEntry> getAdded() {
        return added;
    }

    /** 消失的模型条目。 */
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

    /** 新增条数。 */
    public int getAddedCount() {
        return added.size();
    }

    /** 删除条数。 */
    public int getRemovedCount() {
        return removed.size();
    }

    /** 变更条数。 */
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

    /** 失败原因（成功为 null）。 */
    public String getError() {
        return error;
    }

    /** 日志友好的一行摘要：失败只报原因，成功报三类条数。 */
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
        private final ModelEntry before; // 上一次快照里的旧条目
        private final ModelEntry after;  // 本次扫描的新条目（size/mtime 已变）

        /** 由扫描逻辑在发现同路径条目属性变化时构造，与 changed 列表同序追加。 */
        public Modification(ModelEntry before, ModelEntry after) {
            this.before = before;
            this.after = after;
        }

        /** 变更前条目。 */
        public ModelEntry getBefore() {
            return before;
        }

        /** 变更后条目。 */
        public ModelEntry getAfter() {
            return after;
        }

        /** 「旧 -> 新」一行对照，日志/调试用。 */
        @Override
        public String toString() {
            return String.valueOf(before) + " -> " + after;
        }
    }
}