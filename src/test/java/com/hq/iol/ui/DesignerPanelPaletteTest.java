package com.hq.iol.ui;

import com.hq.iol.FxTestToolkit;
import com.hq.iol.label.DesignElements;
import com.hq.iol.label.LabelTemplate;
import com.hq.iol.label.TemplateRepository;
import com.hq.iol.service.PrintService;
import com.hq.iol.service.VariableService;
import javafx.application.Platform;
import javafx.geometry.Bounds;
import javafx.geometry.Orientation;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.input.ScrollEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DesignerPanelPaletteTest {

    @BeforeAll
    static void startFx() throws Exception {
        FxTestToolkit.start();
    }

    @Test
    void 窗口高度不足时组件面板可以滚动到底部() throws Exception {
        TemplateRepository repository = mock(TemplateRepository.class);
        when(repository.findAll()).thenReturn(IntStream.rangeClosed(1, 15)
                .mapToObj(i -> new LabelTemplate(i, "R" + i + "-测试模板",
                        "{\"widthMm\":60,\"heightMm\":40,\"dpi\":600,\"elements\":[]}", false, ""))
                .toList());
        VariableService variables = mock(VariableService.class);
        when(variables.list()).thenReturn(List.of());
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);

        Platform.runLater(() -> {
            Stage stage = new Stage();
            try {
                DesignerPanel panel = new DesignerPanel(repository, mock(PrintService.class),
                        new UiLogService(), variables);
                BorderPane root = (BorderPane) panel.build();
                Scene scene = new Scene(root, 1000, 520);
                scene.getStylesheets().add(DesignerPanel.class.getResource("/app.css").toExternalForm());
                stage.setScene(scene);
                stage.show();
                root.applyCss();
                root.layout();

                ScrollPane paletteScroll = (ScrollPane) root.lookup(".component-palette-scroll");
                assertNotNull(paletteScroll, "组件面板应使用滚动容器");
                assertEquals(ScrollPane.ScrollBarPolicy.NEVER, paletteScroll.getHbarPolicy());
                assertEquals(ScrollPane.ScrollBarPolicy.AS_NEEDED, paletteScroll.getVbarPolicy());
                assertEquals(Priority.ALWAYS, VBox.getVgrow(paletteScroll));

                GridPane palette = (GridPane) paletteScroll.getContent();
                assertTrue(palette.getHeight() > paletteScroll.getViewportBounds().getHeight(),
                        "测试窗口应低于组件面板的完整高度");
                assertNotNull(paletteScroll.getSkin(), "滚动面板应已完成皮肤布局");
                assertTrue(paletteScroll.getVmax() > 0, "组件面板应存在纵向滚动范围");
                ListView<?> templates = (ListView<?>) root.getLeft().lookup(".list-view");
                Bounds templateBounds = templates.localToScene(templates.getLayoutBounds());
                ScrollBar templateScroll = templates.lookupAll(".scroll-bar").stream()
                        .map(ScrollBar.class::cast).filter(bar -> bar.getOrientation() == Orientation.VERTICAL)
                        .findFirst().orElseThrow();
                double templatePosition = templateScroll.getValue();
                palette.getChildren().getFirst().fireEvent(new ScrollEvent(ScrollEvent.SCROLL, 30, 10, 30, 10,
                        false, false, false, false, false, false, 0, -80, 0, -80,
                        ScrollEvent.HorizontalTextScrollUnits.NONE, 0, ScrollEvent.VerticalTextScrollUnits.NONE,
                        0, 0, null));
                assertTrue(paletteScroll.getVvalue() > 0, "鼠标滚轮应滚动组件");
                paletteScroll.setVvalue(paletteScroll.getVmax());

                Platform.runLater(() -> {
                    try {
                        paletteScroll.applyCss();
                        paletteScroll.requestLayout();
                        paletteScroll.layout();
                        Button lastComponent = (Button) palette.getChildren().get(palette.getChildren().size() - 1);
                        Bounds componentBounds = lastComponent.localToParent(lastComponent.getLayoutBounds());
                        double visibleTop = -palette.getParent().getLayoutY();
                        double visibleBottom = visibleTop + paletteScroll.getViewportBounds().getHeight();
                        assertEquals(paletteScroll.getVmax(), paletteScroll.getVvalue(), 0.001);
                        assertEquals(templateBounds.getMinY(),
                                templates.localToScene(templates.getLayoutBounds()).getMinY(), 0.5);
                        assertEquals(templatePosition, templateScroll.getValue(), 0.001);
                        assertTrue(visibleTop > 0, "滚动到底部后组件内容应向上移动");
                        assertTrue(componentBounds.getMinY() >= visibleTop - 0.5,
                                "滚动后最后一个组件的上边缘应进入可视区域");
                        assertTrue(componentBounds.getMaxY() <= visibleBottom + 0.5,
                                "滚动后最后一个组件的下边缘应完整可见");
                    } catch (Throwable e) {
                        failure.set(e);
                    } finally {
                        stage.close();
                        done.countDown();
                    }
                });
            } catch (Throwable e) {
                failure.set(e);
                stage.close();
                done.countDown();
            }
        });
        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertNull(failure.get(), failure.get() == null ? "" : failure.get().toString());
    }

    @Test
    void 问号弹窗包含所有组件的属性说明() throws Exception {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            Stage stage = new Stage();
            Window helpWindow = null;
            try {
                DesignerPanel panel = new DesignerPanel(mock(TemplateRepository.class), mock(PrintService.class),
                        new UiLogService(), mock(VariableService.class));
                var root = panel.build();
                Scene scene = new Scene(root, 1000, 720);
                scene.getStylesheets().add(DesignerPanel.class.getResource("/app.css").toExternalForm());
                stage.setScene(scene);
                stage.show();
                Button help = (Button) root.lookup("#component-help");
                assertEquals("?", help.getText());
                help.fire();
                helpWindow = Window.getWindows().stream().filter(window -> window != stage && window.isShowing())
                        .filter(window -> window.getScene().lookup("#component-help-list") != null)
                        .findFirst().orElseThrow();
                ListView<?> components = (ListView<?>) helpWindow.getScene().lookup("#component-help-list");
                GridPane properties = (GridPane) helpWindow.getScene().lookup("#component-help-properties");
                ScrollPane details = (ScrollPane) helpWindow.getScene().lookup("#component-help-details");
                DialogPane dialog = (DialogPane) helpWindow.getScene().getRoot();
                assertEquals(List.copyOf(DesignElements.types()), components.getItems());
                for (double width : new double[]{dialog.getWidth(), 410}) {
                    dialog.resize(width, dialog.getHeight());
                    dialog.applyCss();
                    for (int i = 0; i < components.getItems().size(); i++) {
                        components.getSelectionModel().select(i);
                        dialog.applyCss();
                        dialog.layout();
                        assertTrue(properties.getChildren().size() >= 6);
                        Bounds navigation = components.localToScene(components.getLayoutBounds());
                        var viewport = details.lookup(".viewport");
                        Bounds content = viewport.localToScene(viewport.getLayoutBounds());
                        assertTrue(navigation.getMaxX() < content.getMinX(), "说明栏与选项栏之间应留有间距");
                        double previousBottom = Double.NEGATIVE_INFINITY;
                        for (int cell = 0; cell < properties.getChildren().size(); cell += 2) {
                            Label name = (Label) properties.getChildren().get(cell);
                            Label description = (Label) properties.getChildren().get(cell + 1);
                            Bounds title = name.localToScene(name.getLayoutBounds());
                            Bounds explanation = description.localToScene(description.getLayoutBounds());
                            var text = description.lookup(".text");
                            Bounds glyphs = text.localToScene(text.getBoundsInLocal());
                            assertTrue(!name.getText().isBlank() && !description.getText().isBlank());
                            assertTrue(title.getMaxX() < explanation.getMinX(), "属性名和说明应分列");
                            assertTrue(title.getMinY() >= previousBottom - 1, "相邻属性行应分开");
                            assertTrue(glyphs.getMinX() >= content.getMinX() - 1, "说明文字不能覆盖左侧选项");
                            assertTrue(glyphs.getMaxX() <= content.getMaxX() + 1, "长说明应在可视区域内换行");
                            previousBottom = Math.max(title.getMaxY(), explanation.getMaxY());
                        }
                    }
                }
                components.getSelectionModel().select(components.getItems().indexOf("qrcode"));
                assertTrue(properties.getChildren().stream().map(Label.class::cast)
                        .anyMatch(label -> label.getText().contains("{{serialNo}}")));
                Button close = (Button) dialog.lookupButton(dialog.getButtonTypes().getFirst());
                close.fire();
                assertTrue(!helpWindow.isShowing());
            } catch (Throwable e) {
                failure.set(e);
            } finally {
                if (helpWindow != null) helpWindow.hide();
                stage.close();
                done.countDown();
            }
        });
        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertNull(failure.get(), failure.get() == null ? "" : failure.get().toString());
    }
}
