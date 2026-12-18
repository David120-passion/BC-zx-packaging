package com.hq.iol.ui;

import com.hq.iol.FxTestToolkit;
import com.hq.iol.label.LabelTemplate;
import com.hq.iol.label.TemplateRepository;
import com.hq.iol.service.PrintService;
import com.hq.iol.service.VariableService;
import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.BorderPane;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DesignerPanelReadOnlyTest {

    @BeforeAll
    static void startFx() throws Exception {
        FxTestToolkit.start();
    }

    @Test
    void 原页面保留模板画布和属性预览但禁止编辑() throws Exception {
        TemplateRepository repository = mock(TemplateRepository.class);
        String json = "{\"name\":\"默认模板\",\"widthMm\":60,\"heightMm\":40,\"dpi\":600,"
                + "\"elements\":[{\"id\":\"text_1\",\"type\":\"text\",\"x\":2,\"y\":2,"
                + "\"widthMm\":30,\"heightMm\":5,\"content\":\"预览\",\"fontSizeMm\":4}]}";
        when(repository.findAll()).thenReturn(List.of(new LabelTemplate(1, "默认模板", json, false, "")));
        VariableService variables = mock(VariableService.class);
        when(variables.list()).thenReturn(List.of());
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);

        Platform.runLater(() -> {
            try {
                DesignerPanel panel = new DesignerPanel(repository, mock(PrintService.class),
                        new UiLogService(), variables);
                panel.setReadOnly(true);
                BorderPane root = (BorderPane) panel.build();
                new javafx.scene.Scene(root);
                root.applyCss();
                assertFalse(button(root, "新建").isManaged(), "新建按钮");
                assertFalse(button(root, "删除").isManaged(), "删除按钮");
                assertFalse(button(root, "保存模板").isManaged(), "保存按钮");
                assertTrue(button(root, "TSPL 预览").isManaged(), "预览按钮");
                assertTrue(button(root, "测试打印").isManaged(), "测试打印按钮");
                ListView<?> templates = (ListView<?>) root.getLeft().lookup(".list-view");
                assertEquals(1, templates.getItems().size());
                assertNotNull(templates.getSelectionModel().getSelectedItem(), "默认模板应被选中");
                assertTrue(root.getCenter().lookup(".designer-canvas").isVisible(), "canvas-visible");
                assertTrue(((ScrollPane) root.getRight()).getContent().isDisable(), "properties-disabled");
            } catch (Throwable e) {
                failure.set(e);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertNull(failure.get(), failure.get() == null ? "" : failure.get().toString());
    }

    private static Button button(Parent root, String text) {
        return root.lookupAll(".button").stream().map(Button.class::cast)
                .filter(button -> text.equals(button.getText())).findFirst().orElseThrow();
    }
}
