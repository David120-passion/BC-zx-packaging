package com.hq.iol.ui;

import com.hq.iol.label.PrintTemplateVariables;
import com.hq.iol.label.TemplateVariable;
import com.hq.iol.service.VariableService;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.scene.Parent;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.springframework.stereotype.Component;

@Component
public class VariablePanel {

    private final VariableService variableService;
    private final TableView<TemplateVariable> table = new TableView<>();

    public VariablePanel(VariableService variableService, UiLogService uiLog) {
        this.variableService = variableService;
    }

    public Parent build() {
        Label title = new Label("打印模板变量");
        title.getStyleClass().add("card-title");
        Label subtitle = new Label("系统预置的只读变量，用于将打印模板组件绑定到生产数据库字段；激光模板不使用此变量目录");
        subtitle.getStyleClass().add("hint");
        subtitle.setWrapText(true);

        TableColumn<TemplateVariable, String> keyColumn = column("变量名", 150,
                variable -> variable.key());
        TableColumn<TemplateVariable, String> remarkColumn = column("用途", 190,
                TemplateVariable::remark);
        TableColumn<TemplateVariable, String> databaseColumn = column("数据库来源字段", 330,
                variable -> PrintTemplateVariables.databaseField(variable.key()));
        table.getColumns().addAll(keyColumn, remarkColumn, databaseColumn);
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.setEditable(false);
        table.setPlaceholder(new Label("暂无打印变量"));
        table.setMinHeight(0);
        VBox.setVgrow(table, Priority.ALWAYS);

        VBox root = new VBox(12, title, subtitle, table);
        root.getStyleClass().add("card");
        table.getItems().setAll(variableService.list());
        return root;
    }

    static TableColumn<TemplateVariable, String> column(
            String title, double preferredWidth, java.util.function.Function<TemplateVariable, String> value) {
        TableColumn<TemplateVariable, String> column = new TableColumn<>(title);
        column.setPrefWidth(preferredWidth);
        column.setReorderable(false);
        column.setCellValueFactory(cell -> new ReadOnlyStringWrapper(value.apply(cell.getValue())));
        return column;
    }
}
