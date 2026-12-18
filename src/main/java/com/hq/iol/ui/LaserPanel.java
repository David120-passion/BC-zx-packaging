package com.hq.iol.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hq.iol.config.ConfigKeys;
import com.hq.iol.config.ConfigService;
import com.hq.iol.label.LabelTemplate;
import com.hq.iol.label.TemplateRepository;
import com.hq.iol.label.VariableSupport;
import com.hq.iol.device.laser.LaserAreaPreview;
import com.hq.iol.device.laser.LaserDesignCompiler;
import com.hq.iol.device.laser.LaserDesignTransformer;
import com.hq.iol.device.laser.LaserTransform;
import com.hq.iol.device.laser.LaserTransformSettings;
import com.hq.iol.device.laser.LaserProcessSettings;
import com.hq.iol.service.LaserService;
import com.hq.iol.service.VariableService;
import javafx.application.Platform;
import javafx.embed.swing.SwingFXUtils;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.geometry.Pos;
import javafx.scene.Parent;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.control.ListCell;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Component
public class LaserPanel {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final LaserService laserService;
    private final ConfigService config;
    private final UiLogService uiLog;
    private final TemplateRepository templates;
    private final VariableService variableService;
    private final ComboBox<LabelTemplate> templateBox = new ComboBox<>();
    private final CheckBox testMode = new CheckBox("测试模式（不出光）");
    private final GridPane variableGrid = new GridPane();
    private final Map<String, TextField> variableFields = new LinkedHashMap<>();
    private final Label emptyVariables = new Label();
    private final ResultBanner banner = new ResultBanner();
    private final Label templateSummary = new Label("请选择打标模板");
    private final Label sdkPathValue = new Label();
    private final BooleanProperty busy = new SimpleBooleanProperty(false);
    private final BooleanProperty loaded = new SimpleBooleanProperty(false);
    private final BooleanProperty marking = new SimpleBooleanProperty(false);
    private final BooleanProperty redLighting = new SimpleBooleanProperty(false);
    private final TextField offsetX = new TextField("0.0");
    private final TextField offsetY = new TextField("0.0");
    private final TextField rotation = new TextField("0.0");
    private final TextField widthScale = new TextField("100.0");
    private final TextField heightScale = new TextField("100.0");
    private final CheckBox globalTransform = new CheckBox("全局默认");
    private final ComboBox<String> matrixHatchLine = new ComboBox<>();
    private final BooleanProperty hasGs1Matrix = new SimpleBooleanProperty();
    private static final String DEFAULT_HATCH = "沿用默认";

    public LaserPanel(LaserService laserService, ConfigService config, UiLogService uiLog,
                      @Qualifier("laserTemplateRepository") TemplateRepository templates,
                      VariableService variableService) {
        this.laserService = laserService;
        this.config = config;
        this.uiLog = uiLog;
        this.templates = templates;
        this.variableService = variableService;
    }

