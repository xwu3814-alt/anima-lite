package animlite.service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 一次提示词润色的结果。
 *
 * 三种状态：
 *   - OK：模型调用成功，suggestion 是建议文本（还没有写回界面，用户点“采用”才生效）；
 *   - REJECTED：输入或输出未通过文本校验；
 *   - ERROR：未配置 / 网络失败 / 响应格式不对等。
 */
public final class PolishResult {

    public enum Status {
        OK, REJECTED, ERROR
    }

    private final Status status;
    private final String original;
    private final String suggestion;
    private final String negativeSuggestion;
    private final String notes;
    private final String message;
    private final String model;
    private final List<String> warnings;
    private final List<String> addedTags;
    private final List<String> removedTags;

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

        Set<String> before = splitTags(this.original);
        Set<String> after = splitTags(this.suggestion);
        List<String> added = new ArrayList<>();
        for (String tag : after) {
            if (!before.contains(tag)) {
                added.add(tag);
            }
        }
        List<String> removed = new ArrayList<>();
        for (String tag : before) {
            if (!after.contains(tag)) {
                removed.add(tag);
            }
        }
        this.addedTags = List.copyOf(added);
        this.removedTags = List.copyOf(removed);
    }

    public static PolishResult ok(String original, String suggestion, String negativeSuggestion,
                                  String notes, String model) {
        List<String> warnings = new ArrayList<>();
        warnings.add("只润色创作层；角色身份块没有改动，模型也不会改它。");
        warnings.add("采用前请核对词义与画面是否相符；不会自动提交出图。");
        return new PolishResult(Status.OK, original, suggestion, negativeSuggestion, notes, "", model, warnings);
    }

    public static PolishResult rejected(String original, String message) {
        return new PolishResult(Status.REJECTED, original, "", "", "", message, "", List.of());
    }

    public static PolishResult error(String original, String message) {
        return new PolishResult(Status.ERROR, original, "", "", "", message, "", List.of());
    }

    /** 英文标签串（含少量中文）按逗号/换行拆分，统一小写后做增删对比。 */
    private static Set<String> splitTags(String text) {
        Set<String> out = new LinkedHashSet<>();
        if (text == null) {
            return out;
        }
        for (String part : text.split("[,\\n]")) {
            String tag = part.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
            if (!tag.isEmpty()) {
                out.add(tag);
            }
        }
        return out;
    }

    public Status getStatus() {
        return status;
    }

    public boolean isSuccess() {
        return status == Status.OK;
    }

    public boolean isRejected() {
        return status == Status.REJECTED;
    }

    public boolean isError() {
        return status == Status.ERROR;
    }

    public String getOriginal() {
        return original;
    }

    public String getSuggestion() {
        return suggestion;
    }

    public String getNegativeSuggestion() {
        return negativeSuggestion;
    }

    public String getNotes() {
        return notes;
    }

    public String getMessage() {
        return message;
    }

    public String getModel() {
        return model;
    }

    public List<String> getWarnings() {
        return warnings;
    }

    public List<String> getAddedTags() {
        return addedTags;
    }

    public List<String> getRemovedTags() {
        return removedTags;
    }
}
