package animlite.service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * ═══ 模块 9 · 词库与润色 ═══
 *
 * 【一句话】一次 LLM 润色的不可变结果对象：状态（OK/REJECTED/ERROR）+ 原文/建议/负面建议/
 *           说明 + 自动算好的「新增/移除标签」diff，界面拿它直接渲染，不用再加工。
 * 【主流程位置】上游：PromptPolishService 的 polish()/parseResponse() 通过三个静态工厂
 *              （ok/rejected/error）构造它；下游：PromptPolishDialog#showResult 按状态分支展示、
 *              Main#runPolishCli 逐项打印。它是服务层与界面层之间的「数据合同」。
 * 【课程知识点】不可变对象（final 字段 + List.copyOf 防御性拷贝）、静态工厂方法替代公开构造、
 *              枚举状态机、LinkedHashSet 去重保序做集合差集。
 * 【建议读法】先看三个静态工厂（ok/rejected/error，结果的三种来源），再看私有构造里
 *              的 diff 计算（added/removed 怎么来的），getter 一组扫过即可。
 *
 * <p>一次提示词润色的结果。</p>
 *
 * <p>三种状态：
 *   - OK：模型调用成功，suggestion 是建议文本（还没有写回界面，用户点“采用”才生效）；
 *   - REJECTED：输入或输出未通过文本校验；
 *   - ERROR：未配置 / 网络失败 / 响应格式不对等。</p>
 */
public final class PolishResult {

    /** 结果状态：OK 成功有建议 / REJECTED 被安全校验拦截 / ERROR 其它失败。 */
    public enum Status {
        OK, REJECTED, ERROR
    }

    // ── 全部 final：构造后不可变，跨线程（后台润色线程 → EDT）传递无需加锁 ──
    private final Status status;
    private final String original;           // 用户原始草稿（trim 后）
    private final String suggestion;         // 正面建议标签串（仅 OK 时非空）
    private final String negativeSuggestion; // 负面建议标签串（可为空；本版不自动写入界面）
    private final String notes;              // 模型的一句中文说明
    private final String message;            // 失败/拦截原因（OK 时为空串）
    private final String model;              // 实际调用的模型名（OK 时有值）
    private final List<String> warnings;     // 给用户的固定提醒（身份边界/不自动提交）
    private final List<String> addedTags;    // 建议相对原文新增的标签（构造时算好）
    private final List<String> removedTags;  // 原文里被建议替换掉的标签（构造时算好）

    /**
     * 私有全参构造：只被三个静态工厂调用。
     * 所有字符串 null 归一为空串、列表做防御性拷贝（List.copyOf 返回不可变列表），
     * 并在构造时一次性算好 added/removed 标签 diff——之后 getter 零计算。
     */
    private PolishResult(Status status, String original, String suggestion, String negativeSuggestion,
                         String notes, String message, String model, List<String> warnings) {
        this.status = status;
        this.original = original == null ? "" : original;
        this.suggestion = suggestion == null ? "" : suggestion;
        this.negativeSuggestion = negativeSuggestion == null ? "" : negativeSuggestion;
        this.notes = notes == null ? "" : notes;
        this.message = message == null ? "" : message;
        this.model = model == null ? "" : model;
        this.warnings = warnings == null ? List.of() : List.copyOf(warnings);

        // ── diff 计算：原文标签集 vs 建议标签集，双向求差 ──
        Set<String> before = splitTags(this.original);
        Set<String> after = splitTags(this.suggestion);
        List<String> added = new ArrayList<>();
        for (String tag : after) {
            if (!before.contains(tag)) {
                added.add(tag); // 建议里有、原文没有 = 新增
            }
        }
        List<String> removed = new ArrayList<>();
        for (String tag : before) {
            if (!after.contains(tag)) {
                removed.add(tag); // 原文有、建议没有 = 被替换掉
            }
        }
        this.addedTags = List.copyOf(added);
        this.removedTags = List.copyOf(removed);
    }

    /**
     * 成功工厂：PromptPolishService 解析并通过输出检查后调用。
     * 固定附两条 warnings，把「不改身份、不自动提交」的承诺明示给用户（对话框逐条显示）。
     */
    public static PolishResult ok(String original, String suggestion, String negativeSuggestion,
                                  String notes, String model) {
        List<String> warnings = new ArrayList<>();
        warnings.add("只润色创作层；角色身份块没有改动，模型也不会改它。");
        warnings.add("采用前请核对词义与画面是否相符；不会自动提交出图。");
        return new PolishResult(Status.OK, original, suggestion, negativeSuggestion, notes, "", model, warnings);
    }

    /** 拦截工厂：输入或输出命中 SafetyGuard 时调用；无建议文本，只有中文原因。 */
    public static PolishResult rejected(String original, String message) {
        return new PolishResult(Status.REJECTED, original, "", "", "", message, "", List.of());
    }

    /** 失败工厂：空草稿/未配置/HTTP 错/解析错等一切非拦截失败；无建议文本，只有中文原因。 */
    public static PolishResult error(String original, String message) {
        return new PolishResult(Status.ERROR, original, "", "", "", message, "", List.of());
    }

    /** 英文标签串（含少量中文）按逗号/换行拆分，统一小写后做增删对比。 */
    private static Set<String> splitTags(String text) {
        Set<String> out = new LinkedHashSet<>(); // 去重 + 保序：diff 列表按出现顺序展示
        if (text == null) {
            return out;
        }
        for (String part : text.split("[,\\n]")) { // 正则字符类：逗号或换行都算分隔符
            // Locale.ROOT 避免土耳其语等区域的大小写陷阱；连续空白折叠成一个空格再比较
            String tag = part.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
            if (!tag.isEmpty()) {
                out.add(tag);
            }
        }
        return out;
    }

    // ── 只读 getter 一组：状态判断 + 各字段原样返回（列表已是不可变的，直接给引用安全）──

    /** 当前状态枚举。 */
    public Status getStatus() {
        return status;
    }

    /** 是否成功（界面据此启用「采用」按钮）。 */
    public boolean isSuccess() {
        return status == Status.OK;
    }

    /** 是否被安全校验拦截。 */
    public boolean isRejected() {
        return status == Status.REJECTED;
    }

    /** 是否失败（未配置/网络/解析等）。 */
    public boolean isError() {
        return status == Status.ERROR;
    }

    /** 用户原始草稿。 */
    public String getOriginal() {
        return original;
    }

    /** 正面建议标签串（仅 OK 非空）。 */
    public String getSuggestion() {
        return suggestion;
    }

    /** 负面建议标签串（可为空）。 */
    public String getNegativeSuggestion() {
        return negativeSuggestion;
    }

    /** 模型的中文说明。 */
    public String getNotes() {
        return notes;
    }

    /** 失败/拦截的中文原因（OK 时空串）。 */
    public String getMessage() {
        return message;
    }

    /** 实际调用的模型名。 */
    public String getModel() {
        return model;
    }

    /** 固定提醒列表（身份边界/不自动提交）。 */
    public List<String> getWarnings() {
        return warnings;
    }

    /** 新增标签列表（建议有、原文没有）。 */
    public List<String> getAddedTags() {
        return addedTags;
    }

    /** 被替换掉的原标签列表（原文有、建议没有）。 */
    public List<String> getRemovedTags() {
        return removedTags;
    }
}