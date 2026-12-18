package com.hq.iol.ui;

import com.hq.iol.FxTestToolkit;
import com.hq.iol.config.ConfigService;
import com.hq.iol.device.laser.EzdDynamicParameters;
import com.hq.iol.label.TemplateVariable;
import com.hq.iol.service.PrinterStatusService;
import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.control.TableView;
import javafx.scene.control.ToggleButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MainViewTest {

    @BeforeAll
    static void startFx() throws Exception {
        FxTestToolkit.start();
    }

    @Test
    void 上位机隐藏激光模板和EZD菜单并开放打印模板编辑() throws Exception {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            String previousMode = System.getProperty("app.mode");
            try {
                System.clearProperty("app.mode");
                WorkflowPanel workflow = mock(WorkflowPanel.class);
                when(workflow.build()).thenReturn(new VBox());
                VisionExceptionPanel visionExceptions = mock(VisionExceptionPanel.class);
                when(visionExceptions.build()).thenReturn(new VBox());
                PlcMonitorPanel plcMonitor = mock(PlcMonitorPanel.class);
                when(plcMonitor.build()).thenReturn(new VBox());
                ScalePanel scale = mock(ScalePanel.class);
                when(scale.build()).thenReturn(new VBox());
                ConfigPanel config = mock(ConfigPanel.class);
                when(config.build()).thenReturn(new VBox());
                DesignerPanel designer = mock(DesignerPanel.class);
                when(designer.build()).thenReturn(new VBox());
                VariablePanel variables = mock(VariablePanel.class);
                when(variables.build()).thenReturn(new VBox());
                EzdLaserPanel ezd = mock(EzdLaserPanel.class);

                Parent root = new MainView(workflow, visionExceptions, plcMonitor, scale, config, designer, variables, ezd,
                        mock(ConfigService.class), new UiLogService(), mock(PrinterStatusService.class)).build();

                assertEquals(8, root.lookupAll(".nav-item").size());
                var labels = root.lookupAll(".nav-item").stream().map(ToggleButton.class::cast)
                        .map(button -> (HBox) button.getGraphic())
                        .map(row -> (Label) row.getChildren().get(1)).map(Label::getText).toList();
                assertTrue(labels.contains("打印模板"));
                assertTrue(labels.contains("异常列表"));
                assertFalse(labels.contains("条码队列"));
                assertFalse(labels.contains("激光模板"));
                assertFalse(labels.contains("EZD 打标"));
                verify(designer).setReadOnly(false);
                verify(ezd, never()).build(false);
            } catch (Throwable e) {
                failure.set(e);
            } finally {
                if (previousMode == null) {
                    System.clearProperty("app.mode");
                } else {
                    System.setProperty("app.mode", previousMode);
                }
                done.countDown();
            }
        });
        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertNull(failure.get(), failure.get() == null ? "" : failure.get().toString());
    }

    @Test
    void 激光客户端变量管理显示可识别变量和EZD改名说明() throws Exception {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            String previousMode = System.getProperty("app.mode");
            try {
                System.setProperty("app.mode", "LASER_CLIENT");
                EzdLaserPanel ezd = mock(EzdLaserPanel.class);
                when(ezd.build(true)).thenReturn(new VBox());
                VariablePanel printVariables = mock(VariablePanel.class);
                Parent root = new MainView(mock(WorkflowPanel.class), mock(VisionExceptionPanel.class),
                        mock(PlcMonitorPanel.class), mock(ScalePanel.class), mock(ConfigPanel.class),
                        mock(DesignerPanel.class), printVariables, ezd, mock(ConfigService.class),
                        new UiLogService(), mock(PrinterStatusService.class)).build();
                new Scene(root);
                ToggleButton menu = root.lookupAll(".nav-item").stream().map(ToggleButton.class::cast)
                        .filter(button -> "变量管理".equals(
                                ((Label) ((HBox) button.getGraphic()).getChildren().get(1)).getText()))
                        .findFirst().orElseThrow();
                menu.fire();
                root.applyCss();

                TableView<?> variables = (TableView<?>) root.lookup("#laser-variable-table");
                assertEquals(EzdDynamicParameters.KEYS,
                        variables.getItems().stream().map(TemplateVariable.class::cast).map(TemplateVariable::key).toList());
                assertFalse(variables.isEditable());
                for (int row = 0; row < variables.getItems().size(); row++) {
                    String example = (String) variables.getColumns().get(2).getCellData(row);
                    assertEquals(List.of(EzdDynamicParameters.KEYS.get(row)),
                            EzdDynamicParameters.binding(example).keys());
                }
                var labels = root.lookupAll(".label").stream().map(Label.class::cast).map(Label::getText).toList();
                assertTrue(labels.stream().anyMatch(label -> label.contains("双击") && label.contains("对象名")));
                assertTrue(labels.stream().anyMatch(label -> label.contains("udiCode_1")
                        && label.contains("编辑码表达式") && label.contains("一起保存")));
                assertTrue(labels.stream().anyMatch(label -> label.contains(EzdCodeExpressionDialog.LOT_EXAMPLE)));
                assertTrue(labels.stream().noneMatch(label -> label.contains("gs1_21__90")
                        || label.contains("gs1_10__90")));
                verify(printVariables, never()).build();
            } catch (Throwable e) {
                failure.set(e);
            } finally {
                if (previousMode == null) {
                    System.clearProperty("app.mode");
                } else {
                    System.setProperty("app.mode", previousMode);
                }
                done.countDown();
            }
        });
        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertNull(failure.get(), failure.get() == null ? "" : failure.get().toString());
    }
}
