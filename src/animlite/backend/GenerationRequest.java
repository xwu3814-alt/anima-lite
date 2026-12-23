package animlite.backend;

import animlite.model.GenParams;
import animlite.model.LoraSpec;

import java.util.List;

/** 交给后端的完整请求：正负提示词 + 参数 + 要挂的 LoRA。 */
public final class GenerationRequest {

    private final String positive;
    private final String negative;
    private final GenParams params;
    private final List<LoraSpec> loras;

    public GenerationRequest(String positive, String negative, GenParams params, List<LoraSpec> loras) {
        this.positive = positive;
        this.negative = negative;
        this.params = params;
        this.loras = loras == null ? List.of() : List.copyOf(loras);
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
}
