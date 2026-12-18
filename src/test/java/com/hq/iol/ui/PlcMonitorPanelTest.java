package com.hq.iol.ui;

import com.hq.iol.FxTestToolkit;
import com.hq.iol.service.PlcService;
import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PlcMonitorPanelTest {

    @BeforeAll
    static void startFx() throws Exception {
        FxTestToolkit.start();
    }

    @Test
    void 读取全部点位并解释配方命令状态和重量() throws Exception {
        PlcService plc = mock(PlcService.class);
        int[] commands = new int[20];
        commands[0] = 2;
        commands[1] = 2;
        commands[5] = 1;
        commands[7] = 100;
        int[] results = new int[20];
        results[0] = 1;
        results[2] = 1;
        results[3] = 2;
        results[5] = 2;
        results[6] = 1234;
        results[7] = 32767;
        results[8] = 2;
        results[9] = 1;
        results[10] = 3;
        results[12] = 0xD70A;
        results[13] = 0xC023;
        results[14] = 0x70A4;
        results[15] = 0x4145;
        results[16] = 0;
        results[17] = 0x43FA;
        when(plc.readHoldingRegisters(100, 20)).thenReturn(commands);
        when(plc.readHoldingRegisters(200, 20)).thenReturn(results);

        var points = PlcMonitorPanel.readAll(plc);

        assertThat(points).hasSize(40);
        assertThat(points.get(0).addressText()).isEqualTo("MW100");
        assertThat(points.get(0).meaningText()).contains("PCA81");
        assertThat(points.get(1).meaningText()).contains("读取重量");
        assertThat(points.get(5).meaningText()).contains("打印");
        assertThat(points.get(7).meaningText()).contains("全部合格");
        assertThat(points.get(20).addressText()).isEqualTo("MW200");
        assertThat(points.get(22).meaningText()).contains("电子秤 1", "清零成功");
        assertThat(points.get(23).meaningText()).contains("电子秤 2", "读取成功");
        assertThat(points.get(25).meaningText()).contains("MES 写入结果", "失败");
        assertThat(points.subList(26, 28)).allSatisfy(point ->
                assertThat(point.meaningText()).isEqualTo("保留点位"));
        assertThat(points.get(28).meaningText()).contains("侧面打标完成");
        assertThat(points.get(29).meaningText()).contains("标签打印完成");
        assertThat(points.get(30).meaningText()).contains("刷新失败");
        assertThat(points.get(32).meaningText()).contains("电子秤 1", "-2.56 g");
        assertThat(points.get(33).meaningText()).contains("电子秤 1", "高字");
        assertThat(points.get(34).meaningText()).contains("电子秤 2", "12.34 g");
        assertThat(points.get(36).meaningText()).contains("电子秤 3", "500.00 g");
        assertThat(points.get(39).addressText()).isEqualTo("MW219");
    }

    @Test
    void 写值仅接受无符号十六位寄存器值() {
        assertThat(PlcMonitorPanel.registerValue(" 0 ")).isZero();
        assertThat(PlcMonitorPanel.registerValue("65535")).isEqualTo(65535);
        assertThatThrownBy(() -> PlcMonitorPanel.registerValue(""))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PlcMonitorPanel.registerValue("1.5"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PlcMonitorPanel.registerValue("-1"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PlcMonitorPanel.registerValue("65536"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 通过地址和十进制数值按钮写入寄存器() throws Exception {
        PlcService plc = mock(PlcService.class);
        CountDownLatch written = new CountDownLatch(1);
        doAnswer(invocation -> {
            written.countDown();
            return null;
        }).when(plc).writeSingleRegister(108, 30892);

        Platform.runLater(() -> {
            PlcMonitorPanel panel = new PlcMonitorPanel(plc, new UiLogService());
            VBox content = (VBox) ((ScrollPane) panel.build()).getContent();
            HBox actions = (HBox) content.getChildren().get(3);
            ((TextField) actions.getChildren().get(1)).setText("108");
            ((TextField) actions.getChildren().get(3)).setText("30892");
            ((Button) actions.getChildren().get(4)).fire();
        });

        assertThat(written.await(10, TimeUnit.SECONDS)).isTrue();
        verify(plc).writeSingleRegister(108, 30892);
    }

    @Test
    void 编辑监控点后回车调用PLC写寄存器并更新显示() throws Exception {
        PlcService plc = mock(PlcService.class);
        CountDownLatch written = new CountDownLatch(1);
        doAnswer(invocation -> {
            written.countDown();
            return null;
        }).when(plc).writeSingleRegister(104, 2);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch updated = new CountDownLatch(1);
        var point = new PlcMonitorPanel.MonitorPoint(104, 0, "激光打标命令：无");

        Platform.runLater(() -> {
            try {
                PlcMonitorPanel panel = new PlcMonitorPanel(plc, new UiLogService());
                panel.build();
                point.rawValueProperty().addListener((obs, oldValue, newValue) -> {
                    if ("2".equals(newValue)) {
                        updated.countDown();
                    }
                });
                panel.writeValue(point, " 2 ");
            } catch (Throwable e) {
                failure.set(e);
            }
        });
        assertThat(written.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(updated.await(10, TimeUnit.SECONDS)).isTrue();
        CountDownLatch displayed = new CountDownLatch(1);
        Platform.runLater(displayed::countDown);
        assertThat(displayed.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(failure.get()).isNull();
        verify(plc).writeSingleRegister(104, 2);
        assertThat(point.rawValueText()).isEqualTo("2");
        assertThat(point.meaningText()).contains("侧面打标");
    }

}
