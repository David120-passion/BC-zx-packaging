package com.hq.iol.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hq.iol.label.LabelTemplate;
import com.hq.iol.label.PrintTemplateName;
import com.hq.iol.label.TemplateRepository;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
public class PrintTemplateSeeder {

    private static final String VERSION_KEY_PREFIX = "print.template.migration.";
    private static final String CLEANUP_KEY = VERSION_KEY_PREFIX + "cleanup2";
    private static final String VERSION = "3";
    private static final Map<String, Integer> PRINT_RECIPES = Map.of(
            "GT-LS-HPL-0004", 2, "GT-LS-HPL-0013", 3, "GT-LS-HPL-0017", 4);
    private static final String INJECTOR_NAME = "GT-LS-011-0005_植入器彩盒外标签打印模版_4.0";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final TemplateRepository templates;
    private final ConfigService config;
    private final Resource[] resources;

    public PrintTemplateSeeder(TemplateRepository templates, ConfigService config,
                               @Value("classpath*:laser-templates/*.json") Resource[] resources) {
        this.templates = templates;
        this.config = config;
        this.resources = resources;
    }

    @PostConstruct
    public void seed() throws Exception {
        if (!"2".equals(config.get(CLEANUP_KEY))) {
            templates.delete(INJECTOR_NAME);
            config.saveAll(Map.of(CLEANUP_KEY, "2"));
        }
        for (Resource resource : resources) {
            String filename = resource.getFilename();
            if (filename == null || !filename.endsWith(".json")) {
                continue;
            }
            String code = filename.substring(0, filename.length() - 5);
            Integer recipe = PRINT_RECIPES.get(code);
            if (recipe == null) {
                continue;
            }
            String versionKey = VERSION_KEY_PREFIX + code;
            if (VERSION.equals(config.get(versionKey))) {
                continue;
            }
            migrate(resource, code, recipe);
            config.saveAll(Map.of(versionKey, VERSION));
        }
    }

    private void migrate(Resource resource, String code, int recipe) throws Exception {
        var existing = templates.findAll();
        if (existing.stream().anyMatch(template -> PrintTemplateName.recipeOf(template.name()) == recipe)) {
            return;
        }
        ObjectNode design;
        try (var stream = resource.getInputStream()) {
            design = (ObjectNode) MAPPER.readTree(stream);
        }
        String oldName = design.path("name").asText(code);
        String name = "R" + recipe + "-" + oldName.replaceFirst("^" + code + "_", "");
        LabelTemplate old = existing.stream().filter(template -> template.name().equals(oldName)).findFirst().orElse(null);
        if (old != null) {
            ObjectNode saved = (ObjectNode) MAPPER.readTree(old.designJson());
            templates.savePrintTemplate(oldName, name, saved.put("name", name).toString());
        } else {
            templates.insertPrintTemplate(name, design.put("name", name).toString());
        }
    }
}
