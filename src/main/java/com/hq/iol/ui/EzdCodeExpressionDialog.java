package com.hq.iol.ui;

import com.hq.iol.device.laser.EzdDynamicParameters;
import com.hq.iol.device.laser.EzdDynamicParameters.CodeExpression;
import com.hq.iol.device.laser.LaserEntity;
import com.hq.iol.device.laser.LaserGs1DataMatrix;
import javafx.embed.swing.SwingFXUtils;
import javafx.event.ActionEvent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextArea;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

final class EzdCodeExpressionDialog extends Dialog<Map<LaserEntity, CodeExpression>> {
    static final String LOT_EXAMPLE = "(01){{diNo}}(11){{productionDate}}(17){{expiryDate}}(10){{lotNo}}";
    private static final Map<String, String> SAMPLES = Map.of(
            "diNo", "06975897616020", "serialNo", "SN001", "lotNo", "99120101",
            "productionDate", "2026-12-08", "expiryDate", "2029-12-07", "power", "+20.0D");

    private final Map<LaserEntity, Editor> editors = new LinkedHashMap<>();
    private Map<LaserEntity, CodeExpression> pending;

    EzdCodeExpressionDialog(Scene owner, List<LaserEntity> objects, Map<String, CodeExpression> saved,
                            Map<String, String> parameters) {
        setTitle("GS1 DataMatrix 码表达式");
        setHeaderText("当前 EZD 有 " + objects.size() + " 个可编辑的码对象");
        if (owner.getWindow() != null) {
            initOwner(owner.getWindow());
        }
        getDialogPane().getStylesheets().addAll(owner.getStylesheets());

        var save = new ButtonType("保存全部", ButtonBar.ButtonData.OK_DONE);
        getDialogPane().getButtonTypes().setAll(save, ButtonType.CANCEL);
        var tabs = new TabPane();
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        tabs.setPrefWidth(635);
        for (LaserEntity object : objects) {
            var editor = new Editor(saved.get(object.name()), parameters);
            var tab = new Tab(object.name(), editor);
            editors.put(object, editor);
            tabs.getTabs().add(tab);
        }
        getDialogPane().setContent(tabs);
        getDialogPane().lookupButton(save).addEventFilter(ActionEvent.ACTION, event -> {
            var changes = new LinkedHashMap<LaserEntity, CodeExpression>();
            for (var entry : editors.entrySet()) {
                Editor editor = entry.getValue();
                try {
                    var expression = editor.rule();
                    if (Objects.equals(editor.saved, expression)) continue;
                    if (expression != null) LaserGs1DataMatrix.preview(expression.encodedValue(SAMPLES));
                    changes.put(entry.getKey(), expression);
                } catch (RuntimeException e) {
                    tabs.getSelectionModel().select(tabs.getTabs().stream()
                            .filter(tab -> tab.getContent() == editor).findFirst().orElseThrow());
                    editor.feedback.setText(e.getMessage());
                    event.consume();
                    return;
                }
            }
            pending = changes;
        });
        setResultConverter(button -> button == save ? pending : null);
    }

    private static final class Editor extends VBox {
        private final CodeExpression saved;
        private final TextArea input = new TextArea();
        private final ComboBox<Integer> rotation = new ComboBox<>();
        private final Label feedback = new Label();

        private Editor(CodeExpression saved, Map<String, String> parameters) {
            super(10);
            this.saved = saved;
            setPadding(new javafx.geometry.Insets(10, 0, 0, 0));
            input.setWrapText(true);
            input.setPrefRowCount(3);
            input.setPromptText(LOT_EXAMPLE);
            input.setText(saved == null ? "" : saved.expression());

            var variable = new ComboBox<String>();
            variable.getItems().setAll(EzdDynamicParameters.KEYS);
            variable.setPromptText("选择变量");
            var insert = new Button("插入变量");
            insert.disableProperty().bind(variable.valueProperty().isNull());
            insert.setOnAction(event -> {
                input.replaceSelection("{{" + variable.getValue() + "}}");
                input.requestFocus();
            });
            var example = new Button("填入植入器示例");
            example.setOnAction(event -> input.setText(LOT_EXAMPLE));
            rotation.getItems().setAll(0, 90, 180, 270);
            rotation.setValue(saved == null ? 90 : saved.rotation());

            var note = new Label("用 (AI) 标记字段，用 {{变量名}} 插入数据。留空并保存可移除此对象的自定义表达式。");
            note.setWrapText(true);
            feedback.setWrapText(true);
            var previewImage = new ImageView();
            previewImage.setFitWidth(128);
            previewImage.setFitHeight(128);
            previewImage.setPreserveRatio(true);
            previewImage.setSmooth(false);
            var preview = new Button("预览码");
            var previewValues = new LinkedHashMap<>(SAMPLES);
            parameters.forEach((key, value) -> {
                if (!value.isBlank()) previewValues.put(key, value);
            });
            preview.setOnAction(event -> {
                previewImage.setImage(null);
                try {
                    var expression = rule();
                    if (expression == null) throw new IllegalArgumentException("请先填写码表达式");
                    String payload = expression.encodedValue(previewValues);
                    previewImage.setImage(SwingFXUtils.toFXImage(LaserGs1DataMatrix.preview(payload), null));
                    previewImage.setRotate(expression.rotation());
                    feedback.setText("预览使用已填写的参数，空白项使用示例值。\n"
                            + payload.replace("~~", "~").replace("\u001d", "␝"));
                } catch (RuntimeException e) {
                    feedback.setText(e.getMessage());
                }
            });
            getChildren().setAll(note, input, new HBox(8, variable, insert, example),
                    new HBox(8, new Label("旋转角度"), rotation, preview), feedback, previewImage);
        }

        private CodeExpression rule() {
            String value = input.getText().trim();
            return value.isEmpty() ? null : new CodeExpression(value, rotation.getValue());
        }
    }
}
