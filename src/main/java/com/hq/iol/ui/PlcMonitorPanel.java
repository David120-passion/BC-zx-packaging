package com.hq.iol.ui;

import com.hq.iol.service.PlcService;
import javafx.application.Platform;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.collections.FXCollections;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.cell.TextFieldTableCell;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
public class PlcMonitorPanel {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final PlcService plc;
    private final UiLogService uiLog;
    private final TableView<MonitorPoint> table = new TableView<>();
    private final TextField writeAddress = new TextField("100");
    private final TextField writeValue = new TextField("0");
    private final Label status = new Label("未启动监控；双击原始值并回车可直接写入 PLC");
    private final AtomicBoolean writing = new AtomicBoolean();
    private ScheduledExecutorService executor;

    public PlcMonitorPanel(PlcService plc, UiLogService uiLog) {
        this.plc = plc;
        this.uiLog = uiLog;
    }

    public Parent build() {
        Label title = new Label("PLC 数据监控");
        title.getStyleClass().add("card-title");
        Label subtitle = new Label("MW100–MW119、MW200–MW219 · 每秒刷新 · 双击原始值，输入 0–65535 后回车直接写入");
        subtitle.getStyleClass().add("hint");

        TableColumn<MonitorPoint, String> address = new TableColumn<>("点位");
        address.setCellValueFactory(data -> data.getValue().address);
        address.setPrefWidth(110);
        TableColumn<MonitorPoint, String> raw = new TableColumn<>("原始值（双击写入）");
        raw.setCellValueFactory(data -> data.getValue().rawValueProperty());
        raw.setCellFactory(TextFieldTableCell.forTableColumn());
        raw.setOnEditCommit(event -> writeValue(event.getRowValue(), event.getNewValue()));
        raw.setPrefWidth(180);
        raw.setEditable(true);
        table.setEditable(true);
        TableColumn<MonitorPoint, String> meaning = new TableColumn<>("含义 / 换算值");
        meaning.setCellValueFactory(data -> data.getValue().meaning);
        meaning.setPrefWidth(520);
        table.getColumns().setAll(address, raw, meaning);
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        VBox.setVgrow(table, Priority.ALWAYS);
        table.setMinHeight(500);

        Button start = new Button("开始监控");
        start.getStyleClass().add("btn-primary");
        start.setOnAction(event -> startMonitoring());
        Button once = new Button("单次刷新");
        once.setOnAction(event -> refreshInBackground());
        Button stop = new Button("停止监控");
        stop.setOnAction(event -> stopMonitoring());
        HBox actions = new HBox(10, start, once, stop);
        writeAddress.setPrefColumnCount(7);
        writeValue.setPrefColumnCount(10);
        Button write = new Button("写入寄存器");
        write.getStyleClass().add("btn-primary");
        write.setOnAction(event -> writeAddressValue());
        HBox writeActions = new HBox(10, new Label("MW"), writeAddress, new Label("十进制值"), writeValue, write);
        status.getStyleClass().add("hint");
        status.setWrapText(true);

        VBox content = new VBox(12, title, subtitle, actions, writeActions, status, table);
        content.getStyleClass().add("page-content");
        ScrollPane scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        return scroll;
    }

