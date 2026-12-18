package com.hq.iol.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hq.iol.device.laser.LaserTransform;
import com.hq.iol.device.laser.LaserTransformSettings;
import com.hq.iol.label.TemplateRepository;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;

@Component
public class LaserTemplateSeeder {

    private static final String VERSION_KEY_PREFIX = "laser.template.migration.";
    private static final String CLEANUP_KEY = VERSION_KEY_PREFIX + "cleanup16";
    private static final String CLEANUP_VERSION = "19";
    private static final String VERSION = "22";
    private static final String PCA81_FRONT_RESOURCE = "GT-LS-HPL-0003-side";
    private static final String PCA81_FRONT_ROTATION_VERSION = "23";
    private static final String PCA81_FRONT_FONT_VERSION = "25";
    private static final String OUTER_BOX_PREVIEW_VERSION = "26";
    private static final String REGISTRATION_ALIGNMENT_VERSION = "27";
    private static final String PCA81_FRONT_FONT_HIERARCHY_VERSION = "28";
    private static final String PCA81_FRONT_ROW_ALIGNMENT_VERSION = "29";
    private static final String L312_L313_FRONT_FONT_VERSION = "30";
    private static final Set<String> L312_L313_FRONT_RESOURCES = Set.of(
            "GT-LS-HPL-0012-side", "GT-LS-HPL-0016-side");
    private static final Set<String> ROTATED_OUTER_BOX_RESOURCES = Set.of(
            "GT-LS-HPL-0003-front",
            "GT-LS-HPL-0012-front", "GT-LS-HPL-0012-side",
            "GT-LS-HPL-0016-front", "GT-LS-HPL-0016-side",
            "GT-LS-011-0005-front", "GT-LS-011-0005-side");
    private static final String TRANSFORM_PREFIX = "laser.transform.";
    private static final String TEMPLATE_OFFSET_DEFAULT_PREFIX = "laser.transform.migration.all-offset-v1.";
    private static final String INJECTOR_OFFSET_PREFIX = "laser.transform.migration.injector-offset-x-v1.";
    private static final Map<String, Double> INJECTOR_X_OFFSETS = Map.of(
            "GT-LS-011-0005-front", 43.0, "GT-LS-011-0005-side", 34.0);
    private static final String PCA81_LANDSCAPE =
            "GT-LS-HPL-0003_球面人工晶状体PCA81外盒包装标签_9.0_正面";
    private static final Set<String> RENAME_NAMES = Set.of(
            "GT-LS-HPL-0003_球面人工晶状体PCA81外盒包装标签_9.0_正面",
            "GT-LS-HPL-0003_球面人工晶状体PCA81外盒包装标签_9.0_侧面",
            "GT-LS-HPL-0012_非球面人工晶状体L-312外盒包装标签_5.0_正面",
            "GT-LS-HPL-0012_非球面人工晶状体L-312外盒包装标签_5.0_侧面",
            "GT-LS-HPL-0016_非球面人工晶状体L-313外盒包装标签_5.0_正面",
            "GT-LS-HPL-0016_非球面人工晶状体L-313外盒包装标签_5.0_侧面");
    private static final Set<String> PRINT_CODES = Set.of(
            "GT-LS-HPL-0004", "GT-LS-HPL-0013", "GT-LS-HPL-0017");
    private static final Set<String> REMOVED_NAMES = Set.of(
            "GT-LS-HPL-0003_球面人工晶状体PCA81外盒包装标签_9.0",
            "GT-LS-HPL-0012_非球面人工晶状体L-312外盒包装标签_5.0",
            "GT-LS-HPL-0016_非球面人工晶状体L-313外盒包装标签_5.0",
            "GT-LS-HPL-0004_球面人工晶状体PCA81自粘标签_6.0",
            "GT-LS-HPL-0013_非球面人工晶状体L-312自粘标签_5.0",
            "GT-LS-HPL-0017_非球面人工晶状体L-313自粘标签_5.0",
            "GT-LS-011-0005_植入器彩盒外标签打印模版_4.0");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final TemplateRepository templates;
    private final ConfigService config;
    private final Resource[] resources;

    public LaserTemplateSeeder(@Qualifier("laserTemplateRepository") TemplateRepository templates,
                               ConfigService config,
                               @Value("classpath*:laser-templates/*.json") Resource[] resources) {
        this.templates = templates;
        this.config = config;
        this.resources = resources;
    }