    public Parent build() {
        testMode.setSelected(true);
        testMode.disableProperty().bind(busy);
        templateBox.setCellFactory(view -> templateCell());
        templateBox.setButtonCell(templateCell());
        templateBox.setMaxWidth(Double.MAX_VALUE);
        templateBox.setPromptText("请选择打标模板");
        templateBox.disableProperty().bind(busy);
        templateBox.valueProperty().addListener((obs, oldValue, selected) -> showTemplate(selected));

        Button refresh = new Button("刷新模板");
        refresh.disableProperty().bind(busy);
        refresh.setOnAction(event -> loadTemplates());
        HBox selection = new HBox(8, templateBox, refresh);
        HBox.setHgrow(templateBox, Priority.ALWAYS);

        variableGrid.setHgap(12);
        variableGrid.setVgap(10);
        emptyVariables.getStyleClass().add("hint");
        ScrollPane variableScroll = new ScrollPane(new VBox(12, variableGrid, emptyVariables));
        variableScroll.setFitToWidth(true);
        variableScroll.getStyleClass().add("config-scroll");
        variableScroll.setMinHeight(180);
        VBox.setVgrow(variableScroll, Priority.ALWAYS);
        templateSummary.getStyleClass().add("hint");
        templateSummary.setWrapText(true);
        Button saveVariableDefaults = new Button("保存变量默认值");
        saveVariableDefaults.disableProperty().bind(busy);
        saveVariableDefaults.setOnAction(event -> saveVariableDefaults());
        VBox templateCard = card("打标模板", "变量已提供默认值，可修改后保存为默认值");
        templateCard.getChildren().addAll(selection, templateSummary, variableScroll, saveVariableDefaults);
        HBox.setHgrow(templateCard, Priority.ALWAYS);
        VBox.setVgrow(templateCard, Priority.ALWAYS);

        Button mark = new Button("开始打标");
        mark.getStyleClass().add("btn-primary");
        mark.setMaxWidth(Double.MAX_VALUE);
        mark.disableProperty().bind(busy.or(loaded.not()));
        mark.setOnAction(event -> mark());
        Button sdkPreview = new Button("生成预览图");
        sdkPreview.setMaxWidth(Double.MAX_VALUE);
        sdkPreview.disableProperty().bind(busy.or(marking).or(loaded.not()));
        sdkPreview.setOnAction(event -> previewSdkImage());
        Button redLight = new Button("红光指示");
        redLight.setMaxWidth(Double.MAX_VALUE);
        redLight.disableProperty().bind(busy.or(loaded.not()));
        redLight.setOnAction(event -> redLight());
        Button stopRedLight = new Button("停止红光");
        stopRedLight.getStyleClass().add("btn-danger");
        stopRedLight.setMaxWidth(Double.MAX_VALUE);
        stopRedLight.disableProperty().bind(loaded.not().or(busy.and(marking.not())));
        stopRedLight.setOnAction(event -> stopMarking());
        Button stop = new Button("停止打标");
        stop.getStyleClass().add("btn-danger");
        stop.setMaxWidth(Double.MAX_VALUE);
        stop.disableProperty().bind(marking.not().or(redLighting));
        stop.setOnAction(event -> stopMarking());

        VBox actions = card("打标操作", "核对模板与变量后再开始打标");
        actions.setPrefWidth(300);
        actions.setMinWidth(260);
        Label safety = new Label("每次启动默认使用测试模式。真实打标需关闭测试模式并再次确认，请先完成现场安全检查。");
        safety.getStyleClass().add("hint");
        safety.setWrapText(true);
        sdkPathValue.getStyleClass().add("hint");
        sdkPathValue.setWrapText(true);
        actions.getChildren().addAll(sdkPreview, testMode, redLight, stopRedLight, mark, stop, createTransformControls(), safety, banner.node(),
                new Region(), new Label("SDK 目录"), sdkPathValue);

        ScrollPane actionScroll = new ScrollPane(actions);
        actionScroll.setFitToWidth(true);
        actionScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        actionScroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        actionScroll.setPannable(true);
        actionScroll.setPrefWidth(320);
        actionScroll.setMinWidth(280);
        HBox root = new HBox(14, templateCard, actionScroll);
        root.getStyleClass().add("page-content");
        root.sceneProperty().addListener((obs, oldScene, newScene) -> {
            if (newScene != null) {
                refreshSdkPath();
                if (!loaded.get()) {
                    loadTemplates();
                }
            }
        });
        refreshSdkPath();
        loadTemplates();
        return root;
    }

