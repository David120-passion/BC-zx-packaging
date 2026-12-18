package com.hq.iol.device.laser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hq.iol.label.LabelRenderer;
import com.hq.iol.label.VariableSupport;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class EzdBindings {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Set<String> TEXT_TYPES = Set.of("text", "datamatrix", "qrcode", "barcode");
    private static final JsonNode DEFINITIONS = loadDefinitions();

    private EzdBindings() {
    }

    public static List<String> templateNames() {
        return DEFINITIONS.properties().stream()
                .map(Map.Entry::getKey).toList();
    }

    public static Set<String> requiredVariables(String template) {
        return VariableSupport.extractRequired(definition(template).toString());
    }

    public static Map<String, String> objectValues(String template, Map<String, String> values) {
        Map<String, String> updates = new LinkedHashMap<>();
        for (String key : requiredVariables(template)) {
            String value = values.get(key);
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException("动态变量未赋值: " + key);
            }
        }
        for (JsonNode element : definition(template).path("elements")) {
            if (!isBinding(element)) continue;
            String name = objectName(element);
            String text = isGs1(element)
                    ? LabelRenderer.buildGs1Stream(element, values).replace("~1", "\u001d")
                    : VariableSupport.resolveContent(element, values);
            if (text.isBlank() || text.indexOf('\0') >= 0) {
                throw new IllegalArgumentException("EZCAD 对象内容无效: " + name);
            }
            if (updates.putIfAbsent(name, text) != null) {
                throw new IllegalArgumentException("EZCAD 对象绑定重复: " + name);
            }
        }
        return updates;
    }

    public static Map<String, String> objectBindings(String template) {
        Map<String, String> bindings = new LinkedHashMap<>();
        for (JsonNode element : definition(template).path("elements")) {
            if (isBinding(element)) {
                bindings.put(objectName(element), isGs1(element) ? element.path("content").asText()
                        : element.path("variableKey").asText());
            }
        }
        return bindings;
    }

    public static Map<String, Double> gs1Rotations(String template) {
        Map<String, Double> rotations = new LinkedHashMap<>();
        for (JsonNode element : definition(template).path("elements")) {
            if (isBinding(element) && isGs1(element)) {
                rotations.put(objectName(element), element.path("ezdRotationDegrees").asDouble());
            }
        }
        return rotations;
    }

    private static JsonNode definition(String template) {
        JsonNode found = DEFINITIONS.get(template);
        if (found == null) throw new IllegalArgumentException("未配置 EZD 模板: " + template);
        return found;
    }

    private static JsonNode loadDefinitions() {
        try (var resource = EzdBindings.class.getResourceAsStream("/ezd-templates/bindings.json")) {
            if (resource == null) throw new IOException("缺少 EZD 参数配置");
            return MAPPER.readTree(resource);
        } catch (IOException e) {
            throw new IllegalStateException("无法读取 EZD 参数配置", e);
        }
    }

    private static boolean isBinding(JsonNode element) {
        if (!"variable".equals(element.path("contentMode").asText())) return false;
        if (!TEXT_TYPES.contains(element.path("type").asText())) {
            throw new IllegalArgumentException("EZCAD 对象类型不支持动态传参: " + element.path("id").asText());
        }
        return true;
    }

    private static boolean isGs1(JsonNode element) {
        return "datamatrix".equals(element.path("type").asText()) && element.path("gs1").asBoolean();
    }

    private static String objectName(JsonNode element) {
        String name = element.path("id").asText();
        if (name.isBlank()) throw new IllegalArgumentException("动态对象缺少 EZCAD 对象名称");
        return name;
    }
}

