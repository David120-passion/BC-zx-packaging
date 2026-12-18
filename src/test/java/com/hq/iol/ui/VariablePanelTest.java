package com.hq.iol.ui;

import com.hq.iol.FxTestToolkit;
import com.hq.iol.label.TemplateVariable;
import com.hq.iol.service.VariableService;
import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.control.TableView;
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

class VariablePanelTest {

    @BeforeAll
    static void startFx() throws Exception {
        FxTestToolkit.start();
    }

    @Test
    void 默认变量只读展示数据库映射() throws Exception {
        VariableService service = new VariableService();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                Parent root = new VariablePanel(service, new UiLogService()).build();
                new javafx.scene.Scene(root);
                root.applyCss();

                TableView<TemplateVariable> table = (TableView<TemplateVariable>) root.lookup(".table-view");
                assertEquals(List.of("diNo", "serialNo", "productionDate", "expiryDate", "power"),
                        table.getItems().stream().map(TemplateVariable::key).toList());
                assertEquals(List.of("变量名", "用途", "数据库来源字段"),
                        table.getColumns().stream().map(column -> column.getText()).toList());
                assertFalse(table.isEditable());
                assertEquals("TypeInfo.DINo", table.getColumns().get(2).getCellObservableValue(0).getValue());
                assertTrue(root.lookupAll(".button").isEmpty());
            } catch (Throwable e) {
                failure.set(e);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertNull(failure.get(), failure.get() == null ? "" : failure.get().toString());
    }

}
