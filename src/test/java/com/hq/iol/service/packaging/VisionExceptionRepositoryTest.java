package com.hq.iol.service.packaging;

import com.hq.iol.config.DbInitializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipFile;

import static org.assertj.core.api.Assertions.assertThat;

class VisionExceptionRepositoryTest {

    @TempDir
    Path temp;

    private SingleConnectionDataSource dataSource;
    private VisionExceptionRepository repository;

    @BeforeEach
    void setUp() {
        dataSource = new SingleConnectionDataSource("jdbc:sqlite:" + temp.resolve("app.db"), true);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new DbInitializer(jdbc);
        repository = new VisionExceptionRepository(jdbc);
    }

    @AfterEach
    void tearDown() {
        dataSource.close();
    }

    @Test
    void 等待任务和超时记录写入SQLite且同一序列号不重复() {
        repository.registerPending("2605283500", 1000, 5000, 4);
        assertThat(repository.findPending()).singleElement().satisfies(pending -> {
            assertThat(pending.serialNo()).isEqualTo("2605283500");
            assertThat(pending.deadlineAtMillis()).isEqualTo(5000);
        });
        repository.recordTimeout("2605283500", 1000, 5000, 4);
        repository.recordTimeout("2605283500", 2000, 8000, 6);

        assertThat(repository.findPending()).isEmpty();
        List<VisionException> entries = repository.findAll();
        assertThat(entries).hasSize(1);
        assertThat(entries.get(0).serialNo()).isEqualTo("2605283500");
        assertThat(entries.get(0).timeoutSeconds()).isEqualTo(4);
        assertThat(entries.get(0).timedOutAt()).isAfter(entries.get(0).refreshedAt());
    }

    @Test
    void 异常列表导出为包含表头和数据的Xlsx工作簿() throws Exception {
        repository.recordTimeout("2605283500", 1000, 5000, 4);
        Path output = temp.resolve("异常列表.xlsx");

        VisionExceptionExcelExporter.export(output, repository.findAll());

        try (ZipFile zip = new ZipFile(output.toFile(), StandardCharsets.UTF_8)) {
            assertThat(zip.getEntry("xl/workbook.xml")).isNotNull();
            String sheet = new String(zip.getInputStream(zip.getEntry("xl/worksheets/sheet1.xml")).readAllBytes(),
                    StandardCharsets.UTF_8);
            assertThat(sheet).contains("序列号", "刷新时间", "超时时间", "2605283500", "等待视觉结果超时");
        }
    }
}
