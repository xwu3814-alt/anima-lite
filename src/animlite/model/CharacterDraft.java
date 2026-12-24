package animlite.model;

import java.util.List;

/**
 * 本地采集得到的一份角色卡草稿（还未写入角色库）。
 *
 * 字段刻意贴近最终 CharacterCard / data/cards/*.json：
 *   - tag：Danbooru 角色标签（也是本地落库后 ID 的一部分）；
 *   - work / workName：作品标识 / 作品显示名；
 *   - trigger / subject / appearance / clothing / negative：提示词身份块的内容。
 *
 * 记录只是“数据”，抓取与整理在 service.LocalCharacterCollector，写入磁盘在 service.LocalCharacterStore。
 */
public record CharacterDraft(
    String tag,
    String name,
    String nameEn,
    String work,
    String workName,
    String trigger,
    String subject,
    List<String> appearance,
    List<String> clothing,
    List<String> negative,
    String notes,
    String warning
) {
    public CharacterDraft {
        tag = tag == null ? "" : tag;
        name = name == null ? "" : name;
        nameEn = nameEn == null ? "" : nameEn;
        work = work == null ? "" : work;
        workName = workName == null ? "" : workName;
        trigger = trigger == null ? "" : trigger;
        subject = subject == null ? "" : subject;
        appearance = appearance == null ? List.of() : List.copyOf(appearance);
        clothing = clothing == null ? List.of() : List.copyOf(clothing);
        negative = negative == null ? List.of() : List.copyOf(negative);
        notes = notes == null ? "" : notes;
        warning = warning == null ? "" : warning;
    }
}
