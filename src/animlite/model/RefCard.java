package animlite.model;

import java.util.ArrayList;
import java.util.List;

/**
 * ═══ 模块 3 · 数据模型与角色库 ═══
 *
 * 【一句话】CharacterCard 的只读视图（组合而非继承）：不复制数据、不新增存储，
 *           把「展示用文本 / 触发词 / 身份块」的读法统一收口，保证界面与出图读的是同一张卡。
 * 【主流程位置】上游：模块 11 MainFrame#onCardSelected、ConsoleMenu 选中角色后 new RefCard(card)；
 *              下游：renderText() 供控制台详情与界面标签区展示，toPromptBlock() 转调 CharacterCard#toPromptBlock。
 * 【课程知识点】组合优于继承（持有 CharacterCard 引用而非 extends）、只读视图封装、
 *              StringBuilder 拼多行文本、三目运算符兜底。
 * 【建议读法】构造器（非空校验）→ renderText()（展示文本怎么拼）→ getTriggerText() / toPromptBlock()（身份块读法）。
 *
 * <p>角色参考卡（refcard）—— CharacterCard 的只读视图。
 * 不是新的存储，也不复制数据：界面展示和 PromptComposer 的身份块都从同一张卡读，
 * 这样「图里画的身份」和「库里的角色」不会对不上。</p>
 */
public final class RefCard {

    private final CharacterCard card; // 被包装的原卡引用：RefCard 只读它，不冻结它（卡本身仍可被仓库填充）

    /**
     * 包装一张角色卡。调用方：模块 11 MainFrame#onCardSelected、ConsoleMenu（查看角色详情）。
     *
     * @param card 被包装的角色卡；null 抛 IllegalArgumentException——视图不能凭空存在
     */
    public RefCard(CharacterCard card) {
        if (card == null) {
            throw new IllegalArgumentException("RefCard 的 CharacterCard 不能为空");
        }
        this.card = card;
    }

    /** 取回被包装的原卡（需要写操作或读更多字段时用；本类其余方法都是只读便捷入口）。 */
    public CharacterCard getCard() {
        return card;
    }

    /**
     * 触发词文本：有 trigger 直接返回 trigger；没有（旧自定义卡）回退成完整身份块 toPromptBlock()。
     * 便捷只读入口，当前主流程展示走 renderText()，本方法供需要「只要触发词」的调用方使用。
     */
    public String getTriggerText() {
        if (!card.getTrigger().isBlank()) {
            return card.getTrigger();
        }
        return card.toPromptBlock(); // 旧卡无 trigger：身份块整体当触发词展示
    }

    /**
     * 控制台 / 文本导出的 refcard：把一张卡拼成多行中文说明文本。
     * 调用方：模块 11 ConsoleMenu（角色详情 / 查看）、MainFrame#onCardSelected
     * （界面标签区从「触发词:」一行起截取展示）。
     * 结构：名字（+英文名）→ 作品 / 形态 → 来源 / 状态 → 触发词 / 主体 → 标签（分类或扁平）→ look → 负向。
     * 空字段按「回退 / 省略 / 破折号」三种策略处理，保证文本永远可读。
     */
    public String renderText() {
        StringBuilder sb = new StringBuilder(); // 多行拼接用 StringBuilder，避免字符串 + 的重复拷贝
        // ── 第 1 段：标题行——中文名；英文名非空且与中文名不同才追加「 / 英文名」──
        sb.append(card.getName());
        if (!card.getNameEn().isBlank() && !card.getNameEn().equalsIgnoreCase(card.getName())) {
            sb.append("  /  ").append(card.getNameEn());
        }
        sb.append('\n');
        // ── 第 2 段：作品 / 形态——作品显示名空时回退 series；series 非空再补括号注 ──
        sb.append("作品: ").append(card.getWorkName().isBlank() ? card.getSeries() : card.getWorkName());
        if (!card.getSeries().isBlank()) {
            sb.append(" (").append(card.getSeries()).append(")");
        }
        sb.append("    形态: ").append(card.getMorph()).append('\n');
        // ── 第 3 段：来源 / 状态——source 英文标识翻译成中文展示名 ──
        String source = "anima".equalsIgnoreCase(card.getSource()) ? "角色库快照"
            : ("local".equalsIgnoreCase(card.getSource()) ? "本地采集" : "自定义卡");
        sb.append("来源: ").append(source);
        if (!card.getStatus().isBlank()) {
            sb.append("    状态: ").append(card.getStatus()); // 状态备注可选：空则整段省略
        }
        sb.append('\n');

        // ── 第 4 段：触发词 / 主体——都是可选行，空则省略 ──
        if (!card.getTrigger().isBlank()) {
            sb.append("触发词: ").append(card.getTrigger()).append('\n');
        }
        if (!card.getSubject().isBlank()) {
            sb.append("主体: ").append(card.getSubject()).append('\n');
        }

        // ── 第 5 段：标签——有分类就分「外观 / 服装」两行（空类显示破折号），没分类就扁平一行 ──
        List<String> appearance = card.getAppearanceTags();
        List<String> clothing = card.getClothingTags();
        if (appearance.isEmpty() && clothing.isEmpty()) {
            sb.append("标签: ").append(String.join(", ", card.getTags())).append('\n');
        } else {
            sb.append("外观: ").append(appearance.isEmpty() ? "—" : String.join(", ", appearance)).append('\n');
            sb.append("服装: ").append(clothing.isEmpty() ? "—" : String.join(", ", clothing)).append('\n');
        }
        // ── 第 6 段：look / 负向——可选行，非空才输出 ──
        if (!card.getLooks().isEmpty()) {
            sb.append("look: ").append(String.join(", ", card.getLooks())).append('\n');
        }
        if (!card.getNegativeTags().isEmpty()) {
            sb.append("负向: ").append(String.join(", ", card.getNegativeTags())).append('\n');
        }
        return sb.toString();
    }

    /**
     * 给表格 / 界面用的标签列表：把扁平正向标签拷进一个新 ArrayList 返回（调用方可自由改副本）。
     * subject 的各段在加载时已由模块 3 CharacterRepository#fromJson 补进扁平 tags，故这里自然包含；
     * 分类标签不在此展开——身份块 / 展示用的扁平 tags 已是统一来源。
     */
    public List<String> allPromptTags() {
        List<String> out = new ArrayList<>();
        for (String t : card.getTags()) {
            out.add(t);
        }
        return out;
    }

    /** 身份块只读入口：直接转调 CharacterCard#toPromptBlock，保证视图与出图用的是同一份身份块。 */
    public String toPromptBlock() {
        return card.toPromptBlock();
    }
}