    @PostConstruct
    public void seed() throws Exception {
        if (!CLEANUP_VERSION.equals(config.get(CLEANUP_KEY))) {
            for (String name : REMOVED_NAMES) {
                templates.delete(name);
            }
            for (String name : RENAME_NAMES) {
                templates.delete(name);
                swapTransform(name);
            }
            config.saveAll(Map.of(CLEANUP_KEY, CLEANUP_VERSION));
        }
        for (Resource resource : resources) {
            String filename = resource.getFilename();
            if (filename == null || !filename.endsWith(".json")) {
                continue;
            }
            String code = filename.substring(0, filename.length() - 5);
            if (PRINT_CODES.contains(code)) {
                continue;
            }
            String versionKey = VERSION_KEY_PREFIX + code;
            boolean pca81Front = PCA81_FRONT_RESOURCE.equals(code);
            String version = pca81Front || ROTATED_OUTER_BOX_RESOURCES.contains(code)
                    ? OUTER_BOX_PREVIEW_VERSION : VERSION;
            if (pca81Front) {
                version = PCA81_FRONT_ROW_ALIGNMENT_VERSION;
            } else if (L312_L313_FRONT_RESOURCES.contains(code)) {
                version = L312_L313_FRONT_FONT_VERSION;
            }
            String json = new String(resource.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            String name = MAPPER.readTree(json).path("name").asText(code);
            String installedVersion = config.get(versionKey);
            if (version.equals(installedVersion)) {
                applyTemplateOffsetDefault(name, code);
                continue;
            }
            try {
                templates.update(name, json);
            } catch (IllegalStateException e) {
                templates.insert(name, json, false);
            }
            if (PCA81_LANDSCAPE.equals(name) && !(pca81Front
                    && (VERSION.equals(installedVersion) || PCA81_FRONT_ROTATION_VERSION.equals(installedVersion)
                        || PCA81_FRONT_FONT_VERSION.equals(installedVersion)
                        || OUTER_BOX_PREVIEW_VERSION.equals(installedVersion)
                        || REGISTRATION_ALIGNMENT_VERSION.equals(installedVersion)
                        || PCA81_FRONT_FONT_HIERARCHY_VERSION.equals(installedVersion)))) {
                LaserTransform current = LaserTransformSettings.load(config, name);
                LaserTransformSettings.save(config, name,
                        new LaserTransform(current.offsetXmm(), current.offsetYmm(), 0,
                                current.scaleX(), current.scaleY()), false);
            }
            applyTemplateOffsetDefault(name, code);
            config.saveAll(Map.of(versionKey, version));
        }
    }

    private void applyTemplateOffsetDefault(String name, String code) {
        Double injectorX = INJECTOR_X_OFFSETS.get(code);
        String migrationKey = TEMPLATE_OFFSET_DEFAULT_PREFIX + name;
        String injectorKey = INJECTOR_OFFSET_PREFIX + code;
        if (!"1".equals(config.get(migrationKey))) {
            LaserTransform current = LaserTransformSettings.load(config, name);
            LaserTransformSettings.save(config, name, new LaserTransform(injectorX == null ? 37 : injectorX, 27,
                    current.rotationDegrees(), current.scaleX(), current.scaleY()), false);
            config.saveAll(injectorX == null
                    ? Map.of(migrationKey, "1") : Map.of(migrationKey, "1", injectorKey, "1"));
        } else if (injectorX != null && !"1".equals(config.get(injectorKey))) {
            LaserTransform current = LaserTransformSettings.load(config, name);
            LaserTransformSettings.save(config, name, new LaserTransform(injectorX, current.offsetYmm(),
                    current.rotationDegrees(), current.scaleX(), current.scaleY()), false);
            config.saveAll(Map.of(injectorKey, "1"));
        }
    }

    private void swapTransform(String name) {
        String other = name.endsWith("_正面")
                ? name.substring(0, name.length() - 3) + "_侧面"
                : name.substring(0, name.length() - 3) + "_正面";
        String first = config.get(TRANSFORM_PREFIX + name);
        String second = config.get(TRANSFORM_PREFIX + other);
        if ((first != null && !first.isBlank()) || (second != null && !second.isBlank())) {
            config.saveAll(Map.of(
                    TRANSFORM_PREFIX + name, second == null ? "" : second,
                    TRANSFORM_PREFIX + other, first == null ? "" : first));
        }
    }
}
