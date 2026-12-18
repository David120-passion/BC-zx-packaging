package com.hq.iol.config;

import com.hq.iol.label.TemplateRepository;
import com.hq.iol.label.PrintTemplateName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PrintTemplateSeederTest {

    @Test
    void 自粘模板注册到打印库且植入器不再注册() throws Exception {
        TemplateRepository repository = mock(TemplateRepository.class);
        ConfigService config = mock(ConfigService.class);
        new PrintTemplateSeeder(repository, config,
                resources("GT-LS-HPL-0004", "GT-LS-HPL-0013", "GT-LS-HPL-0017", "GT-LS-011-0005",
                        "GT-LS-HPL-0003-front")).seed();

        verify(repository).insertPrintTemplate(org.mockito.ArgumentMatchers.eq("R2-GT-LS-HPL-0004"), anyString());
        verify(repository).insertPrintTemplate(org.mockito.ArgumentMatchers.eq("R3-GT-LS-HPL-0013"), anyString());
        verify(repository).insertPrintTemplate(org.mockito.ArgumentMatchers.eq("R4-GT-LS-HPL-0017"), anyString());
        verify(config).saveAll(Map.of("print.template.migration.GT-LS-HPL-0004", "3"));
        verify(config).saveAll(Map.of("print.template.migration.GT-LS-HPL-0013", "3"));
        verify(config).saveAll(Map.of("print.template.migration.GT-LS-HPL-0017", "3"));
        verify(config, never()).saveAll(Map.of("print.template.migration.GT-LS-011-0005", "3"));
        verify(config, never()).saveAll(Map.of("print.template.migration.GT-LS-HPL-0003-front", "3"));
    }

    @Test
    void 已注册打印模板不重复迁移() throws Exception {
        TemplateRepository repository = mock(TemplateRepository.class);
        ConfigService config = mock(ConfigService.class);
        when(config.get("print.template.migration.GT-LS-HPL-0004")).thenReturn("3");
        new PrintTemplateSeeder(repository, config, resources("GT-LS-HPL-0004")).seed();

        verify(repository, never()).insertPrintTemplate(anyString(), anyString());
        verify(repository, never()).savePrintTemplate(anyString(), anyString(), anyString());
        verify(config, never()).saveAll(Map.of("print.template.migration.GT-LS-HPL-0004", "3"));
    }

    @Test
    void 旧配方迁移保留用户版式且打印配方必须唯一() throws Exception {
        try (var dataSource = new SingleConnectionDataSource("jdbc:sqlite::memory:", true)) {
            var jdbc = new JdbcTemplate(dataSource);
            var initializer = new DbInitializer(jdbc);
            var repository = new TemplateRepository(jdbc, initializer);
            var config = new ConfigService(jdbc, initializer);
            String oldName = "GT-LS-HPL-0004";
            repository.insert(oldName, "{\"widthMm\":50.013}", false);
            long oldId = repository.findByName(oldName).id();
            config.saveAll(Map.of("print.template.migration." + oldName, "2"));

            var seeder = new PrintTemplateSeeder(repository, config, resources(oldName, "GT-LS-HPL-0017"));
            seeder.seed();
            seeder.seed();

            var migrated = repository.findPrintTemplate(2);
            assertThat(migrated.id()).isEqualTo(oldId);
            assertThat(migrated.designJson()).contains("\"widthMm\":50.013");
            assertThat(repository.findAll()).hasSize(2);
            assertThat(PrintTemplateName.nextName(repository.findAll())).isEqualTo("R5-新模板");
            assertThatThrownBy(() -> repository.insertPrintTemplate("R2-重复模板", "{}"))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> repository.savePrintTemplate(migrated.name(), "R02-模板", "{}"))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> repository.findPrintTemplate(3)).isInstanceOf(IllegalStateException.class);
            repository.insertPrintTemplate("R20-其他模板", "{}");
            assertThat(repository.findPrintTemplate(2)).isEqualTo(migrated);
            repository.insert("R2-旧数据冲突", "{}", false);
            assertThatThrownBy(() -> repository.findPrintTemplate(2)).isInstanceOf(IllegalStateException.class);
        }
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
