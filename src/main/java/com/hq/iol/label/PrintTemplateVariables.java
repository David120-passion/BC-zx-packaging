package com.hq.iol.label;

import java.util.List;

public final class PrintTemplateVariables {

    private static final List<Definition> DEFINITIONS = List.of(
            new Definition("diNo", "UDI-DI", "TypeInfo.DINo"),
            new Definition("serialNo", "产品序列号", "ProductInfo_LaserMark.ProductSN"),
            new Definition("productionDate", "生产日期", "ProductInfo_LaserMark.SterileDate"),
            new Definition("expiryDate", "有效期至（5 年减 1 天）", "ProductInfo_LaserMark.SterileDate（推算）"),
            new Definition("power", "光焦度", "ProductInfo_LaserMark.Power"));
    private static final List<TemplateVariable> VARIABLES = DEFINITIONS.stream()
            .map(definition -> new TemplateVariable(definition.key(), definition.remark()))
            .toList();

    private PrintTemplateVariables() {
    }

    public static List<TemplateVariable> all() {
        return VARIABLES;
    }

    public static String databaseField(String key) {
        return DEFINITIONS.stream()
                .filter(definition -> definition.key().equals(key))
                .map(Definition::databaseField)
                .findFirst()
                .orElse("");
    }

    private record Definition(String key, String remark, String databaseField) {
    }
}
