package com.hq.iol.ui;

import com.hq.iol.config.ConfigKeys;
import com.hq.iol.config.ConfigService;
import com.hq.iol.device.laser.LaserEntity;
import com.hq.iol.FxTestToolkit;
import com.hq.iol.service.LaserService;
import com.hq.iol.service.VariableService;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextArea;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class EzdLaserPanelTest {

    @Test
    void 空EZD目录不会生成非法初始目录() {
        assertThat(EzdLaserPanel.initialDirectory(null)).isNull();
        assertThat(EzdLaserPanel.initialDirectory("")).isNull();
        assertThat(EzdLaserPanel.initialDirectory("   ")).isNull();
    }

    @Test
    void 有效EZD目录转为绝对路径且无效目录被忽略(@TempDir Path dir) {
        assertThat(EzdLaserPanel.initialDirectory(dir.toString())).satisfies(initial -> {
            assertThat(initial.isDirectory()).isTrue();
            assertThat(initial.toPath().isAbsolute()).isTrue();
        });
        assertThat(EzdLaserPanel.initialDirectory(dir.resolve("missing").toString())).isNull();
        assertThat(EzdLaserPanel.initialDirectory("\0")).isNull();
    }

    @Test
    void 切换模板时按可编辑码对象显示或隐藏入口() throws Exception {
        FxTestToolkit.start();
        var checked = new CompletableFuture<Void>();
        Platform.runLater(() -> {
            try {
                LaserService laser = mock(LaserService.class);
                when(laser.inspectEzd("with-code")).thenReturn(List.of(new LaserEntity("udiCode_2", "sample", 0)));
                when(laser.inspectEzd("without-code")).thenReturn(List.of(new LaserEntity("serialNo", "sample", 0)));
                ConfigService config = mock(ConfigService.class);
                when(config.get(ConfigKeys.LASER_EZD_DIRECTORY)).thenReturn("");
                var root = new EzdLaserPanel(laser, config, new VariableService(), new UiLogService()).build(true);
                new Scene(root);
                root.applyCss();
                Button edit = (Button) root.lookup("#edit-ezd-code-expressions");
                assertThat(edit.isVisible()).isFalse();
                var templateRow = (HBox) ((VBox) root).getChildren().get(1);
                @SuppressWarnings("unchecked")
                ComboBox<String> template = (ComboBox<String>) templateRow.getChildren().getFirst();
                Button verify = root.lookupAll(".button").stream().map(Button.class::cast)
                        .filter(button -> "验证参数（不出光）".equals(button.getText())).findFirst().orElseThrow();
                verify.disabledProperty().addListener((obs, oldValue, disabled) -> {
                    if (disabled) return;
                    Platform.runLater(() -> {
                        try {
                            if ("with-code".equals(template.getValue())) {
                                assertThat(edit.isVisible()).isTrue();
                                template.setValue("without-code");
                            } else {
                                assertThat(edit.isVisible()).isFalse();
                                assertThat(edit.isManaged()).isFalse();
                                checked.complete(null);
                            }
                        } catch (Throwable error) {
                            checked.completeExceptionally(error);
                        }
                    });
                });
                template.setValue("with-code");
            } catch (Throwable error) {
                checked.completeExceptionally(error);
            }
        });
        checked.get(10, TimeUnit.SECONDS);
    }

    @Test
    void 多个码对象在同一窗口预览并一起保存() throws Exception {
        FxTestToolkit.start();
        var check = new FutureTask<Void>(() -> {
            var first = new LaserEntity("udiCode", "old", 0);
            var second = new LaserEntity("udiCode_1", "old", 1);
            var dialog = new EzdCodeExpressionDialog(new Scene(new VBox()), List.of(first, second), Map.of(),
                    Map.of("lotNo", "99120103"));
            var tabs = (TabPane) dialog.getDialogPane().getContent();
            assertThat(tabs.getTabs()).extracting(tab -> tab.getText()).containsExactly("udiCode", "udiCode_1");
            var content = (VBox) tabs.getTabs().getFirst().getContent();
            ((HBox) content.getChildren().get(2)).getChildren().stream().filter(Button.class::isInstance)
                    .map(Button.class::cast).filter(button -> button.getText().equals("填入植入器示例"))
                    .findFirst().orElseThrow().fire();
            ((HBox) content.getChildren().get(3)).getChildren().stream().filter(Button.class::isInstance)
                    .map(Button.class::cast).findFirst().orElseThrow().fire();
            assertThat(((ImageView) content.getChildren().getLast()).getImage()).isNotNull();
            assertThat(((javafx.scene.control.Label) content.getChildren().get(4)).getText())
                    .endsWith("1099120103");
            var secondTab = tabs.getTabs().getLast();
            var secondInput = (TextArea) ((VBox) secondTab.getContent()).getChildren().get(1);
            secondInput.setText("(01){{unknown}}");
            dialog.show();
            var save = (Button) dialog.getDialogPane().lookupButton(dialog.getDialogPane().getButtonTypes().getFirst());
            save.fire();
            assertThat(dialog.isShowing()).isTrue();
            assertThat(tabs.getSelectionModel().getSelectedItem()).isEqualTo(secondTab);
            secondInput.setText("(01){{diNo}}(10)SECOND");
            save.fire();
            assertThat(dialog.getResult()).containsKeys(first, second);
            assertThat(dialog.getResult().get(first).expression()).isEqualTo(EzdCodeExpressionDialog.LOT_EXAMPLE);
            assertThat(dialog.getResult().get(second).expression()).isEqualTo("(01){{diNo}}(10)SECOND");
            return null;
        });
        Platform.runLater(check);
        check.get(10, TimeUnit.SECONDS);
    }
}
