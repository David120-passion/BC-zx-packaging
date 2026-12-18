package com.hq.iol.device.laser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hq.iol.config.ConfigService;

import java.util.Map;

public record LaserProcessSettings(Double matrixHatchLineMm) {
    private static final String PREFIX = "laser.process.";
    private static final String FIELD = "laserProcess";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    public static final LaserProcessSettings DEFAULT = new LaserProcessSettings(null);

    public LaserProcessSettings {
        if (matrixHatchLineMm != null && matrixHatchLineMm != 0.02
                && matrixHatchLineMm != 0.03 && matrixHatchLineMm != 0.05) {
            throw new IllegalArgumentException("二维码填充线间距须为 0.02、0.03 或 0.05 mm");
        }
    }

    public static LaserProcessSettings load(ConfigService config, String name) {
        String value = config.get(PREFIX + name);
        return value == null || value.isBlank() ? DEFAULT : read(readObject(value));
    }

    public void save(ConfigService config, String name) {
        config.saveAll(Map.of(PREFIX + name, toJson().toString()));
    }

    public String applyToTemplate(String designJson) {
        ObjectNode design = readObject(designJson);
        design.set(FIELD, toJson());
        return design.toString();
    }

    public static String applySaved(ConfigService config, String designJson) {
        ObjectNode design = readObject(designJson);
        if (design.has(FIELD)) {
            design.set(FIELD, fromTemplate(design).toJson());
            return design.toString();
        }
        String saved = config.get(PREFIX + design.path("name").asText("打标模板"));
        if (saved == null || saved.isBlank()) {
            return designJson;
        }
        LaserProcessSettings settings = read(readObject(saved));
        design.set(FIELD, settings.toJson());
        return design.toString();
    }

    static LaserProcessSettings fromTemplate(JsonNode design) {
        return design.has(FIELD) ? read(design.get(FIELD)) : DEFAULT;
    }

    ObjectNode toJson() {
        ObjectNode node = MAPPER.createObjectNode();
        if (matrixHatchLineMm != null) node.put("matrixHatchLineMm", matrixHatchLineMm);
        return node;
    }

    private static LaserProcessSettings read(JsonNode node) {
        if (!node.isObject()) throw new IllegalArgumentException("打标工艺参数必须为 JSON 对象");
        return new LaserProcessSettings(number(node, "matrixHatchLineMm"));
    }

    private static Double number(JsonNode node, String key) {
        JsonNode value = node.get(key);
        if (value == null || value.isNull()) return null;
        if (!value.isNumber()) throw new IllegalArgumentException("打标工艺参数不是数字: " + key);
        return value.doubleValue();
    }

    private static ObjectNode readObject(String json) {
        try {
            if (MAPPER.readTree(json) instanceof ObjectNode node) return node;
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalArgumentException("打标模板或工艺参数无法解析", e);
        }
        throw new IllegalArgumentException("打标模板或工艺参数必须为 JSON 对象");
    }
}