    private javafx.scene.control.TitledPane createTransformControls() {
        GridPane grid = new GridPane();
        grid.setHgap(6);
        grid.setVgap(6);
        offsetX.setPrefColumnCount(6);
        offsetY.setPrefColumnCount(6);
        widthScale.setPrefColumnCount(6);
        heightScale.setPrefColumnCount(6);
        widthScale.setPromptText("宽度缩放百分比");
        heightScale.setPromptText("高度缩放百分比");
        grid.addRow(0, new Label("X/mm"), offsetX);
        grid.addRow(1, new Label("Y/mm"), offsetY);
        grid.addRow(2, new Label("宽度/%"), widthScale);
        grid.addRow(3, new Label("高度/%"), heightScale);
        Button left = new Button("左");
        left.setOnAction(event -> adjust(offsetX, -0.5));
        Button right = new Button("右");
        right.setOnAction(event -> adjust(offsetX, 0.5));
        Button up = new Button("上");
        up.setOnAction(event -> adjust(offsetY, -0.5));
        Button down = new Button("下");
        down.setOnAction(event -> adjust(offsetY, 0.5));
        grid.add(left, 0, 4);
        grid.add(right, 1, 4);
        grid.add(up, 0, 5);
        grid.add(down, 1, 5);
        Button save = new Button("保存");
        save.setOnAction(event -> saveTransform());
        Button reset = new Button("清零");
        reset.setOnAction(event -> resetTransform());
        Button preview = new Button("对象预览");
        preview.setOnAction(event -> previewTransform());
        grid.add(save, 0, 6);
        grid.add(reset, 1, 6);
        grid.add(preview, 0, 7, 2, 1);
        grid.add(globalTransform, 0, 8, 2, 1);
        for (Button button : List.of(left, right, up, down, save, reset, preview)) {
            button.setMaxWidth(Double.MAX_VALUE);
            GridPane.setHgrow(button, Priority.ALWAYS);
        }
        ColumnConstraints first = new ColumnConstraints();
        first.setPercentWidth(50);
        first.setHgrow(Priority.ALWAYS);
        ColumnConstraints second = new ColumnConstraints();
        second.setPercentWidth(50);
        second.setHgrow(Priority.ALWAYS);
        grid.getColumnConstraints().addAll(first, second);
        Label hint = new Label("宽高按模板中心缩放，100% 为原始尺寸；位置步长 0.5 mm");
        hint.getStyleClass().add("hint");
        hint.setWrapText(true);
        matrixHatchLine.getItems().setAll(DEFAULT_HATCH, "0.02", "0.03", "0.05");
        matrixHatchLine.setValue(DEFAULT_HATCH);
        matrixHatchLine.setMaxWidth(Double.MAX_VALUE);
        matrixHatchLine.disableProperty().bind(busy.or(loaded.not()).or(hasGs1Matrix.not()));
        Button saveProcess = new Button("保存当前模板工艺");
        saveProcess.setMaxWidth(Double.MAX_VALUE);
        saveProcess.disableProperty().bind(busy.or(loaded.not()));
        saveProcess.setOnAction(event -> saveProcessSettings());
        GridPane processFields = new GridPane();
        processFields.setHgap(6);
        processFields.setVgap(6);
        processFields.addRow(0, new Label("GS1 填充线间距/mm"), matrixHatchLine);
        GridPane.setHgrow(matrixHatchLine, Priority.ALWAYS);
        javafx.scene.control.TitledPane pane = new javafx.scene.control.TitledPane("打标区域微调",
                new VBox(6, grid, hint, processFields, saveProcess));
        pane.setExpanded(false);
        return pane;
    }

    private void adjust(TextField field, double delta) {
        field.setText(format(number(field) + delta));
    }

    private void saveProcessSettings() {
        LabelTemplate template = templateBox.getValue();
        if (template == null) return;
        try {
            currentProcess().save(config, template.name());
            banner.success("当前模板工艺参数已保存");
        } catch (Exception e) {
            banner.fail(e.getMessage());
        }
    }

    private LaserProcessSettings currentProcess() {
        String spacing = matrixHatchLine.getValue();
        return new LaserProcessSettings(spacing == null || DEFAULT_HATCH.equals(spacing) ? null : Double.valueOf(spacing));
    }

    private double number(TextField field) {
        try {
            double value = Double.parseDouble(field.getText().trim());
            if (!Double.isFinite(value)) {
                throw new NumberFormatException();
            }
            return value;
        } catch (Exception e) {
            throw new IllegalArgumentException("偏移和角度必须为有效数字");
        }
    }

    private static String format(double value) {
        return String.format(Locale.ROOT, "%.2f", value);
    }

