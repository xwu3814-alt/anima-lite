package animlite.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 角色参考卡（refcard）—— CharacterCard 的只读视图。
 *
 * 不是新的存储，也不复制数据：界面展示和 PromptComposer 的身份块都从同一张卡读，
 * 这样「图里画的身份」和「库里的角色」不会对不上。
 */
public final class RefCard {

    private final CharacterCard card;

    public RefCard(CharacterCard card) {
        if (card == null) {
            throw new IllegalArgumentException("RefCard 的 CharacterCard 不能为空");
        }
        this.card = card;
    }

    public CharacterCard getCard() {
        return card;
    }

    public String getTriggerText() {
        if (!card.getTrigger().isBlank()) {
            return card.getTrigger();
        }
        return card.toPromptBlock();
    }

    /** 控制台 / 文本导出的 refcard。 */
    public String renderText() {
        StringBuilder sb = new StringBuilder();
        sb.append(card.getName());
        if (!card.getNameEn().isBlank() && !card.getNameEn().equalsIgnoreCase(card.getName())) {
            sb.append("  /  ").append(card.getNameEn());
        }
        sb.append('\n');
        sb.append("作品: ").append(card.getWorkName().isBlank() ? card.getSeries() : card.getWorkName());
        if (!card.getSeries().isBlank()) {
            sb.append(" (").append(card.getSeries()).append(")");
        }
        sb.append("    形态: ").append(card.getMorph()).append('\n');
        String source = "anima".equalsIgnoreCase(card.getSource()) ? "Anima 角色库快照"
            : ("local".equalsIgnoreCase(card.getSource()) ? "本地采集" : "自定义卡");
        sb.append("来源: ").append(source);
        if (!card.getStatus().isBlank()) {
            sb.append("    状态: ").append(card.getStatus());
        }
        sb.append('\n');

        if (!card.getTrigger().isBlank()) {
            sb.append("触发词: ").append(card.getTrigger()).append('\n');
        }
        if (!card.getSubject().isBlank()) {
            sb.append("主体: ").append(card.getSubject()).append('\n');
        }

        List<String> appearance = card.getAppearanceTags();
        List<String> clothing = card.getClothingTags();
        if (appearance.isEmpty() && clothing.isEmpty()) {
            sb.append("标签: ").append(String.join(", ", card.getTags())).append('\n');
        } else {
            sb.append("外观: ").append(appearance.isEmpty() ? "—" : String.join(", ", appearance)).append('\n');
            sb.append("服装: ").append(clothing.isEmpty() ? "—" : String.join(", ", clothing)).append('\n');
        }
        if (!card.getLooks().isEmpty()) {
            sb.append("look: ").append(String.join(", ", card.getLooks())).append('\n');
        }
        if (!card.getNegativeTags().isEmpty()) {
            sb.append("负向: ").append(String.join(", ", card.getNegativeTags())).append('\n');
        }
        return sb.toString();
    }

    /** 给表格 / 界面用的小标签：前三类展平（含 subject）。 */
    public List<String> allPromptTags() {
        List<String> out = new ArrayList<>();
        for (String t : card.getTags()) {
            out.add(t);
        }
        return out;
    }

    public String toPromptBlock() {
        return card.toPromptBlock();
    }
}