    public void startMonitoring() {
        if (executor != null) {
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "plc-monitor-poller");
            thread.setDaemon(true);
            return thread;
        });
        executor.scheduleWithFixedDelay(this::refresh, 0, 1000, TimeUnit.MILLISECONDS);
    }

    public void stopMonitoring() {
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
        Platform.runLater(() -> status.setText("监控已停止；仍可单次刷新或直接写值"));
    }

    private void refreshInBackground() {
        Thread thread = new Thread(this::refresh, "plc-monitor-refresh");
        thread.setDaemon(true);
        thread.start();
    }

    private void refresh() {
        try {
            List<MonitorPoint> points = readAll(plc);
            Platform.runLater(() -> {
                if (table.getEditingCell() == null) {
                    table.getItems().setAll(points);
                    status.setText("最后更新：" + LocalDateTime.now().format(TIME) + " · 双击原始值可写入");
                }
            });
        } catch (Exception e) {
            String message = e.getMessage() == null ? e.toString() : e.getMessage();
            Platform.runLater(() -> status.setText("读取失败：" + message));
            uiLog.error("PLC 监控读取失败: " + message);
        }
    }

    void writeAddressValue() {
        final int address;
        try {
            address = registerValue(writeAddress.getText());
        } catch (IllegalArgumentException e) {
            status.setText("写入失败：MW 地址必须在 0–65535 之间");
            return;
        }
        writeValue(new MonitorPoint(address, 0, ""), writeValue.getText());
    }

    void writeValue(MonitorPoint point, String text) {
        final int value;
        try {
            value = registerValue(text);
        } catch (IllegalArgumentException e) {
            status.setText("写入失败：" + e.getMessage());
            table.refresh();
            return;
        }
        if (!writing.compareAndSet(false, true)) {
            status.setText("上一条写入尚未完成，请稍候");
            table.refresh();
            return;
        }
        int address = point.registerAddress();
        status.setText("正在写入 MW" + address + "=" + value + "…");
        Thread thread = new Thread(() -> {
            try {
                plc.writeSingleRegister(address, value);
                Platform.runLater(() -> {
                    point.rawValue.set(Integer.toString(value));
                    if (address < 212 || address > 217) {
                        point.meaning.set(describe(address, value));
                    }
                    table.refresh();
                    status.setText("写入成功：MW" + address + "=" + value);
                });
                uiLog.info("PLC 监控写入成功: MW" + address + "=" + value);
            } catch (Exception e) {
                String message = e.getMessage() == null ? e.toString() : e.getMessage();
                Platform.runLater(() -> {
                    table.refresh();
                    status.setText("写入失败：MW" + address + " · " + message);
                });
                uiLog.error("PLC 监控写入失败: MW" + address + " · " + message);
            } finally {
                writing.set(false);
            }
        }, "plc-monitor-write");
        thread.setDaemon(true);
        thread.start();
    }

    static int registerValue(String text) {
        final int value;
        try {
            value = Integer.parseInt(text == null ? "" : text.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("寄存器值必须为 0–65535 的整数");
        }
        if (value < 0 || value > 65535) {
            throw new IllegalArgumentException("寄存器值必须在 0–65535 之间");
        }
        return value;
    }

    static List<MonitorPoint> readAll(PlcService plc) throws Exception {
        int[] commands = plc.readHoldingRegisters(100, 20);
        int[] results = plc.readHoldingRegisters(200, 20);
        List<MonitorPoint> points = new ArrayList<>(49);
        for (int i = 0; i < commands.length; i++) {
            int address = 100 + i;
            points.add(new MonitorPoint(address, commands[i], describe(address, commands[i])));
        }
        for (int i = 0; i < results.length; i++) {
            int address = 200 + i;
            int value = results[i];
            String meaning = switch (address) {
                case 212, 214, 216 -> weight((address - 212) / 2 + 1, value, results[i + 1]);
                case 213, 215, 217 -> "电子秤 " + ((address - 213) / 2 + 1) + " 重量高字";
                default -> describe(address, value);
            };
            points.add(new MonitorPoint(address, value, meaning));
        }
        return points;
    }

    private static String describe(int address, int value) {
        return switch (address) {
            case 100 -> "切换配方：" + recipe(value);
            case 101, 102, 103 -> "电子秤 " + (address - 100) + " 命令：" + scaleCommand(value);
            case 104 -> "激光打标命令：" + laserCommand(value);
            case 105 -> "标签打印命令：" + (value == 1 ? "打印" : "无");
            case 106 -> "刷新序列号命令：" + (value == 1 ? "刷新" : "无");
            case 107 -> "视觉结果：" + visualResult(value);
            case 108, 109, 110, 111 -> "更新序列号 ULINT 第 " + (address - 107) + " 字";
            case 116 -> "植入器完工命令：" + (value == 1 ? "结束订单" : "无");
            case 112, 113, 114, 115 -> "视觉结果序列号 ULINT 第 " + (address - 111) + " 字";
            case 200 -> "通讯心跳";
            case 201 -> "当前配方：" + recipe(value);
            case 202, 203, 204 -> "电子秤 " + (address - 201) + " 状态：" + scaleStatus(value);
            case 205 -> "MES 写入结果：" + (value == 1 ? "成功" : value == 2 ? "失败" : "默认/未写入");
            case 206, 207 -> "保留点位";
            case 208 -> "激光打标结果：" + laserResult(value);
            case 209 -> "标签打印结果：" + printResult(value);
            case 210 -> "刷新结果：" + refreshResult(value);
            case 218 -> "植入器完工结果：" + (value == 1 ? "成功" : value == 2 ? "失败" : "等待");
            default -> address >= 107 && address <= 119 || address >= 211 ? "保留点位" : "状态值";
        };
    }

    private static String recipe(int value) {
        return switch (value) {
            case 0 -> "未设置";
            case 1 -> "植入器";
            case 2 -> "PCA81";
            case 3 -> "L-312";
            case 4 -> "L-313";
            default -> "未知配方 " + value;
        };
    }

    private static String scaleCommand(int value) {
        return switch (value) {
            case 0 -> "无";
            case 1 -> "置零";
            case 2 -> "读取重量";
            default -> "未知命令 " + value;
        };
    }

    private static String laserCommand(int value) {
        return switch (value) {
            case 0 -> "无";
            case 1 -> "正面打标";
            case 2 -> "侧面打标";
            default -> "未知命令 " + value;
        };
    }

    private static String scaleStatus(int value) {
        return switch (value) {
            case 0 -> "默认/未执行";
            case 1 -> "清零成功";
            case 2 -> "读取成功";
            default -> "未知状态 " + value;
        };
    }

    private static String laserResult(int value) {
        return switch (value) {
            case 0 -> "默认/未完成";
            case 1 -> "正面打标完成";
            case 2 -> "侧面打标完成";
            default -> "未知结果 " + value;
        };
    }

    private static String printResult(int value) {
        return switch (value) {
            case 0 -> "默认/未完成";
            case 1 -> "标签打印完成";
            case 2 -> "故障报警";
            case 3 -> "缺碳带";
            case 4 -> "缺标签";
            case 5 -> "打印机空闲";
            default -> "未知结果 " + value;
        };
    }

    private static String refreshResult(int value) {
        return switch (value) {
            case 0 -> "默认/未刷新";
            case 1 -> "刷新成功";
            case 2 -> "数据 NG";
            case 3 -> "刷新失败";
            default -> "未知结果 " + value;
        };
    }

    private static String visualResult(int value) {
        if (value == 100) {
            return "全部合格";
        }
        if (value >= 1 && value <= 9) {
            return "NG，DefectCode=" + value;
        }
        return value == 0 ? "默认/无结果" : "未知结果 " + value;
    }

    private static String weight(int scale, int lowWord, int highWord) {
        float value = Float.intBitsToFloat((highWord << 16) | lowWord);
        return String.format(java.util.Locale.ROOT, "电子秤 %d 当前值：%.2f g（REAL 低字）", scale, value);
    }

    static final class MonitorPoint {
        private final int registerAddress;
        private final StringProperty address;
        private final StringProperty rawValue;
        private final StringProperty meaning;

        MonitorPoint(int address, int value, String meaning) {
            this.registerAddress = address;
            this.address = new SimpleStringProperty("MW" + address);
            this.rawValue = new SimpleStringProperty(Integer.toString(value));
            this.meaning = new SimpleStringProperty(meaning);
        }

        int registerAddress() {
            return registerAddress;
        }

        String addressText() {
            return address.get();
        }

        StringProperty rawValueProperty() {
            return rawValue;
        }

        String rawValueText() {
            return rawValue.get();
        }

        String meaningText() {
            return meaning.get();
        }
    }
}
