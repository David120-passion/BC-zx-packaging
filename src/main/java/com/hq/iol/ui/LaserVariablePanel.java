package com.hq.iol.ui;

import com.hq.iol.device.laser.EzdDynamicParameters;
import com.hq.iol.label.TemplateVariable;
import javafx.scene.Parent;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TableView;
import javafx.scene.layout.VBox;

final class LaserVariablePanel {
    private LaserVariablePanel() {
    }

    static Parent build() {
        var variables = new TableView<TemplateVariable>();
        variables.setId("laser-variable-table");
        variables.setEditable(false);
        variables.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        variables.setFixedCellSize(32);
        double tableHeight = (EzdDynamicParameters.KEYS.size() + 1) * 32 + 4;
        variables.setMinHeight(tableHeight);
        variables.setPrefHeight(tableHeight);
        variables.getItems().setAll(EzdDynamicParameters.KEYS.stream()
                .map(key -> new TemplateVariable(key, EzdLaserPanel.variableLabel(key)))
                .toList());
        variables.getColumns().addAll(
                VariablePanel.column("变量名", 160, TemplateVariable::key),
                VariablePanel.column("用途", 160, TemplateVariable::remark),
                VariablePanel.column("EZCAD 对象名示例", 320, variable -> objectNameExample(variable.key())));
        var catalog = new VBox(10, heading("打标变量"),
                paragraph("手动打标时，可在「EZD 打标」页录入本次参数。PLC 自动包装时，植入器的 lotNo 取 PLC 刷新的生产批号。"),
                variables);
        catalog.getStyleClass().add("card");

        var instructions = new VBox(10, heading("在 EZCAD2 中修改对象名称"),
                paragraph("1. 在 EZCAD2 中打开要修改的 .ezd 文件，找到左侧的对象列表。"),
                paragraph("2. 在列表中找到对应的文字或条码文本对象，双击该行的名称，输入上表的对象名并确认。对象名称是列表里的名称，画布上的文字可以保留示例内容。"),
                paragraph("3. 保存 EZD。同一个文件内的对象名须唯一，变量名区分大小写。重复显示同一个变量时可加编号，例如 serialNo_1 和 serialNo_2。文件名示例为 R2-PCA81-正面.ezd。"),
                paragraph("4. 回到客户端的「EZD 打标」，点「读取 EZD 对象」。在「模板对象」中确认「动态变量」一列识别正确，再用「验证参数（不出光）」读回检查。"),
                heading("日期格式"),
                paragraph("日期参数按 yyyy-MM-dd 输入。对象名可加 _yyMMdd、_yyyyMMdd、_yy_MM_dd 或 _yyyy_MM_dd 来设置打标格式，例如 productionDate_1_yyMMdd。"),
                heading("GS1 码对象怎么命名"),
                paragraph("udiCode 表示承载 UDI 的码对象。把可更新的条码文本对象命名为 udiCode、udiCode_1 或 udiCode_2，再回到客户端读取 EZD，点「编辑码表达式」。多个对象可在同一个弹窗里编辑后一起保存。"),
                paragraph("植入器示例为 " + EzdCodeExpressionDialog.LOT_EXAMPLE + "。表达式按模板和对象保存，PLC 自动打标也会使用这条规则。"));
        instructions.getStyleClass().add("card");

        var scroll = new ScrollPane(new VBox(12, catalog, instructions));
        scroll.getStyleClass().add("config-scroll");
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        return scroll;
    }

    private static String objectNameExample(String key) {
        return switch (key) {
            case "productionDate" -> "productionDate_yyMMdd";
            case "expiryDate" -> "expiryDate_yyyy_MM_dd";
            default -> key;
        };
    }

    private static Label heading(String text) {
        var label = new Label(text);
        label.getStyleClass().add("card-title");
        return label;
    }

    private static Label paragraph(String text) {
        var label = new Label(text);
        label.setWrapText(true);
        label.setMinWidth(0);
        return label;
    }
}
