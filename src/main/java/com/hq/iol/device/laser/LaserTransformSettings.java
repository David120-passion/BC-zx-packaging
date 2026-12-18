package com.hq.iol.device.laser;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hq.iol.config.ConfigKeys;
import com.hq.iol.config.ConfigService;

import java.util.Map;

public final class LaserTransformSettings {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String PREFIX = "laser.transform.";

    private LaserTransformSettings() {
    }

    public static LaserTransform load(ConfigService config, String templateName) {
        String json = config.get(PREFIX + templateName);
        if (json == null || json.isBlank()) {
            json = config.get(ConfigKeys.LASER_TRANSFORM_GLOBAL);
        }
        try {
            if (json == null || json.isBlank()) {
                return new LaserTransform(0, 0, 0);
            }
            var node = MAPPER.readTree(json);
            return new LaserTransform(node.path("x").asDouble(), node.path("y").asDouble(),
                    node.path("rotation").asDouble(), node.path("scaleX").asDouble(1),
                    node.path("scaleY").asDouble(1));
        } catch (Exception e) {
            throw new IllegalArgumentException("打标区域调试参数无法解析: " + templateName, e);
        }
    }

    public static void save(ConfigService config, String templateName, LaserTransform transform, boolean global) {
        String key = global ? ConfigKeys.LASER_TRANSFORM_GLOBAL : PREFIX + templateName;
        String json = String.format(java.util.Locale.ROOT,
                "{\"x\":%s,\"y\":%s,\"rotation\":%s,\"scaleX\":%s,\"scaleY\":%s}",
                transform.offsetXmm(), transform.offsetYmm(), transform.rotationDegrees(),
                transform.scaleX(), transform.scaleY());
        config.saveAll(global ? Map.of(key, json, PREFIX + templateName, "") : Map.of(key, json));
    }
}
