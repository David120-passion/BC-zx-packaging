package com.hq.iol.ui;

import com.hq.iol.service.packaging.VisionException;
import com.hq.iol.service.packaging.VisionExceptionExcelExporter;
import com.hq.iol.service.packaging.VisionExceptionRepository;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.geometry.Pos;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import org.springframework.stereotype.Component;

import java.io.File;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

@Component
public class VisionExceptionPanel {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final VisionExceptionRepository repository;
    private final UiLogService uiLog;
    private final TableView<VisionException> table = new TableView<>();
    private final Label count = new Label();
    private final ResultBanner banner = new ResultBanner();
    private volatile boolean exporting;

    public VisionExceptionPanel(VisionExceptionRepository repository, UiLogService uiLog) {
        this.repository = repository;
        this.uiLog = uiLog;
    }

    public Parent build() {
        Label title = new Label("视觉结果异常列表");
        title.getStyleClass().add("card-title");
        Label subtitle = new Label("刷新成功后，超过系统配置的 NG 超时时间仍未收到 1–9 或 100 的序列号");
        subtitle.getStyleClass().add("hint");
        count.getStyleClass().add("hint");

        table.setPlaceholder(new Label("当前没有视觉结果超时记录"));
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.getColumns().add(column("序列号", "serialNo"));
        table.getColumns().add(column("刷新时间", "refreshedAt"));
        table.getColumns().add(column("超时时间", "timedOutAt"));
        TableColumn<VisionException, String> timeout = new TableColumn<>("超时时长（秒）");
        timeout.setCellValueFactory(cell -> new ReadOnlyStringWrapper(
                Integer.toString(cell.getValue().timeoutSeconds())));
        table.getColumns().add(timeout);
        TableColumn<VisionException, String> reason = new TableColumn<>("异常原因");
        reason.setCellValueFactory(cell -> new ReadOnlyStringWrapper("等待视觉结果超时"));
        table.getColumns().add(reason);
        VBox.setVgrow(table, Priority.ALWAYS);

        Button refresh = new Button("刷新");
        refresh.setOnAction(event -> refresh());
        Button export = new Button("导出 Excel");
        export.getStyleClass().add("btn-primary");
        export.setOnAction(event -> chooseExportFile());
        HBox actions = new HBox(10, refresh, export);
        actions.setAlignment(Pos.CENTER_LEFT);

        VBox content = new VBox(12, title, subtitle, count, actions, table, banner.node());
        content.getStyleClass().add("page-content");
        refresh();
        return content;
    }

    void refresh() {
        table.getItems().setAll(repository.findAll());
        count.setText("共 " + table.getItems().size() + " 条超时记录");
    }

    void export(Path path) throws Exception {
        VisionExceptionExcelExporter.export(path, repository.findAll());
    }

    private void chooseExportFile() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("导出视觉结果异常列表");
        chooser.setInitialFileName("视觉异常列表-" + FILE_TIME.format(LocalDateTime.now()) + ".xlsx");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Excel 工作簿", "*.xlsx"));
        File file = chooser.showSaveDialog(table.getScene() == null ? null : table.getScene().getWindow());
        if (file == null || exporting) {
            return;
        }
        exporting = true;
        banner.running("正在导出 Excel…");
        Thread thread = new Thread(() -> {
            try {
                export(file.toPath());
                Platform.runLater(() -> banner.success("异常列表已导出：" + file.getAbsolutePath()));
                uiLog.info("视觉异常列表已导出: " + file.getAbsolutePath());
            } catch (Exception e) {
                String message = e.getMessage() == null ? e.toString() : e.getMessage();
                Platform.runLater(() -> banner.fail(message));
                uiLog.error("视觉异常列表导出失败: " + message);
            } finally {
                exporting = false;
            }
        }, "vision-exception-export");
        thread.setDaemon(true);
        thread.start();
    }

    private static TableColumn<VisionException, String> column(String title, String property) {
        TableColumn<VisionException, String> column = new TableColumn<>(title);
        column.setCellValueFactory(cell -> {
            VisionException exception = cell.getValue();
            String value = switch (property) {
                case "serialNo" -> exception.serialNo();
                case "refreshedAt" -> TIME.format(exception.refreshedAt());
                case "timedOutAt" -> TIME.format(exception.timedOutAt());
                default -> "";
            };
            return new ReadOnlyStringWrapper(value);
        });
        return column;
    }
}
