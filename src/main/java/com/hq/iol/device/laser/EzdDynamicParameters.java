package com.hq.iol.device.laser;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.hq.iol.label.LabelRenderer;
import com.hq.iol.label.VariableSupport;
import com.hq.iol.device.printer.Gs1DataMatrix;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

public final class EzdDynamicParameters {

    public static final List<String> KEYS = List.of("diNo", "serialNo", "productionDate", "expiryDate", "power", "lotNo");
    private static final List<String> GS1_KEYS = List.of("diNo", "productionDate", "expiryDate", "serialNo");
    private static final Pattern TEXT = Pattern.compile("(" + String.join("|", KEYS) + ")(?:_[1-9][0-9]*)?");
    private static final Map<String, DateTimeFormatter> DATE_FORMATS = Map.of(
            "yyMMdd", DateTimeFormatter.ofPattern("yyMMdd", Locale.ROOT),
            "yyyyMMdd", DateTimeFormatter.ofPattern("yyyyMMdd", Locale.ROOT),
            "yy_MM_dd", DateTimeFormatter.ofPattern("yy-MM-dd", Locale.ROOT),
            "yyyy_MM_dd", DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT));
    private static final String FORMAT_SUFFIX = "_(yyMMdd|yyyyMMdd|yy_MM_dd|yyyy_MM_dd)";
    private static final Pattern DATE = Pattern.compile("(productionDate|expiryDate)(?:_[1-9][0-9]*)?" + FORMAT_SUFFIX);
    private static final Pattern LEGACY_DATE = Pattern.compile("(productionDate|expiryDate)" + FORMAT_SUFFIX
            + "(?:__[1-9][0-9]*)?");
    private static final Pattern GS1 = Pattern.compile("gs1_(10|21)__90");
    // Older conversions can have numeric suffixes without an underscore.
    private static final Pattern UDI_OBJECT = Pattern.compile("udiCode(?:_?[1-9][0-9]*)?");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{[A-Za-z_][A-Za-z0-9_]{0,63}}}");
    private static final Pattern TSPL_ESCAPE = Pattern.compile("~~|~1");
    private static final Pattern ISO_INPUT = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");

    private EzdDynamicParameters() {
    }

    public record CodeExpression(String expression, int rotation) {
        public CodeExpression {
            if (expression == null || expression.isBlank() || expression.length() > 4096) {
                throw new IllegalArgumentException("码表达式须填写 1–4096 个字符");
            }
            if (!Set.of(0, 90, 180, 270).contains(rotation)) {
                throw new IllegalArgumentException("旋转角度仅支持 0、90、180、270");
            }
            String remainder = PLACEHOLDER.matcher(expression).replaceAll("");
            if (remainder.contains("{") || remainder.contains("}")) {
                throw new IllegalArgumentException("变量须写成 {{变量名}}");
            }
            for (String key : VariableSupport.expressionKeys(expression)) {
                if (!KEYS.contains(key)) {
                    throw new IllegalArgumentException("未知变量: " + key);
                }
            }
        }

        public String encodedValue(Map<String, String> variables) {
            var element = JsonNodeFactory.instance.objectNode().put("contentMode", "expression")
                    .put("content", expression);
            for (String key : keys()) {
                String value = variables.get(key);
                if (value != null && (value.contains("(") || value.contains(")") || value.contains("~1"))) {
                    throw new IllegalArgumentException("变量值不能包含 GS1 字段标记: " + key);
                }
            }
            String stream = Gs1DataMatrix.buildWithSeparators(VariableSupport.resolveContent(element, variables));
            return TSPL_ESCAPE.matcher(stream).replaceAll(match -> "~~".equals(match.group()) ? "~~" : "\u001d");
        }

        public Set<String> keys() {
            return VariableSupport.expressionKeys(expression);
        }
    }

    public record Binding(String key, String serialAi, DateTimeFormatter dateFormat, CodeExpression expression) {
        private Binding(String key, String serialAi, DateTimeFormatter dateFormat) {
            this(key, serialAi, dateFormat, null);
        }

        public List<String> keys() {
            return expression != null ? List.copyOf(expression.keys()) : isGs1() ? GS1_KEYS : List.of(key);
        }

        public boolean isGs1() {
            return serialAi != null || expression != null;
        }

        public int rotation() {
            return expression == null ? 90 : expression.rotation();
        }

        private String value(Map<String, String> variables) {
            if (expression != null) {
                return expression.encodedValue(variables);
            }
            if (isGs1()) {
                var element = JsonNodeFactory.instance.objectNode();
                element.put("contentMode", "variable");
                element.put("content", "(01){{diNo}}(11){{productionDate}}(17){{expiryDate}}("
                        + serialAi + "){{serialNo}}");
                return LabelRenderer.buildGs1Stream(element, variables).replace("~1", "\u001d");
            }
            String value = variables.get(key);
            return dateFormat == null ? value : LocalDate.parse(value).format(dateFormat);
        }
    }

    public static Binding binding(String name) {
        var text = TEXT.matcher(name);
        if (text.matches()) return new Binding(text.group(1), null, null);
        var date = DATE.matcher(name);
        if (!date.matches()) date = LEGACY_DATE.matcher(name);
        if (date.matches()) return new Binding(date.group(1), null, DATE_FORMATS.get(date.group(2)));
        var gs1 = GS1.matcher(name);
        return gs1.matches() ? new Binding(null, gs1.group(1), null) : null;
    }

    public static boolean isUdiCodeObject(String name) {
        return UDI_OBJECT.matcher(name).matches();
    }

    public static boolean isTextVariable(String name) {
        Binding binding = binding(name);
        return binding != null && !binding.isGs1();
    }

    public static Map<String, Binding> discover(List<LaserEntity> entities) {
        return discover(entities, Map.of());
    }

    public static Map<String, Binding> discover(List<LaserEntity> entities, Map<String, CodeExpression> expressions) {
        Map<String, Binding> result = new LinkedHashMap<>();
        Set<String> names = new HashSet<>();
        for (LaserEntity entity : entities) {
            if (!names.add(entity.name())) {
                throw new IllegalArgumentException("EZD 对象重名: " + entity.name());
            }
            Binding binding = binding(entity.name());
            CodeExpression expression = expressions.get(entity.name());
            if (expression != null && (binding == null || binding.isGs1())) {
                binding = new Binding(null, null, null, expression);
            }
            if (binding != null) {
                if (!entity.isText()) {
                    throw new IllegalArgumentException("EZD 缺少可更新对象: " + entity.name());
                }
                result.put(entity.name(), binding);
            }
        }
        for (String name : expressions.keySet()) {
            if (!names.contains(name) && !isTextVariable(name)) {
                throw new IllegalArgumentException("已配置的码表达式找不到 EZD 对象: " + name);
            }
        }
        return result;
    }

    public static List<String> requiredVariables(Map<String, Binding> bindings) {
        Set<String> required = new LinkedHashSet<>();
        bindings.values().forEach(binding -> required.addAll(binding.keys()));
        return KEYS.stream().filter(required::contains).toList();
    }

    public static Map<String, String> objectValues(Map<String, Binding> bindings, Map<String, String> variables) {
        for (String key : requiredVariables(bindings)) {
            String value = variables.get(key);
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException("动态变量未赋值: " + key);
            }
            if (value.indexOf('\0') >= 0) {
                throw new IllegalArgumentException("动态变量内容无效: " + key);
            }
            if (key.equals("productionDate") || key.equals("expiryDate")) {
                try {
                    if (!ISO_INPUT.matcher(value).matches()) throw new DateTimeParseException("", value, 0);
                    LocalDate date = LocalDate.parse(value);
                    if (date.getYear() == 0) throw new DateTimeParseException("", value, 0);
                } catch (DateTimeParseException e) {
                    throw new IllegalArgumentException("日期格式须为 yyyy-MM-dd，且日期必须有效: " + key, e);
                }
            }
        }
        Map<String, String> updates = new LinkedHashMap<>();
        bindings.forEach((name, binding) -> updates.put(name, binding.value(variables)));
        return updates;
    }
}
