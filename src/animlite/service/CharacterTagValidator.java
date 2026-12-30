package animlite.service;

import animlite.model.CharacterDraft;
import animlite.model.PromptTerm;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * ═══ 模块 8 · 新增角色 ═══
 *
 * 【一句话】保存前的统一检查关卡：任何草稿（自动采集或手动填写）写入角色库之前，
 *           都要在这里过一遍格式 / 词表 / 归类 / 中文建议 / 词库收录检查，产出
 *           「规范化标签 + errors / changes / warnings / libraryMissing」四类结论。
 * 【主流程位置】上游：LocalCollectDialog 的「检查标签」和「保存到本地角色库」按钮
 *              （模块 11 的菜单入口打开该对话框）；下游：errors 非空 → 界面阻止保存；
 *              changes 经用户确认后应用 → 交 LocalCharacterStore.save 写盘。
 *              本类只检查、只建议，绝不写文件——写盘的扳机在用户手里。
 * 【课程知识点】record 紧凑构造器做防御性拷贝、LinkedHashSet/LinkedHashMap 去重保序、
 *              静态工具类、错误分级（阻断 errors / 可应用 changes / 提醒 warnings）。
 * 【建议读法】Result（先看结论长什么样）→ validate()（三步主线）→ canonical()
 *              （单个标签怎么规范/拦截）→ assign()（外观服装怎么判归类）→ describe()（拼报告）。
 *
 * <p>职责：</p>
 * <ul>
 *   <li>统一标签写法（小写、空白转下划线、去重）；</li>
 *   <li>格式不合法或命中不可用词时给出错误，不写入；</li>
 *   <li>中文名 / 别名能对上本地提示词库时，给出对应的英文标签建议；</li>
 *   <li>检查是否把服装词放进了外观（或反过来），给出可一键应用的归类建议；</li>
 *   <li>列出本地词库尚未收录的标签，供用户决定是否继续写入角色提示词。</li>
 * </ul>
 *
 * <p>只做检查和生成建议，不直接写文件；界面在用户确认后再调用 LocalCharacterStore.save。</p>
 */
public final class CharacterTagValidator {

    private CharacterTagValidator() {
        // 私有构造：纯静态检查器，不允许被 new（工具类惯例）。
    }

    /**
     * 一次检查的全部结论（值对象）。四个标签列表是「规范化后」的最终写法；
     * errors 非空 = 不许保存；changes = 用户确认后可应用的修改；warnings = 只提醒不阻断；
     * libraryMissing = 词库未收录但仍会写入角色提示词的标签。
     */
    public record Result(
        List<String> subject,
        List<String> appearance,
        List<String> clothing,
        List<String> negative,
        List<String> changes,
        List<String> warnings,
        List<String> errors,
        List<String> libraryMissing
    ) {
        // 紧凑构造器：八个列表全部 List.copyOf 防御性拷贝——record 只保证引用不可变，
        // 不拷贝的话调用方还能改列表内容，破坏「结论不可变」的约定。
        public Result {
            subject = List.copyOf(subject);
            appearance = List.copyOf(appearance);
            clothing = List.copyOf(clothing);
            negative = List.copyOf(negative);
            changes = List.copyOf(changes);
            warnings = List.copyOf(warnings);
            errors = List.copyOf(errors);
            libraryMissing = List.copyOf(libraryMissing);
        }
    }

