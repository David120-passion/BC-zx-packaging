package com.hq.iol.ui;

import com.hq.iol.config.ConfigKeys;
import com.hq.iol.config.ConfigService;
import com.hq.iol.device.laser.EzdDynamicParameters;
import com.hq.iol.device.laser.EzdDynamicParameters.Binding;
import com.hq.iol.device.laser.EzdDynamicParameters.CodeExpression;
import com.hq.iol.device.laser.EzdTemplateFiles;
import com.hq.iol.device.laser.LaserEntity;
import com.hq.iol.service.LaserService;
import com.hq.iol.service.VariableService;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.binding.Bindings;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.scene.Parent;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

@Component
public class EzdLaserPanel {

    private final LaserService laser;
    private final ConfigService config;
    private final VariableService variables;
    private final UiLogService uiLog;

    public EzdLaserPanel(LaserService laser, ConfigService config, VariableService variables, UiLogService uiLog) {
        this.laser = laser;
        this.config = config;
        this.variables = variables;
        this.uiLog = uiLog;
    }

    public Parent build(boolean laserClient) {
        var directory = new TextField(config.get(ConfigKeys.LASER_EZD_DIRECTORY));
        directory.setPromptText("存放 EZD 模板的文件夹");
        directory.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(directory, Priority.ALWAYS);
        var chooseFolder = new Button("选择 EZD 文件夹");
        var refresh = new Button("重新加载");
        var folderRow = new HBox(8, directory, chooseFolder, refresh);

        var template = new ComboBox<String>();
        template.setPromptText("请选择 EZD 文件");
        template.setEditable(!laserClient);
        template.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(template, Priority.ALWAYS);
        var load = new Button("读取 EZD 对象");
        var templateRow = new HBox(8, template, load);

        var fields = new LinkedHashMap<String, TextField>();
        var grid = new GridPane();
        grid.setVgap(8);
        grid.setHgap(12);
        var fieldScroll = new ScrollPane(grid);
        fieldScroll.setFitToWidth(true);
        VBox.setVgrow(fieldScroll, Priority.ALWAYS);
        var fieldPane = new VBox(12, new Label("本次打标参数"), fieldScroll);
        fieldPane.setPadding(new Insets(12));

        var table = new TableView<LaserEntity>();
        var rules = new SimpleObjectProperty<Map<String, CodeExpression>>(Map.of());
        table.setPlaceholder(new Label("读取 EZD 对象后显示对象名称及内容"));
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        var nameColumn = new TableColumn<LaserEntity, String>("EZCAD 对象名");
        nameColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().name()));
        var bindingColumn = new TableColumn<LaserEntity, String>("动态变量");
        bindingColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(
                bindingLabel(cell.getValue(), rules.get())));
        var contentColumn = new TableColumn<LaserEntity, String>("当前内容");
        contentColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().text() == null ? ""
                : cell.getValue().text().replace("\u001d", "␝")));
        table.getColumns().add(nameColumn);
        table.getColumns().add(bindingColumn);
        table.getColumns().add(contentColumn);
        var editCode = new Button("编辑码表达式");
        var removeCode = new Button("移除失效表达式");
        editCode.setId("edit-ezd-code-expressions");
        var tableHeader = new HBox(8, new Label("模板对象"));
        if (laserClient) tableHeader.getChildren().addAll(editCode, removeCode);
        var tablePane = new VBox(8, tableHeader, table);
        tablePane.setPadding(new Insets(12));
        VBox.setVgrow(table, Priority.ALWAYS);
        var split = new SplitPane(fieldPane, tablePane);
        split.setDividerPositions(0.38);
        VBox.setVgrow(split, Priority.ALWAYS);

        var verify = new Button("验证参数（不出光）");
        var redLight = new Button("红光定位");
        var mark = new Button("开始打标");
        var stop = new Button("停止打标");
        var working = new SimpleBooleanProperty(false);
        var outputActive = new SimpleBooleanProperty(false);
        var stopPending = new SimpleBooleanProperty(false);
        var noTemplate = template.valueProperty().isNull();
        var loaded = new SimpleBooleanProperty(false);
        directory.disableProperty().bind(working);
        chooseFolder.disableProperty().bind(working);
        refresh.disableProperty().bind(working);
        template.disableProperty().bind(working);
        load.disableProperty().bind(laserClient ? working.or(noTemplate) : working);
        verify.disableProperty().bind(working.or(loaded.not()));
        redLight.disableProperty().bind(working.or(loaded.not()));
        mark.disableProperty().bind(working.or(loaded.not()));
        grid.disableProperty().bind(working);
        stop.disableProperty().bind(outputActive.not().or(stopPending));
        var removeInvalidRule = Bindings.createBooleanBinding(
                () -> {
                    LaserEntity object = table.getSelectionModel().getSelectedItem();
                    return object != null && !object.isText() && rules.get().containsKey(object.name());
                }, table.getSelectionModel().selectedItemProperty(), rules);
        var hasEditableCodes = Bindings.createBooleanBinding(
                () -> table.getItems().stream().anyMatch(EzdLaserPanel::isEditableCode), table.getItems());
        editCode.visibleProperty().bind(loaded.and(hasEditableCodes));
        editCode.managedProperty().bind(editCode.visibleProperty());
        editCode.disableProperty().bind(working);
        removeCode.visibleProperty().bind(loaded.and(removeInvalidRule));
        removeCode.managedProperty().bind(removeCode.visibleProperty());
        removeCode.disableProperty().bind(working);
        editCode.setTooltip(new javafx.scene.control.Tooltip("可编辑 udiCode、udiCode_1、udiCode_2 等条码文本对象"));
        Consumer<Boolean> busy = working::set;
        Consumer<Boolean> outputBusy = active -> {
            working.set(active);
            outputActive.set(active);
        };
        var banner = new ResultBanner();

        Runnable clear = () -> {
            loaded.set(false);
            rules.set(Map.of());
            table.getItems().clear();
            fields.clear();
            grid.getChildren().clear();
        };
        Runnable inspect = () -> {
            clear.run();
            String selected = template.getValue();
            if (selected == null || selected.isBlank()) return;
            run(() -> {
                var entities = laser.inspectEzd(selected);
                var expressions = laserClient ? laser.ezdExpressions(selected) : Map.<String, CodeExpression>of();
                return new LoadedObjects(entities, expressions);
            }, "正在读取 EZD…", "已读取模板", banner, busy, result -> {
                rules.set(result.expressions());
                showObjects(table, grid, fields, result);
                loaded.set(true);
            });
        };
        removeCode.setOnAction(event -> {
            String selected = template.getValue();
            LaserEntity object = table.getSelectionModel().getSelectedItem();
            var remove = new Alert(Alert.AlertType.CONFIRMATION,
                    "对象「" + object.name() + "」已不存在或无法更新。移除此对象的码表达式？",
                    ButtonType.OK, ButtonType.CANCEL);
            remove.initOwner(removeCode.getScene().getWindow());
            if (remove.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK) {
                run(() -> {
                    laser.saveEzdExpression(selected, object, null);
                    return null;
                }, "正在移除失效表达式…", "失效表达式已移除", banner, busy, ignored -> inspect.run());
            }
        });
        editCode.setOnAction(event -> {
            String selected = template.getValue();
            var entities = table.getItems().stream().filter(entity -> entity.order() >= 0).toList();
            var objects = entities.stream().filter(EzdLaserPanel::isEditableCode).toList();
            if (objects.isEmpty()) return;
            var dialog = new EzdCodeExpressionDialog(editCode.getScene(), objects, rules.get(), snapshot(fields));
            dialog.showAndWait().filter(changes -> !changes.isEmpty()).ifPresent(changes -> {
                run(() -> new LoadedObjects(entities, laser.saveEzdExpressions(selected, changes)),
                        "正在保存码表达式…", "码表达式已保存", banner, busy, result -> {
                    rules.set(result.expressions());
                    showObjects(table, grid, fields, result);
                });
            });
        });
        template.valueProperty().addListener((obs, previous, selected) -> {
            if (!working.get()) inspect.run();
        });
        if (!laserClient) {
            template.getEditor().textProperty().addListener((obs, before, after) -> {
                if (!java.util.Objects.equals(after, template.getValue())) loaded.set(false);
            });
        }

        Consumer<Path> loadFolder = path -> run(() -> {
            List<String> names = laser.listEzdTemplates(path);
            Path normalized = path.toAbsolutePath().normalize();
            config.saveAll(Map.of(ConfigKeys.LASER_EZD_DIRECTORY, normalized.toString()));
            return names;
        }, "正在加载 EZD 文件夹…", "EZD 文件夹加载完成", banner, busy, names -> {
            directory.setText(path.toAbsolutePath().normalize().toString());
            template.getSelectionModel().clearSelection();
            template.getItems().setAll(names);
            if (!names.isEmpty()) template.getSelectionModel().selectFirst();
            else banner.fail("未找到符合 R<配方号>-<名称>-正面/侧面.ezd 命名的文件");
        });

        chooseFolder.setOnAction(event -> {
            var picker = new DirectoryChooser();
            picker.setTitle("选择 EZD 模板文件夹");
            var initial = initialDirectory(directory.getText());
            if (initial != null) picker.setInitialDirectory(initial);
            try {
                var selected = picker.showDialog(chooseFolder.getScene().getWindow());
                if (selected != null) loadFolder.accept(selected.toPath());
            } catch (Exception e) {
                String message = e.getMessage() == null ? e.toString() : e.getMessage();
                banner.fail("无法打开 EZD 文件夹选择框：" + message);
                uiLog.error("无法打开 EZD 文件夹选择框: " + message);
            }
        });
        refresh.setOnAction(event -> {
            if (directory.getText().isBlank()) {
                banner.fail("请先选择 EZD 文件夹");
                return;
            }
            loadFolder.accept(Path.of(directory.getText()));
        });
        load.setOnAction(event -> {
            if (!laserClient && !java.util.Objects.equals(template.getValue(), template.getEditor().getText())) {
                template.setValue(template.getEditor().getText());
            } else {
                inspect.run();
            }
        });
        verify.setOnAction(event -> {
            String selected = template.getValue();
            Map<String, String> snapshot = snapshot(fields);
            run(() -> laser.verifyEzd(selected, snapshot), "正在写入并读回参数…", "动态参数读回一致", banner, busy,
                    entities -> table.getItems().setAll(entities));
        });
        redLight.setOnAction(event -> {
            String selected = template.getValue();
            Map<String, String> snapshot = snapshot(fields);
            run(() -> {
                laser.redLightEzd(selected, snapshot);
                return null;
            }, "正在红光定位…", "红光定位结束", banner, outputBusy, ignored -> { });
        });
        mark.setOnAction(event -> {
            String selected = template.getValue();
            var confirmation = new Alert(Alert.AlertType.CONFIRMATION, "确认打标\n" + selected,
                    ButtonType.OK, ButtonType.CANCEL);
            confirmation.initOwner(template.getScene().getWindow());
            if (confirmation.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) return;
            Map<String, String> snapshot = snapshot(fields);
            run(() -> {
                laser.markEzd(selected, snapshot);
                return selected;
            }, "正在打标…", "EZD 打标完成", banner, outputBusy,
                    name -> uiLog.info("EZD 打标完成 " + name));
        });
        stop.setOnAction(event -> run(() -> {
            laser.stopMarking();
            return null;
        }, "正在请求停止…", "已发送停止指令", banner, stopPending::set, ignored -> { }));

        var root = new VBox(12, templateRow, new HBox(8, verify, redLight, mark, stop), banner.node(), split);
        root.setPadding(new Insets(12));
        if (laserClient) {
            root.getChildren().addFirst(folderRow);
            if (!directory.getText().isBlank()) loadFolder.accept(Path.of(directory.getText()));
        } else {
            template.getItems().setAll(EzdTemplateFiles.bundledTemplateNames());
            String last = config.get(ConfigKeys.LASER_TEMPLATE);
            if (last != null && !last.isBlank()) template.setValue(last);
        }
        return root;
    }

    private static boolean isEditableCode(LaserEntity object) {
        return object.isText() && EzdDynamicParameters.isUdiCodeObject(object.name());
    }

    static java.io.File initialDirectory(String text) {
        if (text == null) return null;
        String value = text.trim();
        if (value.isEmpty()) return null;
        try {
            Path current = Path.of(value).toAbsolutePath().normalize();
            return Files.isDirectory(current) ? current.toFile() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static Map<String, String> snapshot(Map<String, TextField> fields) {
        Map<String, String> values = new LinkedHashMap<>();
        fields.forEach((key, field) -> values.put(key, field.getText()));
        return values;
    }

    private void showObjects(TableView<LaserEntity> table, GridPane grid, Map<String, TextField> fields,
                             LoadedObjects result) {
        table.getItems().setAll(result.entities());
        Map<String, CodeExpression> available = new LinkedHashMap<>();
        result.expressions().forEach((name, rule) -> {
            if (EzdDynamicParameters.isTextVariable(name)) return;
            var object = result.entities().stream().filter(entity -> entity.name().equals(name)).findFirst();
            if (object.isEmpty()) table.getItems().add(new LaserEntity(name, null, -1));
            else if (object.get().isText()) available.put(name, rule);
        });
        table.refresh();
        showParameters(grid, fields, EzdDynamicParameters.discover(result.entities(), available));
    }

    private void showParameters(GridPane grid, Map<String, TextField> fields, Map<String, Binding> bindings) {
        Map<String, String> entered = snapshot(fields);
        fields.clear();
        grid.getChildren().clear();
        for (String key : EzdDynamicParameters.requiredVariables(bindings)) {
            String configured = config.get(ConfigKeys.LASER_VARIABLE_DEFAULT_PREFIX + key);
            String fallback = configured != null ? configured : variables.get(key).orElse("");
            TextField field = new TextField(entered.getOrDefault(key, fallback));
            field.setPromptText(key.endsWith("Date") ? "yyyy-MM-dd" : key);
            grid.addRow(fields.size(), new Label(variableLabel(key)), field);
            fields.put(key, field);
        }
        if (fields.isEmpty()) grid.add(new Label("此模板无需录入动态参数"), 0, 0);
    }

    private static String bindingLabel(LaserEntity object, Map<String, CodeExpression> expressions) {
        var binding = EzdDynamicParameters.binding(object.name());
        if (binding != null && !binding.isGs1()) return String.join(", ", binding.keys());
        CodeExpression expression = expressions.get(object.name());
        if (expression != null && !object.isText()) return "表达式失效";
        if (expression != null) return expression.keys().isEmpty() ? "固定码" : String.join(", ", expression.keys());
        return binding == null ? "" : String.join(", ", binding.keys());
    }

    static String variableLabel(String key) {
        return switch (key) {
            case "diNo" -> "UDI-DI";
            case "serialNo" -> "序列号";
            case "productionDate" -> "生产日期";
            case "expiryDate" -> "有效期";
            case "power" -> "度数";
            case "lotNo" -> "生产批号";
            default -> key;
        };
    }

    private record LoadedObjects(List<LaserEntity> entities, Map<String, CodeExpression> expressions) {}

    private <T> void run(Callable<T> action, String working, String completed, ResultBanner banner,
                         Consumer<Boolean> busy, Consumer<T> onSuccess) {
        busy.accept(true);
        banner.running(working);
        Task<T> task = new Task<>() {
            @Override
            protected T call() throws Exception {
                return action.call();
            }
        };
        task.setOnSucceeded(event -> {
            busy.accept(false);
            banner.success(completed);
            onSuccess.accept(task.getValue());
        });
        task.setOnFailed(event -> {
            busy.accept(false);
            Throwable failure = task.getException();
            String message = failure.getMessage() == null ? failure.toString() : failure.getMessage();
            banner.fail(message);
            uiLog.error(message);
        });
        Thread worker = new Thread(task, "ezd-panel");
        worker.setDaemon(true);
        worker.start();
    }
}

