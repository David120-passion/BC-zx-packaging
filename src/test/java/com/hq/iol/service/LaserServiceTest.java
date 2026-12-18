package com.hq.iol.service;

import com.hq.iol.config.ConfigKeys;
import com.hq.iol.config.ConfigService;
import com.hq.iol.config.DbInitializer;
import com.hq.iol.device.laser.LaserDesign;
import com.hq.iol.device.laser.EzdDynamicParameters.CodeExpression;
import com.hq.iol.device.laser.LaserEntity;
import com.hq.iol.device.laser.LaserProcessSettings;
import com.hq.iol.device.laser.LaserTransform;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LaserServiceTest {

    private static final String DESIGN = "{\"widthMm\":100,\"heightMm\":80,\"pen\":0,\"elements\":["
            + "{\"id\":\"text_1\",\"type\":\"text\",\"x\":5,\"y\":5,\"widthMm\":50,"
            + "\"heightMm\":8,\"contentMode\":\"variable\",\"variableKey\":\"code\","
            + "\"content\":\"\",\"fontSizeMm\":3,\"rotation\":0}]}";

    @TempDir
    Path dir;

    private SingleConnectionDataSource dataSource;
    private ConfigService config;
    private FakeLaserOperations device;
    private LaserService service;

    @BeforeEach
    void setUp() throws Exception {
        dataSource = new SingleConnectionDataSource("jdbc:sqlite:" + dir.resolve("laser.db"), true);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        config = new ConfigService(jdbc, new DbInitializer(jdbc));
        Path sdk = Files.createDirectories(dir.resolve("sdk"));
        Files.write(sdk.resolve("MarkEzd.dll"), new byte[0]);
        Files.write(sdk.resolve("EZCAD.CFG"), new byte[0]);
        config.saveAll(Map.of(ConfigKeys.LASER_SDK_DIRECTORY, sdk.toString()));
        device = new FakeLaserOperations();
        service = new LaserService(config, () -> device);
    }

    @AfterEach
    void close() {
        service.close();
        dataSource.close();
    }

    @Test
    void 对象预览不需要连接设备() {
        AtomicInteger creations = new AtomicInteger();
        LaserService local = new LaserService(config, () -> {
            creations.incrementAndGet();
            return device;
        });
        try {
            assertThat(local.previewDesign(DESIGN, Map.of("code", "ABC123"))).contains("ABC123");
            assertThat(creations).hasValue(0);
        } finally {
            local.close();
        }
    }

    @Test
    void EZD使用本件产品的填充GS1且填充失败时不打标() throws Exception {
        String template = "R9-新模板-侧面";
        Path folder = Files.createDirectories(dir.resolve("unconfigured-ezd"));
        Files.write(folder.resolve(template + ".ezd"), new byte[]{1});
        config.saveAll(Map.of(ConfigKeys.LASER_EZD_DIRECTORY, folder.toString()));
        var variables = Map.of("diNo", "06912345678901", "serialNo", "2607301629",
                "productionDate", "2026-01-01", "expiryDate", "2031-01-01");
        String matrixContent = (char) 29 + "01069123456789011126010117310101212607301629";
        var entities = List.of(new LaserEntity("gs1_21__90", matrixContent, 0));
        var operations = mock(LaserOperations.class);
        when(operations.loadEzd(any())).thenReturn(entities);
        when(operations.readEzdEntities()).thenReturn(entities);
        var local = new LaserService(config, () -> operations);
        try {
            assertThatThrownBy(() -> local.markEzd(template, Map.of("serialNo", "1")))
                    .hasMessageContaining("diNo");
            verify(operations, never()).mark(any());
            local.verifyEzd(template, variables);
            var order = inOrder(operations);
            order.verify(operations).updateEzdText("gs1_21__90", matrixContent);
            order.verify(operations).readEzdEntities();
            order.verify(operations).replaceEzdGs1("gs1_21__90", matrixContent, 90d);
            verify(operations, never()).mark(any());

            doThrow(new IllegalStateException("无法填充"))
                    .when(operations).replaceEzdGs1(eq("gs1_21__90"), eq(matrixContent), eq(90d));
            assertThatThrownBy(() -> local.markEzd(template, variables)).hasMessageContaining("无法填充");
            verify(operations, never()).mark(any());
        } finally {
            local.close();
        }
    }

    @Test
    void 按完整模板名保存表达式并按PLC配方别名填充同一对象() throws Exception {
        String template = "R1-测试-正面";
        Path folder = Files.createDirectories(dir.resolve("expression-ezd"));
        Path file = Files.write(folder.resolve(template + ".ezd"), new byte[]{1});
        Files.write(folder.resolve("R1-测试-侧面.ezd"), new byte[]{2});
        config.saveAll(Map.of(ConfigKeys.LASER_EZD_DIRECTORY, folder.toString()));
        var object = new LaserEntity("udiCode", "original", 0);
        var rule = new CodeExpression("(01)06975897616020(10)LOT-{{lotNo}}(11){{productionDate}}", 180);
        String expected = "\u001d010697589761602010LOT-99120101\u001d11261208";
        var operations = mock(LaserOperations.class);
        when(operations.loadEzd(file)).thenReturn(List.of(object));
        when(operations.readEzdEntities()).thenReturn(List.of(new LaserEntity(object.name(), expected, 0)));
        var local = new LaserService(config, () -> operations);
        try {
            Files.writeString(file.resolveSibling(file.getFileName() + ".gs1.json"),
                    "{\"udiCode\":{\"expression\":\"(01)06975897616020(10)OLD-{{lotNo}}\",\"rotation\":90}}");
            assertThat(local.ezdExpressions("R1-正面").get("udiCode").expression()).contains("OLD-");
            local.saveEzdExpression(template, object, rule);
            assertThatThrownBy(() -> local.saveEzdExpression(template, new LaserEntity("serialNo", "original", 1), rule))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("udiCode");
            assertThat(local.ezdExpressions("R1-正面")).containsEntry("udiCode", rule);
            assertThat(local.ezdExpressions("R1-侧面")).isEmpty();
            local.verifyEzd("R1-正面", Map.of("lotNo", "99120101", "productionDate", "2026-12-08"));
            verify(operations).replaceEzdGs1("udiCode", expected, 180d);
            assertThatThrownBy(() -> local.markEzd("R1-正面", Map.of("productionDate", "2026-12-08")))
                    .hasMessageContaining("lotNo");
            verify(operations, never()).mark(any());
            local.saveEzdExpression(template, object, null);
            assertThat(local.ezdExpressions("R1-正面")).isEmpty();
            assertThat(Files.readAllBytes(file)).containsExactly(1);
        } finally {
            local.close();
        }
    }

    @Test
    void 未配置模板仅更新匹配对象且读回缺失或写入失败时不打标() throws Exception {
        String template = "R42-独立模板-正面";
        Path folder = Files.createDirectories(dir.resolve("independent-ezd"));
        Path file = Files.write(folder.resolve(template + ".ezd"), new byte[]{1});
        config.saveAll(Map.of(ConfigKeys.LASER_EZD_DIRECTORY, folder.toString()));
        var original = List.of(new LaserEntity("serialNo", "old", 0),
                new LaserEntity("serialNo_1", "old", 1), new LaserEntity("SerialNo", "static", 2));
        var updated = List.of(new LaserEntity("serialNo", "new", 0),
                new LaserEntity("serialNo_1", "new", 1), original.get(2));
        var operations = mock(LaserOperations.class);
        when(operations.loadEzd(file)).thenReturn(original);
        when(operations.readEzdEntities()).thenReturn(updated);
        var local = new LaserService(config, () -> operations);
        try {
            assertThat(local.inspectEzd(template)).isEqualTo(original);
            var values = Map.of("serialNo", "new");
            assertThat(local.verifyEzd(template, values)).isEqualTo(updated);
            verify(operations).updateEzdText("serialNo", "new");
            verify(operations).updateEzdText("serialNo_1", "new");
            verify(operations, never()).updateEzdText(eq("SerialNo"), any());

            when(operations.readEzdEntities()).thenReturn(List.of(updated.getFirst()));
            assertThatThrownBy(() -> local.markEzd(template, values)).hasMessageContaining("serialNo_1");
            when(operations.readEzdEntities()).thenReturn(original);
            assertThatThrownBy(() -> local.markEzd(template, values)).hasMessageContaining("读回不一致");
            doThrow(new IllegalStateException("SDK 写入失败"))
                    .when(operations).updateEzdText("serialNo_1", "new");
            assertThatThrownBy(() -> local.markEzd(template, values)).hasMessageContaining("SDK 写入失败");
            verify(operations, never()).mark(any());
            assertThat(Files.readAllBytes(file)).containsExactly(1);
        } finally {
            local.close();
        }
    }

    @Test
    void 激光客户端从所选文件夹读取同名EZD() throws Exception {
        String template = "R2-PCA81-正面";
        Path folder = Files.createDirectories(dir.resolve("ezd-folder"));
        Path expected = folder.resolve(template + ".ezd");
        Files.write(expected, new byte[]{1});
        config.saveAll(Map.of(ConfigKeys.LASER_EZD_DIRECTORY, folder.toString()));
        var operations = mock(LaserOperations.class);
        when(operations.loadEzd(any())).thenReturn(List.of(new LaserEntity("power", "+20.0D", 0)));
        var local = new LaserService(config, () -> operations);
        try {
            local.inspectEzd(template);
            verify(operations).loadEzd(expected.toAbsolutePath());
        } finally {
            local.close();
        }
    }

    @Test
    void 激光客户端按配方和打标面匹配文件并保留完整名称() throws Exception {
        Path folder = Files.createDirectories(dir.resolve("prefixed-ezd-folder"));
        Path expected = folder.resolve("R2-PCA81-新版本-正面.ezd");
        Files.write(expected, new byte[]{1});
        config.saveAll(Map.of(ConfigKeys.LASER_EZD_DIRECTORY, folder.toString()));
        var operations = mock(LaserOperations.class);
        when(operations.loadEzd(any())).thenReturn(List.of(new LaserEntity("power", "+20.0D", 0)));
        var local = new LaserService(config, () -> operations);
        try {
            assertThat(local.listEzdTemplates(folder)).containsExactly("R2-PCA81-新版本-正面");
            local.inspectEzd("R2-正面");
            verify(operations).loadEzd(expected.toAbsolutePath());
        } finally {
            local.close();
        }
    }

    @Test
    void 设置EZD文件夹后缺失模板不会回退内置文件() throws Exception {
        String template = "R1-正面";
        Path folder = Files.createDirectories(dir.resolve("empty-ezd-folder"));
        config.saveAll(Map.of(ConfigKeys.LASER_EZD_DIRECTORY, folder.toString()));

        assertThatThrownBy(() -> service.inspectEzd(template))
                .hasMessageContaining("未找到 EZD 模板: R1-正面");
        assertThat(device.initializeCount).isZero();
    }

    @Test
    void EZD文件夹扫描仅返回文件且按名称排序() throws Exception {
        Path folder = Files.createDirectories(dir.resolve("scan-ezd"));
        Path second = Files.write(folder.resolve("b.ezd"), new byte[]{1});
        Path first = Files.write(folder.resolve("a.EZD"), new byte[]{1});
        Files.writeString(folder.resolve("notes.txt"), "ignored");
        Files.createDirectory(folder.resolve("c.ezd"));

        assertThat(service.listEzdFiles(folder)).containsExactly(first, second);
    }

    @Test
    void EZD模板列表只显示合法配方文件且保留客户命名() throws Exception {
        Path folder = Files.createDirectories(dir.resolve("template-list-ezd"));
        for (String name : List.of("R1-植入器-正面.ezd", "R12-PCA81-新版-侧面.EZD",
                "16-旧模板.ezd", "17-R1-旧模板-侧面.ezd", "R2-正面.ezd", "r1-植入器-侧面.ezd",
                "R01-植入器-侧面.ezd", "R0-植入器-侧面.ezd", "R2- -侧面.ezd", "R2-PCA81-侧面-备份.ezd")) {
            Files.write(folder.resolve(name), new byte[]{1});
        }
        Files.createDirectory(folder.resolve("R2-PCA81-正面.ezd"));

        assertThat(service.listEzdTemplates(folder)).containsExactly("R1-植入器-正面", "R12-PCA81-新版-侧面");
    }

    @Test
    void 同配方同面冲突或缺失时不加载也不打标() throws Exception {
        Path folder = Files.createDirectories(dir.resolve("recipe-conflicts"));
        Files.write(folder.resolve("R2-PCA81-正面.ezd"), new byte[]{1});
        Files.write(folder.resolve("R2-PCA81-新版-正面.ezd"), new byte[]{1});
        Files.write(folder.resolve("16-旧模板.ezd"), new byte[]{1});
        config.saveAll(Map.of(ConfigKeys.LASER_EZD_DIRECTORY, folder.toString()));
        var operations = mock(LaserOperations.class);
        var local = new LaserService(config, () -> operations);
        try {
            assertThatThrownBy(() -> local.markEzd("R2-正面", Map.of()))
                    .hasMessageContaining("R2-正面")
                    .hasMessageContaining("R2-PCA81-正面.ezd")
                    .hasMessageContaining("R2-PCA81-新版-正面.ezd");
            assertThatThrownBy(() -> local.markEzd("R2-侧面", Map.of()))
                    .hasMessageContaining("未找到 EZD 模板: R2-侧面");
            assertThatThrownBy(() -> local.inspectEzd("旧模板"))
                    .hasMessageContaining("EZD 模板名称须符合");
            verify(operations, never()).loadEzd(any());
            verify(operations, never()).mark(any());
        } finally {
            local.close();
        }
    }

    @Test
    void 位图预览使用临时参数且不触发激光() throws Exception {
        var transform = new LaserTransform(7, -3, 0, 1.1, 0.9);
        var process = new LaserProcessSettings(0.05);
        byte[] png = service.previewDesignImage(DESIGN, Map.of("code", "PREVIEW"), transform, process);

        assertThat(png).containsExactly(1, 2, 3);
        assertThat(device.testMode).isTrue();
        assertThat(device.previewCount).isEqualTo(1);
        assertThat(device.markCount).isZero();
        assertThat(device.redLightCount).isZero();
        assertThat(service.isMarking()).isFalse();
        var built = device.designs.getFirst();
        assertThat(built.process()).isEqualTo(process);
        assertThat(built.objects().getFirst().text()).isEqualTo("PREVIEW");
        assertThat(built.objects().getFirst().width()).isCloseTo(55, org.assertj.core.data.Offset.offset(0.0001));
        assertThat(built.objects().getFirst().height()).isCloseTo(7.2, org.assertj.core.data.Offset.offset(0.0001));

        service.markDesign(DESIGN, Map.of("code", "MARK"), true);
        assertThat(device.initializeCount).isEqualTo(1);
        assertThat(device.designs.getLast().objects().getFirst().width()).isEqualTo(50);
        assertThat(device.designs.getLast().process()).isEqualTo(LaserProcessSettings.DEFAULT);
    }

    @Test
    void 每次打标根据变量重新构建对象() throws Exception {
        service.markDesign(DESIGN, Map.of("code", "ABC"), true);
        service.markDesign(DESIGN, Map.of("code", "XYZ"), true);
        assertThat(device.buildCount).isEqualTo(2);
        assertThat(device.designs.get(0).objects().get(0).text()).isEqualTo("ABC");
        assertThat(device.designs.get(1).objects().get(0).text()).isEqualTo("XYZ");
        assertThat(device.markCount).isEqualTo(2);
        assertThat(device.markTimeout).isEqualTo(Duration.ofMillis(120000));
    }

    @Test
    void 切换模式会重新初始化并重建设计() throws Exception {
        service.markDesign(DESIGN, Map.of("code", "ABC"), true);
        service.markDesign(DESIGN, Map.of("code", "ABC"), false);
        assertThat(device.initializeCount).isEqualTo(2);
        assertThat(device.buildCount).isEqualTo(2);
        assertThat(device.testMode).isFalse();
    }

    @Test
    void 对象创建失败时不会开始打标() {
        device.failBuild = true;
        assertThatThrownBy(() -> service.markDesign(DESIGN, Map.of("code", "FAIL"), true))
                .hasMessageContaining("对象创建失败");
        assertThat(device.markCount).isZero();
        assertThat(service.isMarking()).isFalse();
        assertThat(service.isLoaded()).isFalse();
    }

    @Test
    void 打标等待期间可以请求停止() throws Exception {
        device.markEntered = new CountDownLatch(1);
        device.markRelease = new CountDownLatch(1);
        Thread worker = new Thread(() -> {
            try {
                service.markDesign(DESIGN, Map.of("code", "STOP"), true);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        worker.start();
        assertThat(device.markEntered.await(2, TimeUnit.SECONDS)).isTrue();
        service.stopMarking();
        assertThat(device.stopCount).isEqualTo(1);
        device.markRelease.countDown();
        worker.join(2000);
        assertThat(worker.isAlive()).isFalse();
        assertThat(service.isMarking()).isFalse();
    }

    @Test
    void 红光指示重建对象且可以停止() throws Exception {
        device.redLightEntered = new CountDownLatch(1);
        device.redLightRelease = new CountDownLatch(1);
        Thread worker = new Thread(() -> {
            try {
                service.redLightDesign(DESIGN, Map.of("code", "RED"));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        worker.start();
        assertThat(device.redLightEntered.await(2, TimeUnit.SECONDS)).isTrue();
        service.stopMarking();
        device.redLightRelease.countDown();
        worker.join(2000);
        assertThat(worker.isAlive()).isFalse();
        assertThat(device.redLightCount).isEqualTo(1);
        assertThat(device.markCount).isZero();
        assertThat(device.stopCount).isEqualTo(1);
        assertThat(device.testMode).isFalse();
        assertThat(device.designs.get(0).objects().get(0).text()).isEqualTo("RED");
        assertThat(service.isMarking()).isFalse();
    }

    @Test
    void 非法设计在创建原生桥接之前拒绝() {
        AtomicInteger creations = new AtomicInteger();
        LaserService local = new LaserService(config, () -> {
            creations.incrementAndGet();
            return device;
        });
        try {
            assertThatThrownBy(() -> local.markDesign("{\"widthMm\":100,\"heightMm\":80,\"elements\":[]}",
                    Map.of(), true)).hasMessageContaining("至少");
            assertThat(creations).hasValue(0);
        } finally {
            local.close();
        }
    }

    private static final class FakeLaserOperations implements LaserOperations {
        private boolean testMode;
        private int initializeCount;
        private int buildCount;
        private int markCount;
        private int previewCount;
        private int redLightCount;
        private int stopCount;
        private boolean failBuild;
        private Duration markTimeout;
        private CountDownLatch markEntered;
        private CountDownLatch markRelease;
        private CountDownLatch redLightEntered;
        private CountDownLatch redLightRelease;
        private final List<LaserDesign> designs = new ArrayList<>();

        @Override
        public void initialize(Path sdkDirectory, boolean testMode) {
            this.testMode = testMode;
            initializeCount++;
        }

        @Override
        public void buildDesign(LaserDesign design) {
            if (failBuild) {
                throw new IllegalStateException("对象创建失败");
            }
            designs.add(design);
            buildCount++;
        }

        @Override
        public byte[] previewPng() {
            previewCount++;
            return new byte[]{1, 2, 3};
        }

        @Override
        public void mark(Duration timeout) throws Exception {
            markCount++;
            markTimeout = timeout;
            if (markEntered != null) {
                markEntered.countDown();
                assertThat(markRelease.await(2, TimeUnit.SECONDS)).isTrue();
            }
        }

        @Override
        public void redLight() throws Exception {
            redLightCount++;
            if (redLightEntered != null) {
                redLightEntered.countDown();
                assertThat(redLightRelease.await(2, TimeUnit.SECONDS)).isTrue();
            }
        }

        @Override
        public void stopMarking() {
            stopCount++;
        }

        @Override
        public void close() {
        }
    }
}
