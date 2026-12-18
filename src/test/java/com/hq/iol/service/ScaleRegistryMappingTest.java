package com.hq.iol.service;

import com.hq.iol.config.ConfigService;
import com.hq.iol.config.DbInitializer;
import com.hq.iol.device.scale.ScaleProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ScaleRegistryMappingTest {

    @TempDir
    Path dir;

    @Test
    void 按电子秤名称包含的数字映射PLC编号() {
        var dataSource = new SingleConnectionDataSource("jdbc:sqlite:" + dir.resolve("scale.db"), true);
        try {
            var jdbc = new JdbcTemplate(dataSource);
            var registry = new ScaleRegistry(new ConfigService(jdbc, new DbInitializer(jdbc)));
            registry.saveAll(List.of(
                    new ScaleProfile("a", "包装线1号称", "COM7", ""),
                    new ScaleProfile("b", "二楼2号电子秤", "COM8", ""),
                    new ScaleProfile("c", "备用秤3", "COM9", "")), "a");

            assertThat(registry.get(1).port()).isEqualTo("COM7");
            assertThat(registry.get(2).port()).isEqualTo("COM8");
            assertThat(registry.get(3).port()).isEqualTo("COM9");
            assertThatThrownBy(() -> registry.get(4)).isInstanceOf(IllegalArgumentException.class);
        } finally {
            dataSource.close();
        }
    }

    @Test
    void 缺少名称中对应数字时给出明确错误() {
        var dataSource = new SingleConnectionDataSource("jdbc:sqlite:" + dir.resolve("missing.db"), true);
        try {
            var jdbc = new JdbcTemplate(dataSource);
            var registry = new ScaleRegistry(new ConfigService(jdbc, new DbInitializer(jdbc)));

            assertThatThrownBy(() -> registry.get(2))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("名称中包含 2");
        } finally {
            dataSource.close();
        }
    }
}
