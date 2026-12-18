package com.hq.iol.ui;

import com.hq.iol.config.ConfigKeys;
import com.hq.iol.config.ConfigService;
import javafx.geometry.Pos;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class LaserSettingsPanel {

    private final ConfigService config;
    private final UiLogService uiLog;
    private final boolean laserClient;
    private final TextField sdkDirectory = new TextField();
    private final TextField markTimeout = new TextField();
    private final TextField remoteUrl = new TextField();
    private final TextField serverHost = new TextField();
    private final TextField serverPort = new TextField();
    private final ResultBanner banner = new ResultBanner();

    public LaserSettingsPanel(ConfigService config, UiLogService uiLog) {
        this(config, uiLog, false);
    }

    public LaserSettingsPanel(ConfigService config, UiLogService uiLog, boolean laserClient) {
        this.config = config;
        this.uiLog = uiLog;
        this.laserClient = laserClient;
    }

    public Parent build() {
        Label title = new Label("激光打标");
        title.getStyleClass().add("card-title");
        Label subtitle = new Label(laserClient
                ? "Ezcad2 SDK 目录需包含 MarkEzd.dll 和 EZCAD.CFG；留空使用程序随附目录"
                : "上位机通过 HTTP 调用激光打标机客户端");
        subtitle.getStyleClass().add("hint");
        subtitle.setWrapText(true);

        List<javafx.scene.Node> rows = new ArrayList<>(List.of(title, subtitle));
        if (laserClient) {
            sdkDirectory.setText(config.get(ConfigKeys.LASER_SDK_DIRECTORY));
            sdkDirectory.setPromptText("Ezcad2 SDK 运行目录");
            sdkDirectory.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(sdkDirectory, Priority.ALWAYS);
            Button browse = new Button("选择目录");
            browse.setOnAction(event -> chooseDirectory());
            rows.add(new HBox(8, sdkDirectory, browse));
        }

        markTimeout.setText(config.get(ConfigKeys.LASER_MARK_TIMEOUT_MS));
        markTimeout.setPrefWidth(180);
        HBox timeout = new HBox(8, new Label("打标等待上限"),
                NumericStepper.attach(markTimeout, 1, 3600000, 1000, true, () -> { }), new Label("ms"));
        timeout.setAlignment(Pos.CENTER_LEFT);
        rows.add(timeout);

        if (laserClient) {
            serverHost.setText(config.get(ConfigKeys.LASER_SERVER_HOST));
            serverHost.setPromptText("0.0.0.0");
            serverHost.setPrefColumnCount(14);
            serverPort.setText(config.get(ConfigKeys.LASER_SERVER_PORT));
            serverPort.setPrefColumnCount(7);
            HBox listen = new HBox(8, new Label("HTTP 监听地址"), serverHost,
                    new Label("端口"), serverPort);
            listen.setAlignment(Pos.CENTER_LEFT);
            Label listenHint = new Label("允许另一台上位机远程调用时，监听地址使用 0.0.0.0；监听设置保存后重启软件生效");
            listenHint.getStyleClass().add("hint");
            listenHint.setWrapText(true);
            rows.add(listen);
            rows.add(listenHint);
            WindowsStartupControl.build(true, banner, uiLog).ifPresent(rows::add);
        } else {
            remoteUrl.setText(config.get(ConfigKeys.LASER_REMOTE_URL));
            remoteUrl.setPromptText("上位机远程激光地址，例如 http://192.168.1.20:8023");
            remoteUrl.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(remoteUrl, Priority.ALWAYS);
            rows.add(new HBox(8, new Label("远程激光地址"), remoteUrl));
        }

        Button save = new Button("保存打标设置");
        save.getStyleClass().add("btn-primary");
        save.setOnAction(event -> save());
        rows.add(save);
        rows.add(banner.node());
        VBox root = new VBox(12);
        root.getChildren().addAll(rows);
        root.getStyleClass().add("card");
        return root;
    }

    private void chooseDirectory() {
        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle("选择 Ezcad2 SDK 运行目录");
        String current = sdkDirectory.getText().trim();
        try {
            if (!current.isEmpty() && Files.isDirectory(Path.of(current))) {
                chooser.setInitialDirectory(Path.of(current).toFile());
            }
        } catch (Exception e) {
            banner.fail("SDK 目录路径无效，请重新选择");
        }
        var selected = chooser.showDialog(sdkDirectory.getScene().getWindow());
        if (selected != null) {
            sdkDirectory.setText(selected.getAbsolutePath());
        }
    }

    private void save() {
        try {
            int timeout = Integer.parseInt(markTimeout.getText().trim());
            if (timeout <= 0) {
                throw new IllegalArgumentException("打标等待上限必须为正整数");
            }
            Map<String, String> values = new LinkedHashMap<>();
            values.put(ConfigKeys.LASER_MARK_TIMEOUT_MS, Integer.toString(timeout));
            if (laserClient) {
                String directory = sdkDirectory.getText().trim();
                if (!directory.isEmpty() && !Files.isRegularFile(Path.of(directory, "MarkEzd.dll"))) {
                    throw new IllegalArgumentException("所选目录缺少 MarkEzd.dll");
                }
                if (!directory.isEmpty() && !Files.isRegularFile(Path.of(directory, "EZCAD.CFG"))) {
                    throw new IllegalArgumentException("所选目录缺少 EZCAD.CFG");
                }
                values.put(ConfigKeys.LASER_SDK_DIRECTORY, directory);
                String host = serverHost.getText().trim();
                if (host.isEmpty()) {
                    throw new IllegalArgumentException("HTTP 监听地址不能为空");
                }
                int port = integer(serverPort.getText(), "HTTP 监听端口", 1, 65535);
                values.put(ConfigKeys.LASER_SERVER_HOST, host);
                values.put(ConfigKeys.LASER_SERVER_PORT, Integer.toString(port));
            } else {
                String remote = remoteUrl.getText().trim();
                if (!remote.startsWith("http://") && !remote.startsWith("https://")) {
                    throw new IllegalArgumentException("远程激光地址必须以 http:// 或 https:// 开头");
                }
                values.put(ConfigKeys.LASER_REMOTE_URL, remote);
            }
            config.saveAll(values);
            banner.success("打标设置已保存");
            uiLog.info("激光打标设置已保存");
        } catch (Exception e) {
            banner.fail(e.getMessage());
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
}
