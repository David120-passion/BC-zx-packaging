package com.hq.iol.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hq.iol.device.laser.LaserDesignCompiler;
import com.hq.iol.label.TemplateRepository;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LaserTemplateSeederTest {

    private static final String KEY = "laser.template.migration.GT-LS-HPL-0003";

    @Test
    void 首次启动更新已有模板并记录版本() throws Exception {
        TemplateRepository repository = mock(TemplateRepository.class);
        ConfigService config = mock(ConfigService.class);
        when(config.get(KEY)).thenReturn(null);
        new LaserTemplateSeeder(repository, config, resources("GT-LS-HPL-0003")).seed();

        verify(repository).update(anyString(), anyString());
        verify(config).saveAll(Map.of(KEY, "22"));
        verify(repository, never()).insert(anyString(), anyString(), anyBoolean());
    }

    @Test
    void 模板不存在时插入且已迁移不重复处理() throws Exception {
        TemplateRepository repository = mock(TemplateRepository.class);
        ConfigService config = mock(ConfigService.class);
        when(config.get(KEY)).thenReturn(null);
        doThrow(new IllegalStateException("模板不存在")).when(repository).update(anyString(), anyString());
        new LaserTemplateSeeder(repository, config, resources("GT-LS-HPL-0003")).seed();
        verify(repository).insert(anyString(), anyString(), anyBoolean());

        ConfigService migrated = mock(ConfigService.class);
        when(migrated.get(KEY)).thenReturn("22");
        new LaserTemplateSeeder(repository, migrated, resources("GT-LS-HPL-0003")).seed();
        verify(migrated, never()).saveAll(Map.of(KEY, "22"));
    }

    @Test
    void 多份模板分别注册并记录各自版本() throws Exception {
        TemplateRepository repository = mock(TemplateRepository.class);
        ConfigService config = mock(ConfigService.class);
        new LaserTemplateSeeder(repository, config,
                resources("GT-LS-HPL-0003-front", "GT-LS-HPL-0012")).seed();

        verify(repository, times(2)).update(anyString(), anyString());
        verify(config).saveAll(Map.of("laser.template.migration.GT-LS-HPL-0003-front", "26"));
        verify(config).saveAll(Map.of("laser.template.migration.GT-LS-HPL-0012", "22"));
    }

    @Test
    void PCA81正面保留偏移并清零旋转() throws Exception {
        String name = "GT-LS-HPL-0003_球面人工晶状体PCA81外盒包装标签_9.0_正面";
        String transformKey = "laser.transform." + name;
        TemplateRepository repository = mock(TemplateRepository.class);
        ConfigService config = mock(ConfigService.class);
        when(config.get(transformKey)).thenReturn("{\"x\":1.5,\"y\":-2,\"rotation\":90}");
        Resource resource = new ByteArrayResource(("{\"name\":\"" + name + "\"}")
                .getBytes(StandardCharsets.UTF_8)) {
            @Override
            public String getFilename() {
                return "GT-LS-HPL-0003-front.json";
            }
        };

        new LaserTemplateSeeder(repository, config, new Resource[]{resource}).seed();

        verify(config).saveAll(Map.of(transformKey,
                "{\"x\":1.5,\"y\":-2.0,\"rotation\":0.0,\"scaleX\":1.0,\"scaleY\":1.0}"));
    }

    @Test
    void 所有打标模板默认偏移为37和27且只迁移一次() throws Exception {
        String frontName = "测试_正面";
        String sideName = "测试_侧面";
        String frontKey = "laser.transform." + frontName;
        String sideKey = "laser.transform." + sideName;
        String frontMigrationKey = "laser.transform.migration.all-offset-v1." + frontName;
        String sideMigrationKey = "laser.transform.migration.all-offset-v1." + sideName;
        TemplateRepository repository = mock(TemplateRepository.class);
        ConfigService config = mock(ConfigService.class);
        when(config.get(frontKey)).thenReturn("{\"x\":1,\"y\":2,\"rotation\":90,\"scaleX\":1.1,\"scaleY\":0.9}");
        when(config.get(sideKey)).thenReturn("{\"x\":3,\"y\":4,\"rotation\":0,\"scaleX\":1.0,\"scaleY\":1.0}");
        Resource[] resources = {namedResource("front.json", frontName), namedResource("side.json", sideName)};

        new LaserTemplateSeeder(repository, config, resources).seed();

        verify(config).saveAll(Map.of(frontKey,
                "{\"x\":37.0,\"y\":27.0,\"rotation\":90.0,\"scaleX\":1.1,\"scaleY\":0.9}"));
        verify(config).saveAll(Map.of(sideKey,
                "{\"x\":37.0,\"y\":27.0,\"rotation\":0.0,\"scaleX\":1.0,\"scaleY\":1.0}"));
        verify(config).saveAll(Map.of(frontMigrationKey, "1"));
        verify(config).saveAll(Map.of(sideMigrationKey, "1"));

        when(config.get(frontMigrationKey)).thenReturn("1");
        when(config.get(sideMigrationKey)).thenReturn("1");
        new LaserTemplateSeeder(repository, config, resources).seed();
        verify(config, times(1)).saveAll(Map.of(frontKey,
                "{\"x\":37.0,\"y\":27.0,\"rotation\":90.0,\"scaleX\":1.1,\"scaleY\":0.9}"));
        verify(config, times(1)).saveAll(Map.of(sideKey,
                "{\"x\":37.0,\"y\":27.0,\"rotation\":0.0,\"scaleX\":1.0,\"scaleY\":1.0}"));
    }

    @Test
    void 植入器正侧面更新X并保留现有其他校准() throws Exception {
        ConfigService config = mock(ConfigService.class);
        TemplateRepository repository = mock(TemplateRepository.class);
        String front = "植入器_正面";
        String side = "植入器_侧面";
        String prefix = "laser.transform.";
        String migration = prefix + "migration.injector-offset-x-v1.";
        Resource[] resources = {namedResource("GT-LS-011-0005-front.json", front),
                namedResource("GT-LS-011-0005-side.json", side)};
        when(config.get(prefix + "migration.all-offset-v1." + front)).thenReturn("1");
        when(config.get(prefix + "migration.all-offset-v1." + side)).thenReturn("1");
        when(config.get(prefix + front)).thenReturn("{\"x\":37,\"y\":26,\"rotation\":90,\"scaleX\":1.1}");
        when(config.get(prefix + side)).thenReturn("{\"x\":37,\"y\":28,\"rotation\":0}");
        LaserTemplateSeeder seeder = new LaserTemplateSeeder(repository, config, resources);

        seeder.seed();
        when(config.get(migration + "GT-LS-011-0005-front")).thenReturn("1");
        when(config.get(migration + "GT-LS-011-0005-side")).thenReturn("1");
        seeder.seed();

        verify(config, times(1)).saveAll(Map.of(prefix + front,
                "{\"x\":43.0,\"y\":26.0,\"rotation\":90.0,\"scaleX\":1.1,\"scaleY\":1.0}"));
        verify(config, times(1)).saveAll(Map.of(prefix + side,
                "{\"x\":34.0,\"y\":28.0,\"rotation\":0.0,\"scaleX\":1.0,\"scaleY\":1.0}"));
    }

    @Test
    void PCA81正面模板文件已整体旋转九十度() throws Exception {
        var root = new ObjectMapper().readTree(new ClassPathResource(
                "laser-templates/GT-LS-HPL-0003-side.json").getInputStream());
        assertEquals("GT-LS-HPL-0003_球面人工晶状体PCA81外盒包装标签_9.0_正面",
                root.path("name").asText());
        assertEquals(30, root.path("widthMm").asDouble());
        assertEquals(60, root.path("heightMm").asDouble());
        var design = LaserDesignCompiler.compile(root.toString(), Map.of("power", "+20.0D"));
        assertEquals(30, design.widthMm());
        assertEquals(60, design.heightMm());
        assertEquals(90, design.objects().stream()
                .filter(object -> object.name().equals("model_label"))
                .findFirst().orElseThrow().rotation());
    }

    private static Resource namedResource(String filename, String name) {
        return new ByteArrayResource(("{\"name\":\"" + name + "\"}")
                .getBytes(StandardCharsets.UTF_8)) {
            @Override
            public String getFilename() {
                return filename;
            }
        };
    }

    private static Resource[] resources(String... codes) {
        Resource[] resources = new Resource[codes.length];
        for (int i = 0; i < codes.length; i++) {
            String code = codes[i];
            resources[i] = new ByteArrayResource(("{\"name\":\"" + code + "\"}")
                    .getBytes(StandardCharsets.UTF_8)) {
                @Override
                public String getFilename() {
                    return code + ".json";
                }
            };
        }
        return resources;
    }
}