    private void saveTransform() {
        LabelTemplate template = templateBox.getValue();
        if (template == null) {
            banner.fail("请先选择打标模板");
            return;
        }
        try {
            LaserTransformSettings.save(config, template.name(), currentTransform(), globalTransform.isSelected());
            banner.success(globalTransform.isSelected() ? "全局打标区域参数已保存" : "当前模板区域参数已保存");
        } catch (Exception e) {
            banner.fail(e.getMessage());
        }
    }

    private LaserTransform currentTransform() {
        return new LaserTransform(number(offsetX), number(offsetY), number(rotation),
                number(widthScale) / 100, number(heightScale) / 100);
    }

    private void previewSdkImage() {
        LabelTemplate template = templateBox.getValue();
        if (template == null || !loaded.get() || busy.get() || marking.get()) {
            return;
        }
        LaserTransform transform;
        LaserProcessSettings process;
        Map<String, String> variables;
        try {
            transform = currentTransform();
            process = currentProcess();
            Map<String, String> values = new LinkedHashMap<>();
            variableFields.forEach((name, field) -> values.put(name, field.getText()));
            variables = variableService.withOverrides(values);
        } catch (Exception e) {
            banner.fail(e.getMessage());
            return;
        }
        busy.set(true);
        banner.running("正在生成 SDK 预览图。如出现 EZCAD 演示模式提示，请点击确定。");
        Thread thread = new Thread(() -> {
            try {
                byte[] png = laserService.previewDesignImage(template.designJson(), variables, transform, process);
                Image image = new Image(new ByteArrayInputStream(png));
                if (image.isError() || image.getWidth() <= 0) {
                    throw new IllegalStateException("SDK 返回的预览图无法读取", image.getException());
                }
                Platform.runLater(() -> {
                    busy.set(false);
                    showSdkImage(template.name(), image);
                });
            } catch (Exception e) {
                String message = "SDK 预览生成失败：" + (e.getMessage() == null ? e.toString() : e.getMessage());
                banner.fail(message);
                uiLog.error(message);
                Platform.runLater(() -> busy.set(false));
            }
        }, "laser-preview-worker");
        thread.setDaemon(true);
        thread.start();
    }

    private void showSdkImage(String templateName, Image image) {
        banner.success("SDK 预览图已生成");
        ImageView view = new ImageView(image);
        view.setFitWidth(700);
        view.setFitHeight(620);
        view.setPreserveRatio(true);
        ScrollPane scroll = new ScrollPane(view);
        scroll.setPannable(true);
        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.setTitle("激光 SDK 预览");
        alert.setHeaderText(templateName);
        if (templateBox.getScene() != null) {
            alert.initOwner(templateBox.getScene().getWindow());
        }
        alert.getDialogPane().setContent(scroll);
        alert.setResizable(true);
        alert.show();
    }

    private void resetTransform() {
        offsetX.setText("0.0");
        offsetY.setText("0.0");
        rotation.setText("0.0");
        widthScale.setText("100.0");
        heightScale.setText("100.0");
        saveTransform();
    }

    private void previewTransform() {
        LabelTemplate template = templateBox.getValue();
        if (template == null) {
            banner.fail("请先选择打标模板");
            return;
        }
        saveTransform();
        try {
            Map<String, String> values = new LinkedHashMap<>();
            variableFields.forEach((name, field) -> values.put(name, field.getText()));
            LaserTransform transform = LaserTransformSettings.load(config, template.name());
            var design = LaserDesignTransformer.apply(LaserDesignCompiler.compile(
                    template.designJson(), variableService.withOverrides(values)), transform);
            ImageView preview = new ImageView(SwingFXUtils.toFXImage(
                    LaserAreaPreview.render(design, transform), null));
            preview.setFitWidth(900);
            preview.setPreserveRatio(true);
            Alert alert = new Alert(Alert.AlertType.INFORMATION);
            alert.setTitle("实际旋转区域预览");
            alert.setHeaderText(template.name());
            alert.getDialogPane().setContent(preview);
            alert.showAndWait();
        } catch (Exception e) {
            banner.fail(e.getMessage());
        }
    }

