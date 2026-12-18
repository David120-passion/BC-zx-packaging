package com.hq.iol.ui;

import com.hq.iol.label.DesignElements;
import javafx.geometry.Insets;
import javafx.geometry.VPos;
import javafx.scene.Scene;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.util.List;
import java.util.Map;

final class ComponentHelpDialog extends Dialog<Void> {
    private record Property(String name, String description) {
    }

    private static final Property X = new Property("X 坐标 (mm)", "从标签左边缘向右量取的位置。");
    private static final Property Y = new Property("Y 坐标 (mm)", "从标签上边缘向下量取的位置。");
    private static final Property WIDTH = new Property("宽度 (mm)", "设置组件区域的横向尺寸。");
    private static final Property HEIGHT = new Property("高度 (mm)", "设置组件区域的纵向尺寸。");
    private static final Property ROTATION = new Property("旋转", "可选 0°、90°、180° 或 270°。");
    private static final Property FONT = new Property("字体", "选择文字使用的字体。");
    private static final Property FONT_SIZE = new Property("字号 (mm)", "设置文字大小。");
    private static final Property BOLD = new Property("粗体", "启用后加粗文字。");
    private static final Property ITALIC = new Property("斜体", "启用后倾斜文字。");
    private static final Property BORDER = new Property("边框 (mm)", "设置轮廓线的粗细。");
    private static final Property FILL = new Property("填充", "勾选后绘制实心图形。");
    private static final Property SIMPLE_CONTENT = new Property("内容来源", "输入固定内容，或选择一个打印变量。");
    private static final Property CODE_SIZE = new Property("尺寸 (mm)", "设置码的目标边长。");
    private static final Property INSERT_VARIABLE = new Property("插入变量", "在光标处加入占位符。预览使用示例值，生产打印使用实际值。");

    private static final Map<String, List<Property>> DETAILS = Map.ofEntries(
            Map.entry("text", List.of(WIDTH, HEIGHT, SIMPLE_CONTENT, FONT, FONT_SIZE, BOLD, ITALIC,
                    new Property("横向缩放", "仅改变字宽。输入 0.8 表示原宽的 80%。"),
                    new Property("变量日期格式", "设置绑定日期的显示格式。2026-12-07 按 yyMMdd 显示为 261207。"),
                    new Property("对齐", "设置文字在文本框内靠左、居中或靠右。"),
                    new Property("字间距 (mm)", "设置相邻文字的间距。"), ROTATION)),
            Map.entry("datamatrix", List.of(CODE_SIZE,
                    new Property("模块宽 (mm)", "设置码中一个小方格的物理宽度。"),
                    new Property("GS1 模式", "开启后使用应用标识符，例如 (01){{diNo}}(21){{serialNo}}。现有自粘标签使用此模式。"),
                    new Property("内容来源", "可选固定值或变量表达式。普通 DataMatrix 还可绑定单个变量。"),
                    INSERT_VARIABLE, new Property("旋转", "普通模式可选择方向。GS1 模式固定为 0°。"))),
            Map.entry("barcode", List.of(WIDTH, HEIGHT, SIMPLE_CONTENT,
                    new Property("条码类型", "决定可编码的内容。CODE128 支持常见字母和数字，EAN13 用于相应的数字商品编码。"),
                    new Property("模块宽 (mm)", "设置最窄条的物理宽度，影响条码整体宽度。"),
                    new Property("显示文本", "勾选后在条码下方打印对应字符。"), ROTATION)),
            Map.entry("qrcode", List.of(CODE_SIZE,
                    new Property("内容来源", "可选固定值、单个变量或变量表达式，例如 DI={{diNo}}&SN={{serialNo}}。"),
                    INSERT_VARIABLE, new Property("容错级别", "可选 L、M、Q、H。级别越高，通常需要更多模块表示相同内容。"),
                    ROTATION)),
            Map.entry("line", List.of(new Property("长度 (mm)", "设置线条延伸的距离。"),
                    new Property("粗细 (mm)", "设置线条的宽度。"),
                    new Property("角度", "设置线条方向，可选 0°、90°、180° 或 270°。"))),
            Map.entry("rect", List.of(WIDTH, HEIGHT, BORDER, FILL, ROTATION)),
            Map.entry("circle", List.of(
                    new Property("宽度 (mm)", "设置横向直径。宽高相等时绘制圆形。"),
                    new Property("高度 (mm)", "设置纵向直径。宽高不等时绘制椭圆。"), BORDER, FILL, ROTATION)),
            Map.entry("image", List.of(WIDTH, HEIGHT,
                    new Property("来源", "显示图片路径或嵌入数据。图片在指定区域内按原比例缩放。"),
                    new Property("图片文件", "点击「选择图片」将图片嵌入模板，文件大小上限为 5 MB。"), ROTATION)),
            Map.entry("datetime", List.of(WIDTH, HEIGHT,
                    new Property("格式", "设置系统日期或时间的显示方式。产品的生产日期或有效期可用文本组件绑定相应变量。"),
                    FONT, FONT_SIZE, BOLD, ITALIC, ROTATION)),
            Map.entry("serial", List.of(WIDTH, HEIGHT,
                    new Property("前缀", "显示在编号前面的文字。"),
                    new Property("起始值", "每次渲染使用此设定值。产品实际序列号可用文本组件绑定 serialNo。"),
                    new Property("位数", "编号不足位数时在前面补零。例如前缀 SN、起始值 1、位数 4 会显示 SN0001。"),
                    FONT, FONT_SIZE, BOLD, ITALIC, ROTATION)),
            Map.entry("table", List.of(new Property("行数", "设置纵向的单元格数量。"),
                    new Property("列数", "设置横向的单元格数量。"),
                    new Property("单元格宽 (mm)", "设置每个单元格的宽度。"),
                    new Property("单元格高 (mm)", "设置每个单元格的高度。文字和图片可作为独立组件放到格内。"),
                    new Property("边框 (mm)", "设置网格线的粗细。"), ROTATION)));

