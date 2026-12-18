package com.hq.iol.service.packaging;

import com.hq.iol.config.ConfigKeys;
import com.hq.iol.config.ConfigService;
import com.hq.iol.device.laser.LaserDesign;
import com.hq.iol.device.laser.LaserEntity;
import com.hq.iol.device.laser.LaserProcessSettings;
import com.hq.iol.device.laser.LaserTransform;
import com.hq.iol.service.LaserOperations;
import com.hq.iol.service.LaserService;
import com.hq.iol.service.RemoteLaserService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RemoteLaserServiceTest {

    @Test
    void 旧默认激光地址自动升级为现场地址() {
        ConfigService config = mock(ConfigService.class);
        when(config.get(ConfigKeys.LASER_REMOTE_URL)).thenReturn("http://127.0.0.1:8023");

        new RemoteLaserService(config, previewProvider(mock(LaserOperations.class)));

        verify(config).saveAll(Map.of(ConfigKeys.LASER_REMOTE_URL, "http://192.168.100.120:8023"));
    }

    @Test
    void 上位机通过HTTP调用激光端打标红光和停止() throws Exception {
        ConfigService config = mock(ConfigService.class);
        when(config.get(ConfigKeys.LASER_SERVER_HOST)).thenReturn("127.0.0.1");
        when(config.getInt(ConfigKeys.LASER_SERVER_PORT)).thenReturn(0);
        LaserService laser = mock(LaserService.class);
        LaserRemoteServer server = new LaserRemoteServer(laser, config);
        server.start();
        try {
            when(config.get(ConfigKeys.LASER_REMOTE_URL)).thenReturn("http://127.0.0.1:" + server.actualPort());
            RemoteLaserService remote = new RemoteLaserService(config, previewProvider(mock(LaserOperations.class)));
            remote.markDesign("{\"name\":\"demo\",\"laserProcess\":{\"powerPercent\":30,"
                    + "\"markSpeedMmS\":900,\"matrixHatchLineMm\":0.05}}", Map.of("power", "+22.0D"), false);
            remote.redLightDesign("{\"name\":\"demo\"}", Map.of("power", "+22.0D"));
            remote.stopMarking();

            verify(laser).markDesign("{\"name\":\"demo\",\"laserProcess\":{\"matrixHatchLineMm\":0.05}}",
                    Map.of("power", "+22.0D"), false);
            verify(laser).redLightDesign("{\"name\":\"demo\"}", Map.of("power", "+22.0D"));
            verify(laser).stopMarking();
        } finally {
            server.stop();
        }
    }

    @Test
    void 上位机通过本机SDK生成预览且不调用远程打标(@TempDir Path sdk) throws Exception {
        Files.createFile(sdk.resolve("MarkEzd.dll"));
        Files.createFile(sdk.resolve("EZCAD.CFG"));
        ConfigService config = mock(ConfigService.class);
        when(config.get(ConfigKeys.LASER_SDK_DIRECTORY)).thenReturn(sdk.toString());
        when(config.get(ConfigKeys.LASER_REMOTE_URL)).thenReturn("http://127.0.0.1:1");
        LaserOperations operations = mock(LaserOperations.class);
        byte[] png = {1, 2, 3};
        when(operations.previewPng()).thenReturn(png);
        String design = """
                {"widthMm":30,"heightMm":20,"elements":[
                  {"id":"serial","type":"text","x":1,"y":1,"widthMm":20,"heightMm":4,
                   "fontSizeMm":3,"contentMode":"variable","variableKey":"serial"}
                ]}
                """;
        var remote = new RemoteLaserService(config, previewProvider(operations));
        try {
            assertArrayEquals(png, remote.previewDesignImage(design, Map.of("serial", "SDK123"),
                    new LaserTransform(0, 0, 0), LaserProcessSettings.DEFAULT));
            verify(operations).initializeForPreview(sdk);
            verify(operations).buildDesign(any(LaserDesign.class));
            verify(operations, never()).mark(any());
            verify(operations, never()).redLight();
        } finally {
            remote.close();
        }
    }

    @Test
    void 原生模板远程打标先加载文件再更新对象并检查读回(@TempDir Path sdk) throws Exception {
        Files.createFile(sdk.resolve("MarkEzd.dll"));
        Files.createFile(sdk.resolve("EZCAD.CFG"));
        String name = "R2-正面";
        ConfigService config = mock(ConfigService.class);
        when(config.get(ConfigKeys.LASER_SERVER_HOST)).thenReturn("127.0.0.1");
        when(config.get(ConfigKeys.LASER_SDK_DIRECTORY)).thenReturn(sdk.toString());
        when(config.getInt(ConfigKeys.LASER_MARK_TIMEOUT_MS)).thenReturn(4000);
        Path templates = Files.createDirectory(sdk.resolve("templates"));
        Files.write(templates.resolve("R2-PCA81-自定义版本-正面.ezd"), new byte[]{1});
        when(config.get(ConfigKeys.LASER_EZD_DIRECTORY)).thenReturn(templates.toString());
        LaserOperations operations = mock(LaserOperations.class);
        when(operations.loadEzd(any())).thenAnswer(call -> {
            Path file = call.getArgument(0);
            assertTrue(Files.size(file) > 0);
            return List.of(new LaserEntity("power", "+20.0D", 0));
        });
        List<LaserEntity> input = List.of(new LaserEntity("power", "+22.0D", 0));
        when(operations.readEzdEntities()).thenReturn(input);
        LaserService local = new LaserService(config, () -> operations);
        LaserRemoteServer server = new LaserRemoteServer(local, config);
        server.start();
        when(config.get(ConfigKeys.LASER_REMOTE_URL)).thenReturn("http://127.0.0.1:" + server.actualPort());
        RemoteLaserService remote = new RemoteLaserService(config, previewProvider(mock(LaserOperations.class)));
        try {
            remote.markEzd(name, Map.of("power", "+22.0D", "serialNo", "ignored"));

            var ordered = inOrder(operations);
            ordered.verify(operations).initialize(sdk, false);
            ordered.verify(operations).loadEzd(any());
            ordered.verify(operations).updateEzdText("power", "+22.0D");
            ordered.verify(operations).readEzdEntities();
            ordered.verify(operations).mark(Duration.ofSeconds(4));
            assertEquals(input, remote.verifyEzd(name, Map.of("power", "+22.0D")));
            verify(operations).mark(any());
            verify(operations, never()).buildDesign(any());

            when(operations.readEzdEntities()).thenReturn(List.of(new LaserEntity("power", "stale", 0)));
            assertThrows(IllegalStateException.class, () -> remote.markEzd(name, Map.of("power", "+22.0D")));
            verify(operations).mark(any());
        } finally {
            remote.close();
            server.stop();
            local.close();
        }
    }

    private static ObjectProvider<LaserOperations> previewProvider(LaserOperations operations) {
        return new StaticListableBeanFactory(Map.of("operations", operations)).getBeanProvider(LaserOperations.class);
    }
}
