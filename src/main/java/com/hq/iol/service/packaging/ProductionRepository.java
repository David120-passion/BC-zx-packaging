package com.hq.iol.service.packaging;

import com.hq.iol.config.ConfigKeys;
import com.hq.iol.config.ConfigService;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;

@Repository
public class ProductionRepository {

    private final ConfigService config;
    private final Clock clock;

    @Autowired
    public ProductionRepository(ConfigService config) {
        this(config, Clock.systemDefaultZone());
    }

    ProductionRepository(ConfigService config, Clock clock) {
        this.config = config;
        this.clock = clock;
    }

    @PostConstruct
    public void initializeSchema() {
        String url = config.get(ConfigKeys.PRODUCTION_JDBC_URL);
        if (url == null || !url.startsWith("jdbc:sqlite:")) {
            return;
        }
        try (SingleConnectionDataSource dataSource = dataSource()) {
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            jdbc.execute("CREATE TABLE IF NOT EXISTS ProductInfo_LaserMark ("
                    + "ID INTEGER PRIMARY KEY AUTOINCREMENT,Type VARCHAR(8),ProductSN VARCHAR(10),Power VARCHAR(6),"
                    + "SterileDate DATE,Weight REAL,QRcodecheck BOOLEAN,IOLinPosition BOOLEAN,FinishTime TIMESTAMP)");
            jdbc.execute("CREATE TABLE IF NOT EXISTS TypeInfo ("
                    + "ID INTEGER PRIMARY KEY AUTOINCREMENT,Type VARCHAR(8),Power VARCHAR(6),TotalDia VARCHAR(8),"
                    + "BodyDia VARCHAR(8),OptDia VARCHAR(8),DINo VARCHAR(14))");
            jdbc.execute("CREATE TABLE IF NOT EXISTS OrderInfoInjector ("
                    + "ID INTEGER PRIMARY KEY AUTOINCREMENT,OrderNo VARCHAR(8),Type VARCHAR(8),PlanQty INTEGER)");
            jdbc.execute("CREATE TABLE IF NOT EXISTS TypeInfoInjector ("
                    + "ID INTEGER PRIMARY KEY AUTOINCREMENT,Type VARCHAR(8),CutDia VARCHAR(8),DINo VARCHAR(14),"
                    + "RegisterNo VARCHAR(20))");
            jdbc.execute("CREATE TABLE IF NOT EXISTS ProductInfo_PackWeight ("
                    + "ID INTEGER PRIMARY KEY AUTOINCREMENT,ProductSN VARCHAR(10),Type VARCHAR(8),Power VARCHAR(6),"
                    + "WeightPrimary REAL,WeightBox REAL,WeightSecondary REAL,WeightTotal REAL)");
            jdbc.execute("CREATE TABLE IF NOT EXISTS ProductionInfo_PackVision ("
                    + "ID INTEGER PRIMARY KEY AUTOINCREMENT,ProductSN VARCHAR(10),Type VARCHAR(8),Power VARCHAR(6),"
                    + "ProductVisionCheck BOOLEAN,VisionCheckBeforePushIn BOOLEAN,VisionCheckFinish BOOLEAN,"
                    + "DefectCode INTEGER,RecordTime TIMESTAMP)");
            jdbc.execute("CREATE TABLE IF NOT EXISTS ProductInfo_InjectorPacking ("
                    + "ID INTEGER PRIMARY KEY AUTOINCREMENT,ProductSN VARCHAR(10),Type VARCHAR(8),ProductionDate DATE,"
                    + "PackingDate DATE,PackQty INTEGER,QualityNGQty INTEGER)");
        }
    }

    public ProductContext findLens(String cameraId, String serialNo) {
        try (SingleConnectionDataSource dataSource = dataSource()) {
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            List<LensRow> rows = jdbc.query("SELECT Type,Power,SterileDate,Weight,QRcodecheck,IOLinPosition "
                            + "FROM ProductInfo_LaserMark WHERE ProductSN=? ORDER BY FinishTime DESC,ID DESC LIMIT 1",
                    (rs, rowNum) -> new LensRow(rs.getString("Type"), rs.getString("Power"),
                            LocalDate.parse(rs.getString("SterileDate").substring(0, 10)),
                            rs.getBigDecimal("Weight"), rs.getBoolean("QRcodecheck"),
                            rs.getBoolean("IOLinPosition")), serialNo);
            if (rows.isEmpty()) {
                return null;
            }
            LensRow product = rows.get(0);
            List<String> diNos = jdbc.query("SELECT DINo FROM TypeInfo WHERE Type=? AND Power=? ORDER BY ID DESC LIMIT 1",
                    (rs, rowNum) -> rs.getString(1), product.type, product.power);
            if (diNos.isEmpty()) {
                throw new IllegalStateException("TypeInfo 未找到型号和度数对应的 UDI-DI: "
                        + product.type + " / " + product.power);
            }
            return new ProductContext(ProductContext.Kind.LENS, cameraId, serialNo, product.type, product.power,
                    diNos.get(0), product.sterileDate, product.sterileDate.plusYears(5).minusDays(1),
                    product.weight, 0, product.qrCodeCheck, product.iolInPosition);
        }
    }

