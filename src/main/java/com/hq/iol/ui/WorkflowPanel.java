package com.hq.iol.ui;

import com.hq.iol.config.ConfigKeys;
import com.hq.iol.config.ConfigService;
import com.hq.iol.service.packaging.PackagingWorkflowService;
import com.hq.iol.service.packaging.ProductionRepository;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
public class WorkflowPanel {

    private final ConfigService config;
    private final PackagingWorkflowService workflow;
    private final ProductionRepository production;
    private final UiLogService uiLog;
    private final Label workflowStatus = new Label();
    private final Label productStatus = new Label();
    private final Label stage = new Label();
    private final Label weights = new Label();
    private final Label error = new Label();
    private final TextField jdbcUrl = new TextField();
    private final TextField jdbcUser = new TextField();
    private final PasswordField jdbcPassword = new PasswordField();
    private final CheckBox plcTestMode = new CheckBox("PLC 测试模式");
    private final ResultBanner banner = new ResultBanner();
    private volatile boolean busy;

    public WorkflowPanel(ConfigService config, PackagingWorkflowService workflow,
                         ProductionRepository production, UiLogService uiLog) {
        this.config = config;
        this.workflow = workflow;
        this.production = production;
        this.uiLog = uiLog;
        plcTestMode.setSelected(true);
    }

    public Parent build() {
        Label title = new Label("自动包装流程");
        title.getStyleClass().add("card-title");
        Label subtitle = new Label("PLC 刷新并查询生产数据 → 包装加工 → PLC 返回视觉结果后保存 MES");
        subtitle.getStyleClass().add("hint");
        subtitle.setWrapText(true);

        VBox statusCard = new VBox(8, workflowStatus, productStatus, stage, weights, error);
        statusCard.getStyleClass().add("card");
        error.getStyleClass().add("error-text");
        error.setWrapText(true);

        GridPane databaseForm = new GridPane();
        databaseForm.setHgap(10);
        databaseForm.setVgap(10);
        jdbcUrl.setText(config.get(ConfigKeys.PRODUCTION_JDBC_URL));
        jdbcUser.setText(config.get(ConfigKeys.PRODUCTION_JDBC_USER));
        jdbcPassword.setText(config.get(ConfigKeys.PRODUCTION_JDBC_PASSWORD));
        if (workflow.isRunning()) {
            plcTestMode.setSelected(workflow.isPlcTestMode());
        }
        databaseForm.addRow(0, new Label("生产数据库 JDBC"), jdbcUrl);
        databaseForm.addRow(1, new Label("用户名"), jdbcUser, new Label("密码"), jdbcPassword);
        GridPane.setHgrow(jdbcUrl, Priority.ALWAYS);
        Button save = new Button("保存数据库配置");
        save.setOnAction(event -> startTask("正在保存数据库配置…", () -> {
            saveDatabase();
            production.initializeSchema();
            banner.success("数据库配置已保存");
        }));
        databaseForm.add(save, 1, 2);

        Button start = new Button("启动自动流程");
        start.getStyleClass().add("btn-primary");
        start.setOnAction(event -> {
            boolean testMode = plcTestMode.isSelected();
            startTask("正在启动自动流程…", () -> {
                if (!testMode) {
                    saveDatabase();
                }
                workflow.start(testMode);
                banner.success(testMode ? "PLC 测试模式已启动" : "PLC 自动流程已启动");
            });
        });
        Button stop = new Button("停止自动流程");
        stop.setOnAction(event -> startTask("正在停止自动流程…", () -> {
            workflow.stop();
            banner.success("自动流程已停止");
        }));
        HBox actions = new HBox(10, start, stop, plcTestMode);
        actions.setAlignment(Pos.CENTER_LEFT);
        WindowsStartupControl.build(false, banner, uiLog).ifPresent(actions.getChildren()::add);

        VBox content = new VBox(14, title, subtitle, statusCard,
                section("生产数据库", databaseForm), actions, banner.node());
        content.getStyleClass().add("page-content");
        ScrollPane scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        Timeline refresh = new Timeline(new KeyFrame(Duration.seconds(1), event -> refresh()));
        refresh.setCycleCount(Timeline.INDEFINITE);
        refresh.play();
        refresh();
        return scroll;
    }

    private VBox section(String title, Parent content) {
        Label label = new Label(title);
        label.getStyleClass().add("card-title");
        VBox section = new VBox(10, label, content);
        section.getStyleClass().add("card");
        return section;
    }

    private void saveDatabase() {
        config.saveAll(Map.of(
                ConfigKeys.PRODUCTION_JDBC_URL, jdbcUrl.getText().trim(),
                ConfigKeys.PRODUCTION_JDBC_USER, jdbcUser.getText().trim(),
                ConfigKeys.PRODUCTION_JDBC_PASSWORD, jdbcPassword.getText()));
    }

    private void refresh() {
        boolean running = workflow.isRunning();
        boolean testing = workflow.isPlcTestMode();
        plcTestMode.setDisable(running || busy);
        workflowStatus.setText("PLC 自动流程：" + (running
                ? (testing ? "测试模式运行中" : "生产模式运行中") : "已停止"));
        productStatus.setText(workflow.currentProduct()
                .map(product -> "当前产品：" + product.type() + " / " + product.serialNo())
                .orElse(testing ? "当前产品：等待 PLC 刷新" : "当前产品：等待扫码"));
        stage.setText("流程状态：" + workflow.stage());
        weights.setText("重量：" + workflow.weights());
        String lastError = workflow.lastError();
        error.setText(lastError.isBlank() ? "" : "最近错误：" + lastError);
    }

    private void startTask(String status, IoAction action) {
        if (busy) return;
        busy = true;
        banner.running(status);
        Thread thread = new Thread(() -> {
            try {
                action.run();
            } catch (Exception e) {
                String message = e.getMessage() == null ? e.toString() : e.getMessage();
                Platform.runLater(() -> banner.fail(message));
                uiLog.error(message);
            } finally {
                busy = false;
            }
        }, "workflow-ui-worker");
        thread.setDaemon(true);
        thread.start();
    }

    @FunctionalInterface
    private interface IoAction {
        void run() throws Exception;
    }
}
