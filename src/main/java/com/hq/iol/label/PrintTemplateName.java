package com.hq.iol.label;

import java.util.List;
import java.util.regex.Pattern;

/** 打印模板每个 PLC 配方号对应一张标签。 */
public final class PrintTemplateName {
    public static final String FORMAT_HINT = "命名格式：R<配方号>-<名称>，例如 R2-PCA81自粘标签。每个配方号只能有一个打印模板。";
    private static final int MAX_RECIPE = 65535;
    private static final Pattern NAME = Pattern.compile("R([1-9][0-9]{0,4})-(.+)");

    private PrintTemplateName() {
    }

    public static int recipeOf(String name) {
        var match = NAME.matcher(name);
        if (!match.matches() || match.group(2).isBlank()) {
            return 0;
        }
        int recipe = Integer.parseInt(match.group(1));
        return recipe <= MAX_RECIPE ? recipe : 0;
    }

    public static int requireRecipe(String name) {
        int recipe = recipeOf(name);
        if (recipe == 0) {
            throw new IllegalArgumentException(FORMAT_HINT + " 配方号范围：1–65535。");
        }
        return recipe;
    }

    public static String nextName(List<LabelTemplate> templates) {
        int highest = templates.stream().mapToInt(template -> recipeOf(template.name())).max().orElse(0);
        if (highest == MAX_RECIPE) {
            throw new IllegalStateException("配方号已达到 65535，请手动填写未使用的配方号。");
        }
        return "R" + (highest + 1) + "-新模板";
    }
}