    private void loadTemplates() {
        String selectedName = templateBox.getValue() == null
                ? config.get(ConfigKeys.LASER_TEMPLATE) : templateBox.getValue().name();
        try {
            List<LabelTemplate> items = templates.findAll();
            templateBox.getItems().setAll(items);
            items.stream().filter(item -> item.name().equals(selectedName)).findFirst()
                    .ifPresentOrElse(templateBox::setValue, () -> {
                        if (!items.isEmpty()) {
                            templateBox.getSelectionModel().selectFirst();
                        } else {
                            showTemplate(null);
                        }
                    });
        } catch (Exception e) {
            loaded.set(false);
            banner.fail("打标模板加载失败：" + e.getMessage());
        }
    }

    private void showTemplate(LabelTemplate template) {
        variableFields.clear();
        variableGrid.getChildren().clear();
        if (template == null) {
            loaded.set(false);
            templateSummary.setText("暂无打标模板，请先在“激光模板”中新建");
            return;
        }
        try {
            JsonNode design = MAPPER.readTree(template.designJson());
            loaded.set(true);
            templateSummary.setText(template.name() + " · " + design.path("widthMm").asDouble()
                    + " × " + design.path("heightMm").asDouble() + " mm · "
                    + design.path("elements").size() + " 个组件");
            Set<String> variables = VariableSupport.extractRequired(template.designJson());
            int row = 0;
            for (String name : variables) {
                Label caption = new Label(name);
                caption.getStyleClass().add("field-label");
                String configuredDefault = config.get(ConfigKeys.LASER_VARIABLE_DEFAULT_PREFIX + name);
                TextField field = new TextField(configuredDefault != null
                        ? configuredDefault : variableService.get(name).orElse(""));
                field.setPromptText("请输入 " + name);
                field.disableProperty().bind(busy);
                variableFields.put(name, field);
                variableGrid.addRow(row++, caption, field);
                GridPane.setHgrow(field, Priority.ALWAYS);
            }
            emptyVariables.setText(variables.isEmpty() ? "此模板无需录入变量" : "");
            LaserTransform transform = LaserTransformSettings.load(config, template.name());
            offsetX.setText(format(transform.offsetXmm()));
            offsetY.setText(format(transform.offsetYmm()));
            rotation.setText(format(transform.rotationDegrees()));
            widthScale.setText(format(transform.scaleX() * 100));
            heightScale.setText(format(transform.scaleY() * 100));
            LaserProcessSettings process = LaserProcessSettings.load(config, template.name());
            matrixHatchLine.setValue(process.matrixHatchLineMm() == null
                    ? DEFAULT_HATCH : process.matrixHatchLineMm().toString());
            hasGs1Matrix.set(false);
            for (JsonNode element : design.path("elements")) {
                if ("datamatrix".equalsIgnoreCase(element.path("type").asText()) && element.path("gs1").asBoolean()) {
                    hasGs1Matrix.set(true);
                    break;
                }
            }
            config.saveAll(Map.of(ConfigKeys.LASER_TEMPLATE, template.name()));
        } catch (Exception e) {
            loaded.set(false);
            banner.fail("打标模板无法读取：" + e.getMessage());
        }
    }

    private void saveVariableDefaults() {
        if (variableFields.isEmpty()) {
            banner.fail("当前模板没有可保存的变量");
            return;
        }
        try {
            Map<String, String> values = new LinkedHashMap<>();
            variableFields.forEach((name, field) ->
                    values.put(ConfigKeys.LASER_VARIABLE_DEFAULT_PREFIX + name, field.getText()));
            config.saveAll(values);
            banner.success("打标变量默认值已保存");
        } catch (Exception e) {
            banner.fail(e.getMessage());
        }
    }