    /**
     * 检查一份草稿并返回规范化后的标签 + 所有提示。
     * 调用方：LocalCollectDialog#checkTags（只看不改）与 #saveDraft（保存前强制再过一遍）。
     *
     * 步骤：
     *   1. 主体 / 负面词 / 外观 / 服装 逐个 canonical()：规范写法、给中文→英文建议、拦错误；
     *   2. assign()：依据词库分类 + 词形规则，判断外观 / 服装是否放错，给移动建议；
     *   3. 对最终列表查本地词库是否收录（只看 appearance / clothing），放进 libraryMissing。
     * 注意：errors 非空时界面不应该调用 LocalCharacterStore.save。
     *
     * @param draft   待检查的草稿（来自界面当前字段，不是采集时的原始返回值）
     * @param library 本地提示词库（可为 null：此时没有中文建议和词库分类，只剩词形规则）
     * @return 检查结论；本方法不抛业务异常，一切问题都进 Result 的对应列表
     */
    public static Result validate(CharacterDraft draft, PromptLibraryService library) {
        // 三类提示分别收集：changes 可应用 / warnings 仅提醒 / errors 阻断保存
        List<String> changes = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        List<String> errors = new ArrayList<>();

        // ── 第 1 步：四类标签逐个规范化（canonical），LinkedHashSet 去重且保序 ──
        // 主体标签在草稿里是逗号串，先 parseTags 拆开；其余三类本来就是列表。
        LinkedHashSet<String> subject = new LinkedHashSet<>();
        for (String raw : LocalCharacterStore.parseTags(draft.subject())) {
            String tag = canonical(raw, "主体标签", library, changes, errors);
            if (tag != null) {
                subject.add(tag); // canonical 返回 null = 空串或被拦截，不进结果
            }
        }
        LinkedHashSet<String> negative = new LinkedHashSet<>();
        for (String raw : draft.negative()) {
            String tag = canonical(raw, "负面词", library, changes, errors);
            if (tag != null) {
                negative.add(tag);
            }
        }

        // 外观/服装先用 ArrayList 收（允许暂存重复），跨两类的去重交给下一步 assign 的 assigned Map。
        List<String> appCanon = new ArrayList<>();
        for (String raw : draft.appearance()) {
            String tag = canonical(raw, "外观标签", library, changes, errors);
            if (tag != null) {
                appCanon.add(tag);
            }
        }
        List<String> cloCanon = new ArrayList<>();
        for (String raw : draft.clothing()) {
            String tag = canonical(raw, "服装标签", library, changes, errors);
            if (tag != null) {
                cloCanon.add(tag);
            }
        }

        // ── 第 2 步：归类检查（assign）──
        // assigned: 标签 → 最终类别（appearance/clothing）。先处理外观再处理服装：
        // 同一个词两边都写了时，以外观侧的判定为准（assign 里 containsKey 跳过后来者）。
        Map<String, String> assigned = new LinkedHashMap<>();
        assign(appCanon, "appearance", assigned, warnings, changes, library);
        assign(cloCanon, "clothing", assigned, warnings, changes, library);

        // 按最终类别把标签分拣回两个列表（保持 assigned 的插入顺序）
        List<String> appearance = new ArrayList<>();
        List<String> clothing = new ArrayList<>();
        for (Map.Entry<String, String> e : assigned.entrySet()) {
            if ("appearance".equals(e.getValue())) {
                appearance.add(e.getKey());
            } else {
                clothing.add(e.getKey());
            }
        }

        // ── 第 3 步：词库收录检查（只查外观/服装；未收录不阻断，只列出供用户知情）──
        List<String> missing = new ArrayList<>();
        if (library != null) {
            for (String tag : appearance) {
                if (!missing.contains(tag) && library.get(tag) == null) {
                    missing.add(tag);
                }
            }
            for (String tag : clothing) {
                if (!missing.contains(tag) && library.get(tag) == null) {
                    missing.add(tag);
                }
            }
        }
        return new Result(new ArrayList<>(subject), appearance, clothing, new ArrayList<>(negative),
            changes, warnings, errors, missing);
    }

    /**
     * 把一批标签分配到 appearance / clothing。
     * 默认去 decidedField；如果本地词库给了相反分类，或词形规则只像另一种，就改目标并记一条 changes；
     * 词库分类既不是外观也不是服装（如 expression）只给 warning（仍留在角色固定词里）。
     * 只被 validate 调用；assigned 是跨两次调用共享的「标签 → 类别」总表（兼做去重）。
     */
    private static void assign(List<String> tags, String decidedField, Map<String, String> assigned,
                               List<String> warnings, List<String> changes, PromptLibraryService library) {
        for (String tag : tags) {
            if (assigned.containsKey(tag)) {
                continue; // 已分配过（含另一类里重复出现的同词）：先到先得，不重复处理
            }
            // 证据一：本地词库的权威分类（可能为 null = 词库没收录）
            String libCategory = null;
            if (library != null) {
                PromptTerm term = library.get(tag);
                libCategory = term == null ? null : term.getCategory();
            }
            // 证据二：词形启发式（CharacterTagRules，与自动采集同一套）
            boolean appearanceHint = CharacterTagRules.looksLikeAppearance(tag);
            boolean clothingHint = CharacterTagRules.looksLikeClothing(tag);
            String target = decidedField; // 默认尊重用户/采集放的字段

            // 改判条件：词库明确说是另一类，或者「不像本类、只像另一类」——
            // 两边都像或都不像时不改判（宁可保守，避免来回折腾）。
            if ("appearance".equals(decidedField)) {
                if ("clothing".equals(libCategory) || (!appearanceHint && clothingHint)) {
                    target = "clothing";
                }
            } else if ("clothing".equals(decidedField)) {
                if ("appearance".equals(libCategory) || (!clothingHint && appearanceHint)) {
                    target = "appearance";
                }
            }
            if (!target.equals(decidedField)) {
                // 改判必留痕：changes 里的这条就是界面上「可一键应用的归类建议」
                changes.add("「" + tag + "」看起来属于" + ("clothing".equals(target) ? "服装" : "外观")
                    + "，建议从" + ("clothing".equals(decidedField) ? "服装" : "外观") + "移到"
                    + ("clothing".equals(target) ? "服装" : "外观"));
            }
            assigned.put(tag, target);

            // 两类提醒（不阻断）：词库分类是表情/动作等创作层词 → 建议挪去创作词；
            // 词库没收录且词形也不认识 → 请用户确认这词该不该留在角色固定词里。
            if (libCategory != null && !"appearance".equals(libCategory) && !"clothing".equals(libCategory)) {
                warnings.add("「" + tag + "」在本地词库的分类是「" + libCategory
                    + "」，可能更适合写进创作词，而不是角色固定外观/服装");
            } else if (libCategory == null && !appearanceHint && !clothingHint) {
                warnings.add("「" + tag + "」不认识为常见的固定外观/服装词，请确认它是否应留在角色提示词里");
            }
        }
    }

