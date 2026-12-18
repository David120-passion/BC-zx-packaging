package com.hq.iol.ui;

import com.hq.iol.config.ConfigKeys;
import com.hq.iol.config.ConfigService;
import com.hq.iol.service.PlcService;
import javafx.application.Platform;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.geometry.Pos;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

import java.util.Map;

public class PlcSettingsPanel {

    private final ConfigService config;
    private final PlcService plcService;
    private final UiLogService uiLog;
    private final TextField host = new TextField();
    private final TextField port = new TextField();
    private final TextField unitId = new TextField();
    private final TextField timeout = new TextField();
    private final CheckBox enabled = new CheckBox("启用 PLC 通信");
    private final ResultBanner banner = new ResultBanner();
    private final BooleanProperty busy = new SimpleBooleanProperty(false);

    public PlcSettingsPanel(ConfigService config, PlcService plcService, UiLogService uiLog) {
        this.config = config;
        this.plcService = plcService;
        this.uiLog = uiLog;
    }

    public Parent build() {
        Label title = new Label("汇川 PLC");
        title.getStyleClass().add("card-title");
        Label subtitle = new Label("Modbus TCP · 默认关闭业务读写；连接测试不会写入 PLC");
        subtitle.getStyleClass().add("hint");
        subtitle.setWrapText(true);

        host.setText(config.get(ConfigKeys.PLC_HOST));
        port.setText(config.get(ConfigKeys.PLC_PORT));
        unitId.setText(config.get(ConfigKeys.PLC_UNIT_ID));
        timeout.setText(config.get(ConfigKeys.PLC_TIMEOUT_MS));
        enabled.setSelected(Boolean.parseBoolean(config.get(ConfigKeys.PLC_ENABLED)));

        GridPane form = new GridPane();
        form.setHgap(10);
        form.setVgap(8);
        form.addRow(0, new Label("主机"), host);
        form.addRow(1, new Label("端口"), port);
        form.addRow(2, new Label("站号"), unitId);
        form.addRow(3, new Label("应答超时"), timeout, new Label("ms"));
        host.setPrefColumnCount(20);
        port.setPrefColumnCount(8);
        unitId.setPrefColumnCount(8);
        timeout.setPrefColumnCount(10);

        Button save = new Button("保存 PLC 设置");
        save.getStyleClass().add("btn-primary");
        save.setOnAction(event -> startTask("正在保存 PLC 设置…", () -> {
            if (save()) {
                banner.success("PLC 设置已保存");
                uiLog.info("PLC 设置已保存");
            }
        }));
        Button test = new Button("连接测试");
        test.setOnAction(event -> startTask("正在测试 PLC 连接…", () -> {
            if (save()) {
                banner.success(plcService.testConnection());
                uiLog.info("PLC 连接测试成功");
            }
        }));
        HBox actions = new HBox(10, save, test);
        actions.setAlignment(Pos.CENTER_LEFT);
        save.disableProperty().bind(busy);
        test.disableProperty().bind(busy);
        host.disableProperty().bind(busy);
        port.disableProperty().bind(busy);
        unitId.disableProperty().bind(busy);
        timeout.disableProperty().bind(busy);
        enabled.disableProperty().bind(busy);

        VBox root = new VBox(12, title, subtitle, form, enabled, actions, banner.node());
        root.getStyleClass().add("card");
        return root;
    }

    private boolean save() {
        try {
            String address = host.getText().trim();
            if (address.isEmpty()) {
                throw new IllegalArgumentException("PLC 主机地址不能为空");
            }
            int portValue = integer(port.getText(), "端口", 1, 65535);
            int unitValue = integer(unitId.getText(), "站号", 0, 247);
            int timeoutValue = integer(timeout.getText(), "应答超时", 100, 60000);
            config.saveAll(Map.of(
                    ConfigKeys.PLC_HOST, address,
                    ConfigKeys.PLC_PORT, Integer.toString(portValue),
                    ConfigKeys.PLC_UNIT_ID, Integer.toString(unitValue),
                    ConfigKeys.PLC_TIMEOUT_MS, Integer.toString(timeoutValue),
                    ConfigKeys.PLC_ENABLED, Boolean.toString(enabled.isSelected())));
            return true;
        } catch (Exception e) {
            banner.fail(e.getMessage());
            return false;
        }
    }

    private static int integer(String text, String what, int min, int max) {
        final int value;
        try {
            value = Integer.parseInt(text.trim());
        } catch (Exception e) {
            throw new IllegalArgumentException(what + "必须为整数");
        }
        if (value < min || value > max) {
            throw new IllegalArgumentException(what + "必须在 " + min + "–" + max + " 之间");
        }
        return value;
    }

    private void startTask(String status, IoAction action) {
        if (busy.get()) {
            return;
        }
        busy.set(true);
        banner.running(status);
        Thread thread = new Thread(() -> {
            try {
                action.run();
            } catch (Exception e) {
                String message = e.getMessage() == null ? e.toString() : e.getMessage();
                banner.fail(message);
                uiLog.error(message);
            } finally {
                Platform.runLater(() -> busy.set(false));
            }
        }, "plc-ui-worker");
        thread.setDaemon(true);
        thread.start();
    }

    @FunctionalInterface
    private interface IoAction {
        void run() throws Exception;
    }
}