    ComponentHelpDialog(Scene owner) {
        setTitle("组件属性说明");
        setResizable(true);
        if (owner.getWindow() != null) {
            initOwner(owner.getWindow());
        }
        getDialogPane().getStylesheets().addAll(owner.getStylesheets());
        getDialogPane().getButtonTypes().add(new ButtonType("关闭", ButtonBar.ButtonData.CANCEL_CLOSE));

        ListView<String> components = new ListView<>();
        components.setId("component-help-list");
        double navigationWidth = 160;
        components.setMinWidth(navigationWidth);
        components.setPrefWidth(navigationWidth);
        components.setMaxWidth(navigationWidth);
        components.getItems().setAll(DesignElements.types());
        components.setCellFactory(list -> new ListCell<>() {
            @Override
            protected void updateItem(String type, boolean empty) {
                super.updateItem(type, empty);
                setText(empty ? null : DesignElements.displayName(type));
            }
        });

        Label heading = new Label();
        heading.getStyleClass().add("card-title");
        GridPane properties = new GridPane();
        properties.setId("component-help-properties");
        properties.setHgap(12);
        properties.setVgap(10);
        properties.setMinWidth(0);
        ColumnConstraints propertyColumn = new ColumnConstraints(100);
        ColumnConstraints descriptionColumn = new ColumnConstraints(0, 260, Double.MAX_VALUE);
        descriptionColumn.setHgrow(Priority.ALWAYS);
        properties.getColumnConstraints().setAll(propertyColumn, descriptionColumn);

        VBox article = new VBox(14, heading, properties);
        article.setMinWidth(0);
        article.setPadding(new Insets(10, 12, 10, 8));
        ScrollPane details = new ScrollPane(article);
        details.setId("component-help-details");
        details.getStyleClass().add("config-scroll");
        details.setFitToWidth(true);
        details.setMinWidth(0);
        details.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        BorderPane body = new BorderPane(details, null, null, null, components);
        BorderPane.setMargin(details, new Insets(0, 0, 0, 14));
        body.setPrefSize(660, 410);
        getDialogPane().setContent(body);
        getDialogPane().setMinWidth(400);

        components.getSelectionModel().selectedItemProperty().addListener((obs, oldType, type) -> {
            if (type != null) {
                heading.setText(DesignElements.displayName(type));
                properties.getChildren().clear();
                addRow(properties, 0, X);
                addRow(properties, 1, Y);
                int row = 2;
                for (Property property : DETAILS.get(type)) {
                    addRow(properties, row++, property);
                }
                details.setVvalue(0);
            }
        });
        components.getSelectionModel().selectFirst();
    }

    private static void addRow(GridPane grid, int row, Property property) {
        Label name = new Label(property.name());
        name.getStyleClass().add("field-label");
        Label description = new Label(property.description());
        description.setLineSpacing(3);
        for (Label cell : new Label[]{name, description}) {
            cell.setWrapText(true);
            cell.setMinWidth(0);
            cell.setMaxWidth(Double.MAX_VALUE);
            cell.setMinHeight(Region.USE_PREF_SIZE);
            GridPane.setValignment(cell, VPos.TOP);
        }
        grid.addRow(row, name, description);
    }
}
