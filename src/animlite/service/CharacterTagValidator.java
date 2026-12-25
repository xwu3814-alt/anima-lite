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
 * 角色标签的统一保存前检查：手动新增与自动采集都用同一套标准。
 *
 * 职责：
 *   - 统一标签写法（小写、空白转下划线、去重）；
 *   - 格式不合法或命中不可用词时给出错误，不写入；
 *   - 中文名 / 别名能对上本地提示词库时，给出对应的英文标签建议；
 *   - 检查是否把服装词放进了外观（或反过来），给出可一键应用的归类建议；
 *   - 列出本地词库尚未收录的标签，供用户决定是否继续写入角色提示词。
 *
 * 只做检查和生成建议，不直接写文件；界面在用户确认后再调用 LocalCharacterStore.save。
 */
public final class CharacterTagValidator {

    private CharacterTagValidator() {
    }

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
     *
     * 步骤：
     *   1. 主体 / 负面词 / 外观 / 服装 逐个 canonical()：规范写法、给中文→英文建议、拦错误；
     *   2. assign()：依据词库分类 + 词形规则，判断外观 / 服装是否放错，给移动建议；
     *   3. 对最终列表查本地词库是否收录（只看 appearance / clothing），放进 libraryMissing。
     * 注意：errors 非空时界面不应该调用 LocalCharacterStore.save。
     */
    public static Result validate(CharacterDraft draft, PromptLibraryService library) {
        List<String> changes = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        List<String> errors = new ArrayList<>();

        LinkedHashSet<String> subject = new LinkedHashSet<>();
        for (String raw : LocalCharacterStore.parseTags(draft.subject())) {
            String tag = canonical(raw, "主体标签", library, changes, errors);
            if (tag != null) {
                subject.add(tag);
            }
        }
        LinkedHashSet<String> negative = new LinkedHashSet<>();
        for (String raw : draft.negative()) {
            String tag = canonical(raw, "负面词", library, changes, errors);
            if (tag != null) {
                negative.add(tag);
            }
        }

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

        Map<String, String> assigned = new LinkedHashMap<>();
        assign(appCanon, "appearance", assigned, warnings, changes, library);
        assign(cloCanon, "clothing", assigned, warnings, changes, library);

        List<String> appearance = new ArrayList<>();
        List<String> clothing = new ArrayList<>();
        for (Map.Entry<String, String> e : assigned.entrySet()) {
            if ("appearance".equals(e.getValue())) {
                appearance.add(e.getKey());
            } else {
                clothing.add(e.getKey());
            }
        }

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
     */
    private static void assign(List<String> tags, String decidedField, Map<String, String> assigned,
                               List<String> warnings, List<String> changes, PromptLibraryService library) {
        for (String tag : tags) {
            if (assigned.containsKey(tag)) {
                continue;
            }
            String libCategory = null;
            if (library != null) {
                PromptTerm term = library.get(tag);
                libCategory = term == null ? null : term.getCategory();
            }
            boolean appearanceHint = CharacterTagRules.looksLikeAppearance(tag);
            boolean clothingHint = CharacterTagRules.looksLikeClothing(tag);
            String target = decidedField;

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
                changes.add("「" + tag + "」看起来属于" + ("clothing".equals(target) ? "服装" : "外观")
                    + "，建议从" + ("clothing".equals(decidedField) ? "服装" : "外观") + "移到"
                    + ("clothing".equals(target) ? "服装" : "外观"));
            }
            assigned.put(tag, target);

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
     */
    private static String canonical(String raw, String fieldLabel, PromptLibraryService library,
                                    List<String> changes, List<String> errors) {
        String original = raw == null ? "" : raw.trim();
        String normalized = LocalCharacterStore.normalizeTag(original);
        if (normalized.isEmpty()) {
            return null;
        }
        if (!normalized.equals(original)) {
            changes.add(fieldLabel + "「" + original + "」改为「" + normalized + "」");
        }
        if (!CharacterTagRules.isWellFormed(normalized)) {
            String suggestion = librarySuggestion(original, library);
            if (suggestion != null) {
                changes.add(fieldLabel + "「" + original + "」可以改成「" + suggestion + "」（来自本地词库）");
                normalized = suggestion;
            } else {
                errors.add(fieldLabel + "「" + original + "」格式不符合标签写法：用小写英文、数字和下划线，例如 purple_hair");
                return null;
            }
        }
        if (CharacterTagRules.isDisallowed(normalized)) {
            errors.add(fieldLabel + "「" + original + "」不符合提示词入库标准，请删除或换一个词");
            return null;
        }
        return normalized;
    }

    /** 用本地词库的中文名 / 别名 / tag 精确匹配一个英文标签建议。 */
    private static String librarySuggestion(String raw, PromptLibraryService library) {
        if (library == null || raw == null || raw.isBlank()) {
            return null;
        }
        String wanted = raw.trim();
        String wantedTag = LocalCharacterStore.normalizeTag(wanted);
        PromptTerm byTag = library.get(wantedTag);
        if (byTag != null) {
            return byTag.getTag();
        }
        String lower = wanted.toLowerCase(Locale.ROOT);
        for (PromptTerm term : library.search(wanted, null, false)) {
            if (term.getTag().equalsIgnoreCase(wantedTag)) {
                return term.getTag();
            }
            if (term.getZh() != null && term.getZh().trim().toLowerCase(Locale.ROOT).equals(lower)) {
                return term.getTag();
            }
            if (term.getAliases() != null) {
                for (String alias : term.getAliases()) {
                    if (alias != null && alias.trim().toLowerCase(Locale.ROOT).equals(lower)) {
                        return term.getTag();
                    }
                }
            }
        }
        return null;
    }

    /** 给状态栏 / 检查按钮用的一行式摘要。 */
    public static String describe(Result r) {
        StringBuilder sb = new StringBuilder();
        if (r == null) {
            return "";
        }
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
