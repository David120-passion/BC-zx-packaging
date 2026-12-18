package com.hq.iol.label;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 固定值、单变量绑定及变量表达式的提取和解析。 */
public final class VariableSupport {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern EXPRESSION_VARIABLE = Pattern.compile("\\{\\{([A-Za-z_][A-Za-z0-9_]{0,63})}}");

    private VariableSupport() {
    }

    public static Set<String> extract(String designJson) {
        Set<String> vars = new LinkedHashSet<>();
        try {
            JsonNode elements = MAPPER.readTree(designJson).path("elements");
            for (JsonNode element : elements) {
                if (usesExpression(element)) {
                    vars.addAll(expressionKeys(element.path("content").asText("")));
                } else if ("variable".equals(element.path("contentMode").asText())) {
                    String key = element.path("variableKey").asText("").trim();
                    if (!key.isEmpty()) {
                        vars.add(key);
                    }
                }
            }
        } catch (Exception e) {
            throw new IllegalArgumentException("design JSON 无法解析: " + e.getMessage(), e);
        }
        return vars;
    }

    public static Set<String> expressionKeys(String expression) {
        Set<String> keys = new LinkedHashSet<>();
        Matcher matcher = EXPRESSION_VARIABLE.matcher(expression);
        while (matcher.find()) {
            keys.add(matcher.group(1));
        }
        return keys;
    }

    public static String resolveContent(JsonNode element, Map<String, String> vars) {
        if ("expression".equals(element.path("contentMode").asText())) {
            return resolveExpression(element.path("content").asText(""), vars, "变量未赋值: ");
        }
        if (!"variable".equals(element.path("contentMode").asText())) {
            return element.path("content").asText("");
        }
        String key = element.path("variableKey").asText("").trim();
        if (key.isEmpty()) {
            return "";
        }
        String value = vars.getOrDefault(key, "");
        String dateFormat = element.path("dateFormat").asText("").trim();
        if (!dateFormat.isEmpty() && !value.isBlank()) {
            value = LocalDate.parse(value).format(DateTimeFormatter.ofPattern(dateFormat));
        }
        return element.path("prefix").asText("") + value + element.path("suffix").asText("");
    }

    public static String resolveGs1Template(JsonNode element, Map<String, String> vars) {
        String expression = element.path("content").asText("");
        String mode = element.path("contentMode").asText();
        if (!"variable".equals(mode) && !"expression".equals(mode)) {
            return expression;
        }
        return resolveExpression(expression, vars, "GS1 变量未赋值: ");
    }

    private static String resolveExpression(String expression, Map<String, String> vars, String missingVariable) {
        Matcher matcher = EXPRESSION_VARIABLE.matcher(expression);
        StringBuilder resolved = new StringBuilder();
        while (matcher.find()) {
            String key = matcher.group(1);
            String value = vars.get(key);
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException(missingVariable + key);
            }
            matcher.appendReplacement(resolved, Matcher.quoteReplacement(value));
        }
        matcher.appendTail(resolved);
        return resolved.toString();
    }

    public static Set<String> extractRequired(String designJson) {
        return extract(designJson);
    }

    private static boolean usesExpression(JsonNode element) {
        String mode = element.path("contentMode").asText();
        return "expression".equals(mode) || ("variable".equals(mode)
                && "datamatrix".equals(element.path("type").asText())
                && element.path("gs1").asBoolean(false));
    }
}
