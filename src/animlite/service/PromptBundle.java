package animlite.service;

import animlite.model.GenParams;
import animlite.model.LoraSpec;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 编排好的提示词 + 参数 + LoRA，交给后端直接提交。 */
public final class PromptBundle {

    private final String positive;
    private final String negative;
    private final GenParams params;
    private final List<LoraSpec> loras;
    private final List<String> warnings;

    public PromptBundle(String positive, String negative, GenParams params) {
        this(positive, negative, params, List.of());
    }

    public PromptBundle(String positive, String negative, GenParams params, List<LoraSpec> loras) {
        this(positive, negative, params, loras, List.of());
    }

    public PromptBundle(String positive, String negative, GenParams params, List<LoraSpec> loras,
                        List<String> warnings) {
        this.positive = positive;
        this.negative = negative;
        this.params = params;
        this.loras = loras == null ? List.of() : List.copyOf(loras);
        this.warnings = warnings == null ? List.of() : List.copyOf(new ArrayList<>(warnings));
    }

    public String getPositive() {
        return positive;
    }

    public String getNegative() {
        return negative;
    }

    public GenParams getParams() {
        return params;
    }

    public List<LoraSpec> getLoras() {
        return loras;
    }

    /** 编排时的提醒（去重了多少、哪些补充词值得留意等）。 */
    public List<String> getWarnings() {
        return Collections.unmodifiableList(warnings);
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append("positive = ").append(positive)
            .append("\n  negative = ").append(negative)
            .append("\n  params   = ").append(params);
        if (!loras.isEmpty()) {
            sb.append("\n  loras    = ").append(loras);
        }
        for (String w : warnings) {
            sb.append("\n  warning  = ").append(w);
        }
        return sb.toString();
    }
}