    private void mark() {
        LabelTemplate template = templateBox.getValue();
        if (template == null || !loaded.get()) {
            banner.fail("请先选择打标模板");
            return;
        }
        if (!testMode.isSelected() && !confirmRealMark()) {
            return;
        }
        Map<String, String> values = new LinkedHashMap<>();
        variableFields.forEach((name, field) -> values.put(name, field.getText()));
        Map<String, String> snapshot = variableService.withOverrides(values);
        boolean simulation = testMode.isSelected();
        startMark(simulation ? "正在执行测试打标…" : "正在真实打标…", () -> {
            laserService.markDesign(template.designJson(), snapshot, simulation);
            banner.success(simulation ? "测试打标完成（未出光）" : "真实打标完成");
            uiLog.info(simulation ? "测试打标完成（未出光）" : "真实打标完成");
        });
    }

    private void redLight() {
        LabelTemplate template = templateBox.getValue();
        if (template == null || !loaded.get()) {
            banner.fail("请先选择打标模板");
            return;
        }
        Map<String, String> values = new LinkedHashMap<>();
        variableFields.forEach((name, field) -> values.put(name, field.getText()));
        Map<String, String> snapshot = variableService.withOverrides(values);
        redLighting.set(true);
        startMark("正在红光指示…", () -> {
            try {
                laserService.redLightDesign(template.designJson(), snapshot);
                banner.success("红光指示已结束");
                uiLog.info("红光指示已结束");
            } finally {
                Platform.runLater(() -> redLighting.set(false));
            }
        });
    }

    private boolean confirmRealMark() {
        ButtonType confirm = new ButtonType("确认实标", ButtonBar.ButtonData.OK_DONE);
        Alert alert = new Alert(Alert.AlertType.WARNING,
                "即将实际出光。请确认激光设备、防护设施和加工区域均已准备就绪。",
                ButtonType.CANCEL, confirm);
        alert.setTitle("确认真实打标");
        alert.setHeaderText("请确认现场安全");
        return alert.showAndWait().orElse(ButtonType.CANCEL) == confirm;
    }

    private void stopMarking() {
        banner.running("正在请求停止…");
        Thread thread = new Thread(() -> {
            try {
                laserService.stopMarking();
                Platform.runLater(() -> marking.set(false));
                banner.success("已发送停止请求");
                uiLog.info("已请求停止激光打标或红光指示");
            } catch (Exception e) {
                String message = e.getMessage() == null ? e.toString() : e.getMessage();
                banner.fail(message);
                uiLog.error(message);
            }
        }, "laser-stop-worker");
        thread.setDaemon(true);
        thread.start();
    }

    private void refreshSdkPath() {
        try {
            sdkPathValue.setText(laserService.sdkDirectory().toString());
        } catch (Exception e) {
            sdkPathValue.setText("SDK 目录配置无效，请在系统配置中重新选择");
        }
    }

    private void startMark(String status, IoAction action) {
        if (busy.get()) {
            return;
        }
        busy.set(true);
        marking.set(true);
        banner.running(status);
        Thread thread = new Thread(() -> {
            java.util.concurrent.atomic.AtomicBoolean mayContinue = new java.util.concurrent.atomic.AtomicBoolean(false);
            try {
                action.run();
            } catch (Exception e) {
                String message = e.getMessage() == null ? e.toString() : e.getMessage();
                mayContinue.set(message.contains("超时"));
                banner.fail(message);
                uiLog.error(message);
            } finally {
                Platform.runLater(() -> {
                    busy.set(false);
                    marking.set(mayContinue.get());
                });
            }
        }, "laser-mark-worker");
        thread.setDaemon(true);
        thread.start();
    }

    private static ListCell<LabelTemplate> templateCell() {
        return new ListCell<>() {
            @Override
            protected void updateItem(LabelTemplate item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.name());
            }
        };
    }

    private static VBox card(String title, String subtitle) {
        Label titleLabel = new Label(title);
        titleLabel.getStyleClass().add("card-title");
        Label hint = new Label(subtitle);
        hint.getStyleClass().add("hint");
        hint.setWrapText(true);
        VBox card = new VBox(10, titleLabel, hint);
        card.getStyleClass().add("card");
        card.setMinWidth(0);
        return card;
    }

    @FunctionalInterface
    private interface IoAction {
        void run() throws Exception;
    }
}
