package com.hq.iol.ui;

import com.hq.iol.FxTestToolkit;
import com.hq.iol.config.ConfigKeys;
import com.hq.iol.config.ConfigService;
import com.hq.iol.device.laser.LaserProcessSettings;
import com.hq.iol.device.laser.LaserTransform;
import com.hq.iol.label.LabelTemplate;
import com.hq.iol.label.TemplateRepository;
import com.hq.iol.service.LaserService;
import com.hq.iol.service.VariableService;
import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LaserPanelTest {

    @BeforeAll
    static void startFx() throws Exception {
        FxTestToolkit.start();
    }

    @Test
    void 打标页面读取软件内模板且默认测试模式() throws Exception {
        LaserService service = mock(LaserService.class);
        when(service.sdkDirectory()).thenReturn(Path.of("sdk"));
        ConfigService config = mock(ConfigService.class);
        when(config.get(ConfigKeys.LASER_TEMPLATE)).thenReturn("打标模板A");
        TemplateRepository repo = mock(TemplateRepository.class);
        when(repo.findAll()).thenReturn(List.of(template()));
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                Parent root = new LaserPanel(service, config, new UiLogService(), repo, variables()).build();
                new javafx.scene.Scene(root);
                root.applyCss();
                CheckBox testMode = (CheckBox) root.lookup(".check-box");
                assertTrue(testMode.isSelected());
                assertTrue(button(root, "停止打标").isDisabled());
                assertFalse(button(root, "停止红光").isDisabled());
                assertFalse(button(root, "开始打标").isDisabled());
                assertFalse(button(root, "红光指示").isDisabled());
                assertTrue(root.lookupAll(".scroll-pane").stream().map(ScrollPane.class::cast)
                        .anyMatch(scroll -> hasButton((Parent) scroll.getContent(), "开始打标")
                                && scroll.getVbarPolicy() == ScrollPane.ScrollBarPolicy.AS_NEEDED));
                assertFalse(root.lookupAll(".label").stream().anyMatch(node ->
                        "角度/°".equals(((Label) node).getText())));
                assertFalse(hasButton(root, "逆旋"));
                assertFalse(hasButton(root, "顺时针"));
                @SuppressWarnings("unchecked")
                ComboBox<LabelTemplate> box = (ComboBox<LabelTemplate>) root.lookup(".combo-box");
                assertTrue(box.getValue().name().equals("打标模板A"));
                assertTrue(root.lookupAll(".text-field").stream().anyMatch(node ->
                        ((TextField) node).getPromptText().contains("code")));
            } catch (Throwable e) {
                failure.set(e);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertNull(failure.get(), failure.get() == null ? "" : failure.get().toString());
        verify(service, never()).markDesign(anyString(), anyMap(), anyBoolean());
    }

    @Test
    void 生成预览图提交当前变量与未保存的参数() throws Exception {
        LaserService service = mock(LaserService.class);
        when(service.sdkDirectory()).thenReturn(Path.of("sdk"));
        ConfigService config = mock(ConfigService.class);
        TemplateRepository repo = mock(TemplateRepository.class);
        LabelTemplate selected = template();
        when(repo.findAll()).thenReturn(List.of(selected));
        var transform = new LaserTransform(0, 0, 0, 1.1, 0.95);
        var process = LaserProcessSettings.DEFAULT;
        CountDownLatch requested = new CountDownLatch(1);
        when(service.previewDesignImage(eq(selected.designJson()), anyMap(), eq(transform), eq(process)))
                .thenAnswer(invocation -> {
                    requested.countDown();
                    throw new java.io.IOException("测试 SDK 失败");
                });
        var root = new AtomicReference<Parent>();
        var failure = new AtomicReference<Throwable>();
        Platform.runLater(() -> {
            try {
                root.set(new LaserPanel(service, config, new UiLogService(), repo, variables()).build());
                new javafx.scene.Scene(root.get());
                root.get().applyCss();
                variableField(root.get(), "code").setText("SDK-PREVIEW");
                var fields = root.get().lookupAll(".text-field").stream().map(TextField.class::cast).toList();
                var values = Map.of("宽度缩放百分比", "110", "高度缩放百分比", "95");
                for (var field : fields) {
                    String value = values.get(field.getPromptText());
                    if (value != null) field.setText(value);
                }
                button(root.get(), "生成预览图").fire();
            } catch (Throwable e) {
                failure.set(e);
                requested.countDown();
            }
        });
        assertTrue(requested.await(10, TimeUnit.SECONDS));
        assertNull(failure.get());
        verify(service).previewDesignImage(eq(selected.designJson()),
                org.mockito.ArgumentMatchers.argThat(values -> "SDK-PREVIEW".equals(values.get("code"))),
                eq(transform), eq(process));
        verify(service, never()).markDesign(anyString(), anyMap(), anyBoolean());
        verify(config, never()).saveAll(org.mockito.ArgumentMatchers.argThat(values -> values.keySet().stream()
                .anyMatch(key -> key.startsWith("laser.transform.") || key.startsWith("laser.process."))));
    }

    @Test
    void 打标超时后仍可停止且停止成功后恢复操作() throws Exception {
        LaserService service = mock(LaserService.class);
        when(service.sdkDirectory()).thenReturn(Path.of("sdk"));
        ConfigService config = mock(ConfigService.class);
        when(config.get(ConfigKeys.LASER_TEMPLATE)).thenReturn("打标模板A");
        TemplateRepository repo = mock(TemplateRepository.class);
        when(repo.findAll()).thenReturn(List.of(template()));
        CountDownLatch attempted = new CountDownLatch(1);
        CountDownLatch stopped = new CountDownLatch(1);
        org.mockito.Mockito.doAnswer(invocation -> {
            attempted.countDown();
            throw new java.io.IOException("激光设备响应超时");
        }).when(service).markDesign(anyString(), anyMap(), anyBoolean());
        org.mockito.Mockito.doAnswer(invocation -> {
            stopped.countDown();
            return null;
        }).when(service).stopMarking();
        AtomicReference<Parent> root = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Platform.runLater(() -> {
            try {
                root.set(new LaserPanel(service, config, new UiLogService(), repo, variables()).build());
                button(root.get(), "开始打标").fire();
            } catch (Throwable e) {
                failure.set(e);
            }
        });
        assertTrue(attempted.await(10, TimeUnit.SECONDS));
        CountDownLatch stopEnabled = new CountDownLatch(1);
        Platform.runLater(() -> awaitButtonState(root, "停止打标", false, stopEnabled));
        assertTrue(stopEnabled.await(10, TimeUnit.SECONDS));
        Platform.runLater(() -> button(root.get(), "停止打标").fire());
        assertTrue(stopped.await(10, TimeUnit.SECONDS));
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> awaitButtonState(root, "停止打标", true, done));
        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertNull(failure.get(), failure.get() == null ? "" : failure.get().toString());
    }

    @Test
    void 红光按钮按当前模板和变量执行指示() throws Exception {
        LaserService service = mock(LaserService.class);
        when(service.sdkDirectory()).thenReturn(Path.of("sdk"));
        ConfigService config = mock(ConfigService.class);
        when(config.get(ConfigKeys.LASER_TEMPLATE)).thenReturn("打标模板A");
        TemplateRepository repo = mock(TemplateRepository.class);
        when(repo.findAll()).thenReturn(List.of(template()));
        CountDownLatch requested = new CountDownLatch(1);
        org.mockito.Mockito.doAnswer(invocation -> {
            requested.countDown();
            return null;
        }).when(service).redLightDesign(anyString(), anyMap());

        Platform.runLater(() -> button(
                new LaserPanel(service, config, new UiLogService(), repo, variables()).build(), "红光指示").fire());
        assertTrue(requested.await(10, TimeUnit.SECONDS));
        verify(service).redLightDesign(anyString(), anyMap());
        verify(service, never()).markDesign(anyString(), anyMap(), anyBoolean());
    }

    @Test
    void 红光启动后可用独立按钮停止且停止按钮不随状态禁用() throws Exception {
        LaserService service = mock(LaserService.class);
        when(service.sdkDirectory()).thenReturn(Path.of("sdk"));
        ConfigService config = mock(ConfigService.class);
        when(config.get(ConfigKeys.LASER_TEMPLATE)).thenReturn("打标模板A");
        TemplateRepository repo = mock(TemplateRepository.class);
        when(repo.findAll()).thenReturn(List.of(template()));
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch stopped = new CountDownLatch(1);
        org.mockito.Mockito.doAnswer(invocation -> {
            entered.countDown();
            assertTrue(release.await(10, TimeUnit.SECONDS));
            return null;
        }).when(service).redLightDesign(anyString(), anyMap());
        org.mockito.Mockito.doAnswer(invocation -> {
            stopped.countDown();
            return null;
        }).when(service).stopMarking();
        AtomicReference<Parent> root = new AtomicReference<>();
        Platform.runLater(() -> {
            root.set(new LaserPanel(service, config, new UiLogService(), repo, variables()).build());
            button(root.get(), "红光指示").fire();
        });
        assertTrue(entered.await(10, TimeUnit.SECONDS));
        Platform.runLater(() -> {
            assertFalse(button(root.get(), "停止红光").isDisabled());
            button(root.get(), "停止红光").fire();
        });
        assertTrue(stopped.await(10, TimeUnit.SECONDS));
        release.countDown();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> awaitButtonText(root, "红光指示", done));
        assertTrue(done.await(10, TimeUnit.SECONDS));
    }

    @Test
    void 宽高缩放百分比可保存() throws Exception {
        LaserService service = mock(LaserService.class);
        when(service.sdkDirectory()).thenReturn(Path.of("sdk"));
        ConfigService config = mock(ConfigService.class);
        when(config.get(ConfigKeys.LASER_TEMPLATE)).thenReturn("打标模板A");
        TemplateRepository repo = mock(TemplateRepository.class);
        when(repo.findAll()).thenReturn(List.of(template()));
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                Parent root = new LaserPanel(service, config, new UiLogService(), repo, variables()).build();
                new javafx.scene.Scene(root);
                root.applyCss();
                TextField width = root.lookupAll(".text-field").stream().map(TextField.class::cast)
                        .filter(field -> "宽度缩放百分比".equals(field.getPromptText()))
                        .findFirst().orElseThrow();
                TextField height = root.lookupAll(".text-field").stream().map(TextField.class::cast)
                        .filter(field -> "高度缩放百分比".equals(field.getPromptText()))
                        .findFirst().orElseThrow();
                width.setText("90");
                height.setText("95");
                button(root, "保存").fire();
                verify(config).saveAll(Map.of("laser.transform.打标模板A",
                        "{\"x\":0.0,\"y\":0.0,\"rotation\":0.0,\"scaleX\":0.9,\"scaleY\":0.95}"));
            } catch (Throwable e) {
                failure.set(e);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertNull(failure.get(), failure.get() == null ? "" : failure.get().toString());
    }

    @Test
    void 模板工艺只保存GS1填充线间距() throws Exception {
        LaserService service = mock(LaserService.class);
        when(service.sdkDirectory()).thenReturn(Path.of("sdk"));
        ConfigService config = mock(ConfigService.class);
        when(config.get(ConfigKeys.LASER_TEMPLATE)).thenReturn("打标模板A");
        when(config.get("laser.process.打标模板A")).thenReturn(
                "{\"powerPercent\":32.5,\"markSpeedMmS\":850,\"matrixHatchLineMm\":0.05}");
        TemplateRepository repo = mock(TemplateRepository.class);
        when(repo.findAll()).thenReturn(List.of(template()));
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);

        Platform.runLater(() -> {
            try {
                Parent root = new LaserPanel(service, config, new UiLogService(), repo, variables()).build();
                new javafx.scene.Scene(root);
                root.applyCss();
                assertFalse(root.lookupAll(".label").stream().map(Label.class::cast)
                        .anyMatch(label -> label.getText() != null && label.getText().startsWith("整版")));
                button(root, "保存当前模板工艺").fire();
                verify(config).saveAll(Map.of("laser.process.打标模板A",
                        "{\"matrixHatchLineMm\":0.05}"));
            } catch (Throwable e) {
                failure.set(e);
            } finally {
                done.countDown();
            }
        });

        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertNull(failure.get(), failure.get() == null ? "" : failure.get().toString());
    }

    @Test
    void 打标变量自动填入默认值并可保存修改() throws Exception {
        LaserService service = mock(LaserService.class);
        when(service.sdkDirectory()).thenReturn(Path.of("sdk"));
        ConfigService config = mock(ConfigService.class);
        when(config.get(anyString())).thenAnswer(invocation ->
                ConfigKeys.DEFAULTS.get(invocation.getArgument(0, String.class)));
        when(config.get(ConfigKeys.LASER_TEMPLATE)).thenReturn("打标变量模板");
        when(config.get(ConfigKeys.LASER_VARIABLE_DEFAULT_PREFIX + "power")).thenReturn("+30.0D");
        TemplateRepository repo = mock(TemplateRepository.class);
        when(repo.findAll()).thenReturn(List.of(variableTemplate()));
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);

        Platform.runLater(() -> {
            try {
                Parent root = new LaserPanel(service, config, new UiLogService(), repo, variables()).build();
                new javafx.scene.Scene(root);
                root.applyCss();
                assertEquals("+30.0D", variableField(root, "power").getText());
                assertEquals("06912345678901", variableField(root, "diNo").getText());
                assertEquals("2607301628", variableField(root, "serialNo").getText());
                assertEquals("2026-01-01", variableField(root, "productionDate").getText());
                assertEquals("2031-01-01", variableField(root, "expiryDate").getText());

                variableField(root, "serialNo").setText("SN-CUSTOM");
                button(root, "保存变量默认值").fire();
                verify(config).saveAll(Map.of(
                        ConfigKeys.LASER_VARIABLE_DEFAULT_PREFIX + "power", "+30.0D",
                        ConfigKeys.LASER_VARIABLE_DEFAULT_PREFIX + "diNo", "06912345678901",
                        ConfigKeys.LASER_VARIABLE_DEFAULT_PREFIX + "serialNo", "SN-CUSTOM",
                        ConfigKeys.LASER_VARIABLE_DEFAULT_PREFIX + "productionDate", "2026-01-01",
                        ConfigKeys.LASER_VARIABLE_DEFAULT_PREFIX + "expiryDate", "2031-01-01"));
            } catch (Throwable e) {
                failure.set(e);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertNull(failure.get(), failure.get() == null ? "" : failure.get().toString());
    }

    private static TextField variableField(Parent root, String name) {
        return root.lookupAll(".text-field").stream().map(TextField.class::cast)
                .filter(field -> ("请输入 " + name).equals(field.getPromptText()))
                .findFirst().orElseThrow();
    }

    private static LabelTemplate variableTemplate() {
        StringBuilder elements = new StringBuilder();
        for (String name : List.of("power", "diNo", "serialNo", "productionDate", "expiryDate")) {
            if (!elements.isEmpty()) {
                elements.append(',');
            }
            elements.append("{\"id\":\"").append(name)
                    .append("\",\"type\":\"text\",\"x\":1,\"y\":1,\"widthMm\":20,\"heightMm\":3,")
                    .append("\"contentMode\":\"variable\",\"variableKey\":\"").append(name)
                    .append("\",\"content\":\"\",\"fontSizeMm\":3}");
        }
        return new LabelTemplate(1, "打标变量模板", "{\"widthMm\":100,\"heightMm\":80,\"pen\":0,"
                + "\"elements\":[" + elements + "]}", false, "");
    }

    private static VariableService variables() {
        return new VariableService();
    }

    private static LabelTemplate template() {
        return new LabelTemplate(1, "打标模板A", "{\"widthMm\":100,\"heightMm\":80,\"pen\":0,"
                + "\"elements\":[{\"id\":\"text_1\",\"type\":\"text\",\"x\":5,\"y\":5,"
                + "\"widthMm\":50,\"heightMm\":8,\"contentMode\":\"variable\",\"variableKey\":\"code\","
                + "\"content\":\"\",\"fontSizeMm\":3}]}", false, "");
    }

    private static void awaitButtonText(AtomicReference<Parent> root, String text, CountDownLatch ready) {
        boolean found = hasButton(root.get(), text);
        if (found) {
            ready.countDown();
            return;
        }
        var pause = new javafx.animation.PauseTransition(javafx.util.Duration.millis(20));
        pause.setOnFinished(event -> awaitButtonText(root, text, ready));
        pause.play();
    }

    private static void awaitButtonState(AtomicReference<Parent> root, String text,
                                         boolean disabled, CountDownLatch ready) {
        if (button(root.get(), text).isDisabled() == disabled) {
            ready.countDown();
            return;
        }
        var pause = new javafx.animation.PauseTransition(javafx.util.Duration.millis(20));
        pause.setOnFinished(event -> awaitButtonState(root, text, disabled, ready));
        pause.play();
    }

    private static Button button(Parent root, String text) {
        return findButton(root, text).orElseThrow();
    }

    private static boolean hasButton(Parent root, String text) {
        return findButton(root, text).isPresent();
    }

    private static java.util.Optional<Button> findButton(Parent root, String text) {
        for (javafx.scene.Node child : root.getChildrenUnmodifiable()) {
            if (child instanceof Button button && text.equals(button.getText())) {
                return java.util.Optional.of(button);
            }
            if (child instanceof ScrollPane scroll && scroll.getContent() != null) {
                var found = findButton((Parent) scroll.getContent(), text);
                if (found.isPresent()) {
                    return found;
                }
            } else if (child instanceof Parent parent) {
                var found = findButton(parent, text);
                if (found.isPresent()) {
                    return found;
                }
            }
        }
        return java.util.Optional.empty();
    }
}
