package com.hq.iol.device.printer;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Set;

/** 通用 GS1 AI 表达式转 TSPL DMATRIX 码流。 */
public final class Gs1DataMatrix {

    private static final String FNC1 = "~1";
    private static final DateTimeFormatter YYMMDD = DateTimeFormatter.ofPattern("yyMMdd");
    private static final Set<String> PREDEFINED_PREFIXES = Set.of("00", "01", "02", "03", "04",
            "11", "12", "13", "15", "16", "17", "20", "31", "32", "33", "34", "35", "36", "41");

    private Gs1DataMatrix() {
    }

    public static String build(String expression) {
        return build(expression, false);
    }

    public static String buildWithSeparators(String expression) {
        return build(expression, true);
    }

    private static String build(String expression, boolean autoSeparate) {
        if (expression == null || expression.isBlank()) {
            throw new IllegalArgumentException("GS1 内容不能为空");
        }
        String input = expression.trim();
        if (input.startsWith(FNC1)) {
            input = input.substring(FNC1.length());
        }
        if (autoSeparate && !input.startsWith("(")) {
            throw new IllegalArgumentException("GS1 表达式须从括号中的 AI 开始，例如 (01)");
        }
        StringBuilder stream = new StringBuilder();
        int position = 0;
        while (position < input.length()) {
            if (input.charAt(position) == '(') {
                int close = input.indexOf(')', position);
                if (close < 0) {
                    throw new IllegalArgumentException("GS1 AI 括号未闭合: " + input);
                }
                String ai = input.substring(position + 1, close);
                if (!ai.matches("\\d{2,4}")) {
                    throw new IllegalArgumentException("GS1 AI 须为 2–4 位数字: " + ai);
                }
                int next = input.indexOf('(', close + 1);
                String value = input.substring(close + 1, next >= 0 ? next : input.length());
                if (value.isEmpty() || value.indexOf(')') >= 0) {
                    throw new IllegalArgumentException("GS1 AI " + ai + " 的内容为空或括号不匹配");
                }
                String formatted = formatValue(ai, value);
                if (autoSeparate) validateCommonAi(ai, formatted);
                stream.append(ai).append(formatted);
                if (autoSeparate && next >= 0 && !PREDEFINED_PREFIXES.contains(ai.substring(0, 2))
                        && !value.endsWith(FNC1)) {
                    stream.append(FNC1);
                }
                position = next >= 0 ? next : input.length();
            } else {
                int next = input.indexOf('(', position);
                String value = input.substring(position, next >= 0 ? next : input.length());
                if (value.indexOf(')') >= 0) {
                    throw new IllegalArgumentException("GS1 AI 括号不匹配: " + value);
                }
                stream.append(value);
                position = next >= 0 ? next : input.length();
            }
        }
        if (stream.length() == 0) {
            throw new IllegalArgumentException("GS1 内容不能为空");
        }
        String content = stream.toString();
        if (!content.chars().allMatch(Gs1DataMatrix::isSafeChar)) {
            throw new IllegalArgumentException("GS1 内容仅支持可见 ASCII，且不能包含引号或反斜杠");
        }
        return FNC1 + escape(content);
    }

    private static void validateCommonAi(String ai, String value) {
        String data = value.endsWith(FNC1) ? value.substring(0, value.length() - FNC1.length()) : value;
        if (("01".equals(ai) || "02".equals(ai)) && !data.matches("[0-9]{14}")) {
            throw new IllegalArgumentException("GS1 AI " + ai + " 须填写 14 位数字");
        }
        if (("10".equals(ai) || "21".equals(ai)) && (data.isEmpty() || data.length() > 20)) {
            throw new IllegalArgumentException("GS1 AI " + ai + " 须填写 1–20 个字符");
        }
    }

    private static String formatValue(String ai, String value) {
        if (!"11".equals(ai) && !"12".equals(ai) && !"17".equals(ai)) {
            return value;
        }
        if (value.matches("\\d{6}")) {
            return value;
        }
        try {
            return LocalDate.parse(value).format(YYMMDD);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(
                    "GS1 AI " + ai + " 日期须为 yyMMdd 或 yyyy-MM-dd，实际值: " + value, e);
        }
    }

    private static boolean isSafeChar(int c) {
        return c >= 0x20 && c <= 0x7E && c != '"' && c != '\\';
    }

    private static String escape(String value) {
        StringBuilder escaped = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '~' && i + 1 < value.length() && value.charAt(i + 1) == '1') {
                escaped.append(FNC1);
                i++;
            } else if (c == '~') {
                escaped.append("~~");
            } else {
                escaped.append(c);
            }
        }
        return escaped.toString();
    }
}
