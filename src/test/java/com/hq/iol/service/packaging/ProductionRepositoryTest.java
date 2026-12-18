package com.hq.iol.service.packaging;

import com.hq.iol.config.ConfigKeys;
import com.hq.iol.config.ConfigService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.LocalDate;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProductionRepositoryTest {

    @TempDir
    Path temp;

    @Test
    void 查询最新晶体记录并保存重量和视觉结果() throws Exception {
        ProductionRepository repository = repository();
        try (var connection = DriverManager.getConnection(url());
             var statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO ProductInfo_LaserMark(Type,ProductSN,Power,SterileDate,Weight,"
                    + "QRcodecheck,IOLinPosition,FinishTime) VALUES('PCA81','2605283500','+22.0D',"
                    + "'2026-06-27',1.25,1,1,'2026-06-27 08:00:00')");
            statement.executeUpdate("INSERT INTO TypeInfo(Type,Power,TotalDia,BodyDia,OptDia,DINo) "
                    + "VALUES('PCA81','+22.0D','12.0','6.0','6.0','06975897610400')");
        }

        ProductContext product = repository.findLens("1", "2605283500");
        assertThat(product.type()).isEqualTo("PCA81");
        assertThat(product.diNo()).isEqualTo("06975897610400");
        assertThat(product.productionDate()).isEqualTo(LocalDate.of(2026, 6, 27));
        assertThat(product.expiryDate()).isEqualTo(LocalDate.of(2031, 6, 26));
        assertThat(product.weightPrimary()).isEqualByComparingTo("1.25");

        repository.saveLensResults(product, new BigDecimal("2.0"), new BigDecimal("3.0"),
                new BigDecimal("4.0"), true, true, true, 0);
        try (var connection = DriverManager.getConnection(url());
             var statement = connection.createStatement()) {
            var weights = statement.executeQuery("SELECT WeightBox,WeightSecondary,WeightTotal FROM ProductInfo_PackWeight");
            assertThat(weights.next()).isTrue();
            assertThat(weights.getDouble("WeightBox")).isEqualTo(2.0);
            assertThat(weights.getDouble("WeightSecondary")).isEqualTo(3.0);
            assertThat(weights.getDouble("WeightTotal")).isEqualTo(4.0);
            assertThat(weights.next()).isFalse();
            var vision = statement.executeQuery("SELECT COUNT(*),DefectCode FROM ProductionInfo_PackVision");
            assertThat(vision.next()).isTrue();
            assertThat(vision.getInt(1)).isEqualTo(1);
            assertThat(vision.getInt(2)).isEqualTo(0);
        }
    }

    @Test
    void 推入前NG入库时未收到的步骤留空且不产生重量记录() throws Exception {
        ProductionRepository repository = repository();
        ProductContext product = new ProductContext(ProductContext.Kind.LENS, "1", "2605283500", "PCA81", "+22.0D",
                "06975897610400", LocalDate.of(2026, 6, 27), LocalDate.of(2031, 6, 26), BigDecimal.ONE, 0);
        repository.saveVisionResult(product, null, false, null, 5);

        try (var connection = DriverManager.getConnection(url());
             var statement = connection.createStatement()) {
            var weights = statement.executeQuery("SELECT 1 FROM ProductInfo_PackWeight");
            assertThat(weights.next()).isFalse();
            var vision = statement.executeQuery(
                    "SELECT ProductVisionCheck,VisionCheckBeforePushIn,VisionCheckFinish,DefectCode"
                            + " FROM ProductionInfo_PackVision");
            assertThat(vision.next()).isTrue();
            assertThat(vision.getObject("ProductVisionCheck")).isNull();
            assertThat(vision.getObject("VisionCheckFinish")).isNull();
            assertThat(vision.getBoolean("VisionCheckBeforePushIn")).isFalse();
            assertThat(vision.getInt("DefectCode")).isEqualTo(5);
            assertThat(vision.next()).isFalse();
        }
    }

    @Test
    void 按植入器批号查询并保存包装结果() throws Exception {
        ProductionRepository repository = repository();
        try (var connection = DriverManager.getConnection(url());
             var statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO OrderInfoInjector(OrderNo,Type,PlanQty) VALUES('2408121','GT20 BO',100)");
            statement.executeUpdate("INSERT INTO TypeInfoInjector(Type,CutDia,DINo,RegisterNo) "
                    + "VALUES('GT20 BO','2.0','0697589761602','粤械注准20252160605')");
        }

        ProductContext product = repository.findInjector("2", "2408121");
        assertThat(product.kind()).isEqualTo(ProductContext.Kind.INJECTOR);
        assertThat(product.planQty()).isEqualTo(100);
        assertThat(product.variables()).containsEntry("lotNo", "2408121");
        assertThat(product.productionDate()).isEqualTo(LocalDate.of(2026, 6, 27));
        assertThat(product.expiryDate()).isEqualTo(LocalDate.of(2029, 6, 26));

        repository.saveInjectorResult(product, 98, 2);
        repository.saveInjectorResult(product, 98, 2);
        try (var connection = DriverManager.getConnection(url());
             var statement = connection.createStatement();
             var result = statement.executeQuery("SELECT PackQty,QualityNGQty FROM ProductInfo_InjectorPacking")) {
            assertThat(result.next()).isTrue();
            assertThat(result.getInt(1)).isEqualTo(98);
            assertThat(result.getInt(2)).isEqualTo(2);
            assertThat(result.next()).isFalse();
        }
    }

    private ProductionRepository repository() {
        ConfigService config = mock(ConfigService.class);
        when(config.get(ConfigKeys.PRODUCTION_JDBC_URL)).thenReturn(url());
        when(config.get(ConfigKeys.PRODUCTION_JDBC_USER)).thenReturn("");
        when(config.get(ConfigKeys.PRODUCTION_JDBC_PASSWORD)).thenReturn("");
        ProductionRepository repository = new ProductionRepository(config,
                Clock.fixed(Instant.parse("2026-06-27T00:00:00Z"), ZoneOffset.UTC));
        repository.initializeSchema();
        return repository;
    }

    private String url() {
        return "jdbc:sqlite:" + temp.resolve("production.db").toString().replace('\\', '/');
    }
}
