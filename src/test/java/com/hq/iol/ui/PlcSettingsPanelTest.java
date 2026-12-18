package com.hq.iol.ui;

import com.hq.iol.FxTestToolkit;
import com.hq.iol.config.ConfigKeys;
import com.hq.iol.config.ConfigService;
import com.hq.iol.service.PlcService;
import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PlcSettingsPanelTest {

    @BeforeAll
    static void startFx() throws Exception {
        FxTestToolkit.start();
    }

    @Test
    void 默认关闭且保存后可测试连接() throws Exception {
        ConfigService config = mock(ConfigService.class);
        when(config.get(ConfigKeys.PLC_HOST)).thenReturn("127.0.0.1");
        when(config.get(ConfigKeys.PLC_PORT)).thenReturn("502");
        when(config.get(ConfigKeys.PLC_UNIT_ID)).thenReturn("1");
        when(config.get(ConfigKeys.PLC_TIMEOUT_MS)).thenReturn("2000");
        when(config.get(ConfigKeys.PLC_ENABLED)).thenReturn("false");
        PlcService service = mock(PlcService.class);
        when(service.testConnection()).thenReturn("PLC 连接成功");
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicReference<Parent> root = new AtomicReference<>();
        CountDownLatch built = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                root.set(new PlcSettingsPanel(config, service, new UiLogService()).build());
                assertFalse(root.get().lookup(".check-box") instanceof CheckBox checkBox && checkBox.isSelected());
            } catch (Throwable e) {
                failure.set(e);
            } finally {
                built.countDown();
            }
        });
        assertTrue(built.await(10, TimeUnit.SECONDS));
        assertNull(failure.get(), failure.get() == null ? "" : failure.get().toString());

        Platform.runLater(() -> button(root.get(), "保存 PLC 设置").fire());
        ArgumentCaptor<Map<String, String>> values = ArgumentCaptor.forClass(Map.class);
        verify(config, timeout(5000)).saveAll(values.capture());
        org.junit.jupiter.api.Assertions.assertEquals("127.0.0.1", values.getValue().get(ConfigKeys.PLC_HOST));
        org.junit.jupiter.api.Assertions.assertEquals("502", values.getValue().get(ConfigKeys.PLC_PORT));
        org.junit.jupiter.api.Assertions.assertEquals("false", values.getValue().get(ConfigKeys.PLC_ENABLED));

        CountDownLatch enabled = new CountDownLatch(1);
        Platform.runLater(() -> awaitButtonEnabled(root, "连接测试", enabled));
        assertTrue(enabled.await(10, TimeUnit.SECONDS));
        Platform.runLater(() -> button(root.get(), "连接测试").fire());
        verify(service, timeout(5000)).testConnection();
    }

    private static void awaitButtonEnabled(AtomicReference<Parent> root, String text, CountDownLatch ready) {
        if (!button(root.get(), text).isDisabled()) {
            ready.countDown();
            return;
        }
        var pause = new javafx.animation.PauseTransition(javafx.util.Duration.millis(20));
        pause.setOnFinished(event -> awaitButtonEnabled(root, text, ready));
        pause.play();
    }

    private static Button button(Parent root, String text) {
        return root.lookupAll(".button").stream().map(Button.class::cast)
                .filter(button -> text.equals(button.getText())).findFirst().orElseThrow();
    }
}
