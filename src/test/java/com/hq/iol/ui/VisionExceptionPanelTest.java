package com.hq.iol.ui;

import com.hq.iol.FxTestToolkit;
import com.hq.iol.service.packaging.VisionException;
import com.hq.iol.service.packaging.VisionExceptionRepository;
import javafx.application.Platform;
import javafx.scene.control.Label;
import javafx.scene.control.TableView;
import javafx.scene.layout.VBox;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class VisionExceptionPanelTest {

    @TempDir
    Path temp;

    @BeforeAll
    static void startFx() throws Exception {
        FxTestToolkit.start();
    }

    @Test
    void 异常菜单显示记录并导出Excel() throws Exception {
        VisionException entry = new VisionException(1, "2605283500", LocalDateTime.of(2026, 12, 5, 8, 0),
                LocalDateTime.of(2026, 12, 5, 8, 2), 120);
        VisionExceptionRepository repository = mock(VisionExceptionRepository.class);
        when(repository.findAll()).thenReturn(List.of(entry));
        VisionExceptionPanel panel = new VisionExceptionPanel(repository, new UiLogService());
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);

        Platform.runLater(() -> {
            try {
                VBox page = (VBox) panel.build();
                Label count = (Label) page.getChildren().get(2);
                @SuppressWarnings("unchecked")
                TableView<VisionException> table = (TableView<VisionException>) page.getChildren().get(4);
                assertThat(count.getText()).contains("1 条");
                assertThat(table.getItems()).containsExactly(entry);

                Path output = temp.resolve("异常列表.xlsx");
                panel.export(output);
                assertThat(Files.size(output)).isGreaterThan(0);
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