    /**
     * 规范一个标签：trim / 小写 / 空格转下划线；如果不合格式，先试着用本地词库的
     * 中文名 / 别名 / tag 给出英文建议（记 changes）；仍不行记 errors 并返回 null。
     * 还要过 CharacterTagRules.isDisallowed 的统一词表。
     * 只被 validate 调用；返回 null 表示该标签被丢弃（空串或错误）。
     */
    private static String canonical(String raw, String fieldLabel, PromptLibraryService library,
                                    List<String> changes, List<String> errors) {
        String original = raw == null ? "" : raw.trim();
        String normalized = LocalCharacterStore.normalizeTag(original);
        if (normalized.isEmpty()) {
            return null; // 空串静默跳过，不算错误
        }
        // 写法变了就留痕（如 Purple Hair → purple_hair），让用户知道系统改了什么
        if (!normalized.equals(original)) {
            changes.add(fieldLabel + "「" + original + "」改为「" + normalized + "」");
        }
        if (!CharacterTagRules.isWellFormed(normalized)) {
            // 格式不合法（典型：中文标签）：先查词库能不能翻译成英文标签
            String suggestion = librarySuggestion(original, library);
            if (suggestion != null) {
                changes.add(fieldLabel + "「" + original + "」可以改成「" + suggestion + "」（来自本地词库）");
                normalized = suggestion; // 采用词库建议，继续往下走词表检查
            } else {
                errors.add(fieldLabel + "「" + original + "」格式不符合标签写法：用小写英文、数字和下划线，例如 purple_hair");
                return null; // 没救：记错误、丢弃，errors 会阻止保存
            }
        }
        if (CharacterTagRules.isDisallowed(normalized)) {
            // 词形合法但命中禁用词表：同样阻断（这是入库标准，不是格式问题）
            errors.add(fieldLabel + "「" + original + "」不符合提示词入库标准，请删除或换一个词");
            return null;
        }
        return normalized;
    }

    /** 用本地词库的中文名 / 别名 / tag 精确匹配一个英文标签建议；匹配不到返回 null。只被 canonical 调用。 */
    private static String librarySuggestion(String raw, PromptLibraryService library) {
        if (library == null || raw == null || raw.isBlank()) {
            return null;
        }
        String wanted = raw.trim();
        String wantedTag = LocalCharacterStore.normalizeTag(wanted);
        // 捷径：规范化后直接就是词库里的 tag（如用户写了带空格的英文）
        PromptTerm byTag = library.get(wantedTag);
        if (byTag != null) {
            return byTag.getTag();
        }
        // 慢路径：全库搜索，逐个比对 tag / 中文名 / 别名（都忽略大小写、trim 后精确相等）
        String lower = wanted.toLowerCase(Locale.ROOT);
        for (PromptTerm term : library.search(wanted, null, false)) {
            if (term.getTag().equalsIgnoreCase(wantedTag)) {
                return term.getTag();
            }
            if (term.getZh() != null && term.getZh().trim().toLowerCase(Locale.ROOT).equals(lower)) {
                return term.getTag(); // 中文名命中：紫色头发 → purple_hair
            }
            if (term.getAliases() != null) {
                for (String alias : term.getAliases()) {
                    if (alias != null && alias.trim().toLowerCase(Locale.ROOT).equals(lower)) {
                        return term.getTag(); // 别名命中：紫发 → purple_hair
                    }
                }
            }
        }
        return null;
    }

    /**
     * 给状态栏 / 检查按钮用的一行式摘要：按「错误 → 可应用建议 → 请核对 → 词库未收录」
     * 顺序拼接完整报告。调用方：LocalCollectDialog 的检查/保存流程。null 返回空串。
     */
    public static String describe(Result r) {
        StringBuilder sb = new StringBuilder();
        if (r == null) {
            return "";
        }
        // 错误最优先：界面取首行放状态栏，全文进弹窗
        if (!r.errors().isEmpty()) {
            sb.append("需要先修改 ").append(r.errors().size()).append(" 项：\n- ")
                .append(String.join("\n- ", r.errors()));
        }
        if (!r.changes().isEmpty()) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append("可应用的建议：\n- ").append(String.join("\n- ", r.changes()));
        }
        if (!r.warnings().isEmpty()) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append("请核对的词：\n- ").append(String.join("\n- ", r.warnings()));
        }
        if (!r.libraryMissing().isEmpty()) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            // 未收录词最多列 12 个，超出给总数——报告不能无限长
            int n = r.libraryMissing().size();
            List<String> first = r.libraryMissing().subList(0, Math.min(n, 12));
            sb.append("本地提示词库未收录（仍会写入角色提示词）：")
                .append(String.join(", ", first));
            if (n > first.size()) {
                sb.append(" 等 ").append(n).append(" 个");
            }
        }
        return sb.toString();
    }
}