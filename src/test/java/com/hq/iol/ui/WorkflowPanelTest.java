package com.hq.iol.ui;

import com.hq.iol.FxTestToolkit;
import com.hq.iol.config.ConfigService;
import com.hq.iol.service.packaging.PackagingWorkflowService;
import com.hq.iol.service.packaging.ProductionRepository;
import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WorkflowPanelTest {

    @BeforeAll
    static void startFx() throws Exception {
        FxTestToolkit.start();
    }

    @Test
    void 自动包装页使用PLC视觉流程且不再提供TCP模拟上传() throws Exception {
        ConfigService config = mock(ConfigService.class);
        when(config.get(org.mockito.ArgumentMatchers.anyString())).thenReturn("");
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);

        Platform.runLater(() -> {
            try {
                PackagingWorkflowService workflow = mock(PackagingWorkflowService.class);
                when(workflow.lastError()).thenReturn("");
                Parent page = new WorkflowPanel(config, workflow,
                        mock(ProductionRepository.class), mock(UiLogService.class)).build();
                VBox content = (VBox) ((ScrollPane) page).getContent();
                Label subtitle = (Label) content.getChildren().get(1);
                assertThat(subtitle.getText()).contains("PLC 返回视觉结果后保存 MES");
                assertThat(content.getChildren()).hasSize(6);
                HBox actions = (HBox) content.getChildren().get(4);
                CheckBox mode = (CheckBox) actions.getChildren().get(2);
                assertThat(mode.isSelected()).isTrue();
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
