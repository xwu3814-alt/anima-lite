package animlite.model;

import java.util.List;

/**
 * ═══ 模块 3 · 数据模型与角色库 ═══
 *
 * 【一句话】本地采集得到的一份角色卡草稿（record 不可变数据载体）：还未写入角色库，
 *           字段刻意贴近最终 CharacterCard / data/cards/*.json，供界面编辑与落库复用。
 * 【主流程位置】上游：LocalCharacterCollector#collect 抓取整理后产出它；
 *              中游：模块 11 LocalCollectDialog 编辑 / 规范化、CharacterTagValidator#validate 校验标签；
 *              下游：LocalCharacterStore#idFor 算本地 ID、#save 写成 data/cards/*.json（source=local）。
 * 【课程知识点】record（Java 16+：自动生成构造器 / 访问器 tag() 等 / equals / hashCode / toString）、
 *              紧凑构造器（compact constructor）做归一化、List.copyOf 防御式不可变拷贝。
 * 【建议读法】record 组件列表（有哪些字段）→ 紧凑构造器（null 兜底 + 不可变拷贝，唯一逻辑段）。
 *
 * <p>字段说明：
 *   - tag：Danbooru 角色标签（也是本地落库后 ID 的一部分）；
 *   - work / workName：作品标识 / 作品显示名；
 *   - trigger / subject / appearance / clothing / negative：提示词身份块的内容。
 * 记录只是“数据”，抓取与整理在 service.LocalCharacterCollector，写入磁盘在 service.LocalCharacterStore。</p>
 */
public record CharacterDraft(
    String tag,          // Danbooru 角色标签：本地 ID 的来源（local/ + 规范化标签）
    String name,         // 中文显示名（落库时强制非空，见 LocalCharacterStore#save）
    String nameEn,       // 英文名：无 tag 时用来派生本地 ID
    String work,         // 作品标识（英文 slug）
    String workName,     // 作品显示名（中文）
    String trigger,      // 触发词：进身份块首段
    String subject,      // 主体描述（如 1girl, solo）
    List<String> appearance, // 外观标签（分类）
    List<String> clothing,   // 服装标签（分类）
    List<String> negative,   // 负面词
    String notes,        // 采集备注（展示用）
    String warning       // 采集告警（如标签未命中词库；展示用，不阻断落库）
) {
    /**
     * 紧凑构造器：record 自动构造器执行前的「归一化关卡」，给各组件重新赋值。
     * 字符串 null → 空串；列表 null → 空列表，非 null → List.copyOf 不可变拷贝。
     * 失败行为：List.copyOf 不容忍 null 元素——列表里混进 null 会抛 NullPointerException，
     * 把脏数据挡在草稿构造时（调用方采集 / 编辑逻辑保证不传 null 元素）。
     */
    public CharacterDraft {
        // ── 字符串字段：null 统一兜底成空串，访问器永远不返回 null ──
        tag = tag == null ? "" : tag;
        name = name == null ? "" : name;
        nameEn = nameEn == null ? "" : nameEn;
        work = work == null ? "" : work;
        workName = workName == null ? "" : workName;
        trigger = trigger == null ? "" : trigger;
        subject = subject == null ? "" : subject;
        // ── 列表字段：List.copyOf = 不可变 + 独立副本，外部改原列表不会影响草稿 ──
        appearance = appearance == null ? List.of() : List.copyOf(appearance);
        clothing = clothing == null ? List.of() : List.copyOf(clothing);
        negative = negative == null ? List.of() : List.copyOf(negative);
        notes = notes == null ? "" : notes;
        warning = warning == null ? "" : warning;
    }
}