    public ProductContext findInjector(String cameraId, String orderNo) {
        try (SingleConnectionDataSource dataSource = dataSource()) {
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            List<InjectorRow> rows = jdbc.query("SELECT Type,PlanQty FROM OrderInfoInjector "
                    + "WHERE OrderNo=? ORDER BY ID DESC LIMIT 1", (rs, rowNum) ->
                    new InjectorRow(rs.getString("Type"), rs.getInt("PlanQty")), orderNo);
            if (rows.isEmpty()) {
                return null;
            }
            InjectorRow order = rows.get(0);
            List<String> diNos = jdbc.query("SELECT DINo FROM TypeInfoInjector WHERE Type=? ORDER BY ID DESC LIMIT 1",
                    (rs, rowNum) -> rs.getString(1), order.type);
            if (diNos.isEmpty()) {
                throw new IllegalStateException("TypeInfoInjector 未找到型号对应的 UDI-DI: " + order.type);
            }
            LocalDate productionDate = LocalDate.now(clock);
            return new ProductContext(ProductContext.Kind.INJECTOR, cameraId, orderNo, order.type, "",
                    diNos.get(0), productionDate, productionDate.plusYears(3).minusDays(1), null, order.planQty);
        }
    }

    public void saveLensResults(ProductContext product, BigDecimal box, BigDecimal secondary, BigDecimal total,
                                Boolean productVision, Boolean beforePushIn, Boolean finishVision, int defectCode) {
        try (SingleConnectionDataSource dataSource = dataSource()) {
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            new TransactionTemplate(new DataSourceTransactionManager(dataSource)).executeWithoutResult(status -> {
                jdbc.update("INSERT INTO ProductInfo_PackWeight(ProductSN,Type,Power,WeightPrimary,WeightBox,"
                                + "WeightSecondary,WeightTotal) VALUES(?,?,?,?,?,?,?)",
                        product.serialNo(), product.type(), product.power(), product.weightPrimary(), box, secondary, total);
                jdbc.update("INSERT INTO ProductionInfo_PackVision(ProductSN,Type,Power,ProductVisionCheck,"
                                + "VisionCheckBeforePushIn,VisionCheckFinish,DefectCode,RecordTime) VALUES(?,?,?,?,?,?,?,?)",
                        product.serialNo(), product.type(), product.power(), productVision, beforePushIn,
                        finishVision, defectCode, java.sql.Timestamp.from(clock.instant()));
            });
        }
    }

    public void saveVisionResult(ProductContext product, Boolean productVision, Boolean beforePushIn,
                                 Boolean finishVision, int defectCode) {
        try (SingleConnectionDataSource dataSource = dataSource()) {
            new JdbcTemplate(dataSource).update("INSERT INTO ProductionInfo_PackVision(ProductSN,Type,Power,"
                            + "ProductVisionCheck,VisionCheckBeforePushIn,VisionCheckFinish,DefectCode,RecordTime) "
                            + "VALUES(?,?,?,?,?,?,?,?)",
                    product.serialNo(), product.type(), product.power(), productVision, beforePushIn,
                    finishVision, defectCode, java.sql.Timestamp.from(clock.instant()));
        }
    }

    public void saveInjectorResult(ProductContext product, int packQty, int qualityNgQty) {
        LocalDate packingDate = LocalDate.now(clock);
        try (SingleConnectionDataSource dataSource = dataSource()) {
            new JdbcTemplate(dataSource).update("INSERT INTO ProductInfo_InjectorPacking(ProductSN,Type,ProductionDate,"
                            + "PackingDate,PackQty,QualityNGQty) SELECT ?,?,?,?,?,? WHERE NOT EXISTS ("
                            + "SELECT 1 FROM ProductInfo_InjectorPacking WHERE ProductSN=? AND Type=? "
                            + "AND ProductionDate=? AND PackingDate=? AND PackQty=? AND QualityNGQty=?)",
                    product.serialNo(), product.type(), product.productionDate(), packingDate, packQty, qualityNgQty,
                    product.serialNo(), product.type(), product.productionDate(), packingDate, packQty, qualityNgQty);
        }
    }

    private SingleConnectionDataSource dataSource() {
        SingleConnectionDataSource dataSource = new SingleConnectionDataSource(
                config.get(ConfigKeys.PRODUCTION_JDBC_URL), true);
        dataSource.setUsername(config.get(ConfigKeys.PRODUCTION_JDBC_USER));
        dataSource.setPassword(config.get(ConfigKeys.PRODUCTION_JDBC_PASSWORD));
        return dataSource;
    }

    private record LensRow(String type, String power, LocalDate sterileDate, BigDecimal weight,
                           boolean qrCodeCheck, boolean iolInPosition) { }
    private record InjectorRow(String type, int planQty) { }
}
