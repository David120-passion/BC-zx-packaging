package com.hq.iol.service;

import com.hq.iol.config.ConfigKeys;
import com.hq.iol.config.ConfigService;
import com.hq.iol.config.DbInitializer;
import com.hq.iol.label.LabelSeed;
import com.hq.iol.label.TemplateRepository;
import io.vertx.core.Vertx;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PrintServiceTemplateTest {

    @TempDir
    Path dir;

    private final List<SingleConnectionDataSource> dataSources = new ArrayList<>();
    private Vertx vertx;

    private PrintService newService() {
        return newFixture().service();
    }

    private Fixture newFixture() {
        String url = "jdbc:sqlite:" + dir.resolve("t.db");
        SingleConnectionDataSource ds = new SingleConnectionDataSource(url, true);
        dataSources.add(ds);
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        DbInitializer init = new DbInitializer(jdbc);
        ConfigService config = new ConfigService(jdbc, init);
        TemplateRepository repo = new TemplateRepository(jdbc, init);
        LabelSeed.seedAll(repo);
        vertx = Vertx.vertx();
        return new Fixture(new PrintService(config, repo, vertx, new PrinterRegistry(config)), repo);
    }

    private record Fixture(PrintService service, TemplateRepository repo) {
    }

    @AfterEach
    void releaseConnections() throws Exception {
        dataSources.forEach(SingleConnectionDataSource::close);
        if (vertx != null) {
            vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void 模板变量列表合并GS1必需变量() {
        PrintService ps = newService();
        Set<String> vars = ps.templateVariables(LabelSeed.LENS_NAME);
        assertThat(vars).contains("serialNo", "diNo", "sterileDate", "type");
    }

    @Test
    void buildTspl从仓储取模板并渲染() {
        PrintService ps = newService();
        String tspl = ps.buildTspl(LabelSeed.LENS_NAME, Map.of(
                "diNo", "06975897610400", "sterileDate", "2026-05-28", "expiryDate", "2031-05-28",
                "serialNo", "2605283500", "type", "AT2000", "power", "+20.0D",
                "totalDia", "12.0", "bodyDia", "6.0"));
        assertThat(tspl).contains("DMATRIX");
        assertThat(tspl).contains("2605283500");
        assertThat(tspl).endsWith("PRINT 1,1\r\n");
    }

    @Test
    void 打印优先使用模板Dpi而非全局默认值() {
        Fixture fixture = newFixture();
        fixture.repo().insert("DPI300", "{\"version\":1,\"dpi\":300,\"widthMm\":60,\"heightMm\":40,"
                + "\"elements\":[{\"id\":\"t\",\"type\":\"text\",\"x\":3,\"y\":2,"
                + "\"fontSizeMm\":3,\"content\":\"X\"}]}", false);
        String tspl = fixture.service().buildTspl("DPI300", Map.of());
        assertThat(tspl).contains("BITMAP 0,0,89,472,0,");
    }

    @Test
    void 当前画布可直接生成Tspl() {
        Fixture fixture = newFixture();
        String design = "{\"version\":1,\"dpi\":300,\"widthMm\":60,\"heightMm\":40,"
                + "\"elements\":[{\"id\":\"t\",\"type\":\"text\",\"x\":3,\"y\":2,"
                + "\"fontSizeMm\":3,\"content\":\"X\"}]}";
        String tspl = fixture.service().previewTspl(design, Map.of());
        assertThat(tspl).contains("BITMAP 0,0,89,472,0,");
        assertThat(tspl).endsWith("PRINT 1,1\r\n");
    }

    @Test
    void 包装标签内容未变时复用渲染且模板或变量变化时重新渲染() {
        Fixture fixture = newFixture();
        String design = """
                {"dpi":203,"widthMm":25,"heightMm":15,
                 "elements":[{"type":"qrcode","x":2,"y":2,"sizeMm":5,
                              "contentMode":"variable","variableKey":"serialNo"}]}
                """;
        fixture.repo().insert("包装", design, false);
        Map<String, String> vars = new HashMap<>(Map.of("serialNo", "001"));
        String first = fixture.service().preparePackagingTspl("包装", vars);
        assertThat(fixture.service().preparePackagingTspl("包装", Map.copyOf(vars))).isSameAs(first);
        vars.put("serialNo", "002");
        String changed = fixture.service().preparePackagingTspl("包装", vars);
        assertThat(changed).contains("002").isNotEqualTo(first);
        fixture.repo().update("包装", design.replace("\"widthMm\":25", "\"widthMm\":30"));
        assertThat(fixture.service().preparePackagingTspl("包装", vars)).startsWith("SIZE 30 mm");
    }

    @Test
    void 包装标签的实时日期每次渲染() {
        Fixture fixture = newFixture();
        fixture.repo().insert("实时", """
                {"dpi":203,"widthMm":25,"heightMm":15,
                 "elements":[{"type":"datetime","x":2,"y":2,"format":"yyyy"}]}
                """, false);
        String first = fixture.service().preparePackagingTspl("实时", Map.of());
        assertThat(fixture.service().preparePackagingTspl("实时", Map.of())).isNotSameAs(first);
    }

    @Test
    void 模板不存在抛异常() {
        PrintService ps = newService();
        assertThatThrownBy(() -> ps.buildTspl("不存在", Map.of()))
                .isInstanceOf(IllegalStateException.class);
    }
}
