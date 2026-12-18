package com.hq.iol.device.laser;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EzdDynamicParametersTest {

    private static final Map<String, String> VALUES = Map.of(
            "diNo", "06912345678901", "serialNo", "2607301629", "power", "+20.0D",
            "productionDate", "2024-02-29", "expiryDate", "2031-12-09");

    @Test
    void 无格式后缀时日期写入默认格式() {
        var bindings = EzdDynamicParameters.discover(entities(List.of("serialNo", "serialNo_1", "serialNo_2",
                "productionDate", "productionDate_1", "productionDate_2", "expiryDate_1", "expiryDate_2",
                "SerialNo", "serialNo__1", "serialNo_0", "serialNo_01", "productionDate_YYYYMMDD",
                "productionDate_2_MMdd", "serialNo_1_yyMMdd", "gs1_21__180")));
        assertThat(EzdDynamicParameters.requiredVariables(bindings))
                .containsExactly("serialNo", "productionDate", "expiryDate");
        assertThat(EzdDynamicParameters.objectValues(bindings, Map.of(
                "serialNo", "ABC", "productionDate", "2024-02-29", "expiryDate", "2031-12-09")))
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        "serialNo", "ABC", "serialNo_1", "ABC", "serialNo_2", "ABC",
                        "productionDate", "2024-02-29", "productionDate_1", "2024-02-29",
                        "productionDate_2", "2024-02-29", "expiryDate_1", "2031-12-09", "expiryDate_2", "2031-12-09"));
        assertThatThrownBy(() -> EzdDynamicParameters.objectValues(bindings,
                Map.of("serialNo", "ABC", "productionDate", "2023-02-29", "expiryDate", "2031-12-09")))
                .hasMessageContaining("日期");
    }

    @Test
    void 支持序号后格式并兼容早期日期命名() {
        var bindings = EzdDynamicParameters.discover(entities(List.of(
                "productionDate", "productionDate_1_yyMMdd", "productionDate_2_yyyyMMdd",
                "productionDate_yy_MM_dd", "productionDate_yyyy_MM_dd__3", "expiryDate_1_yyMMdd")));
        assertThat(EzdDynamicParameters.requiredVariables(bindings)).containsExactly("productionDate", "expiryDate");
        assertThat(EzdDynamicParameters.objectValues(bindings, VALUES)).containsExactlyInAnyOrderEntriesOf(Map.of(
                "productionDate", "2024-02-29", "productionDate_1_yyMMdd", "240229",
                "productionDate_2_yyyyMMdd", "20240229", "productionDate_yy_MM_dd", "24-02-29",
                "productionDate_yyyy_MM_dd__3", "2024-02-29", "expiryDate_1_yyMMdd", "311209"));
    }

    @Test
    void 八个模板迁移后的日期和其余值与旧映射一致() {
        List<String> names = EzdBindings.templateNames();
        assertThat(names).hasSize(8);
        String[] implant = {"serialNo", "expiryDate_yy_MM_dd", "gs1_10__90", "diNo",
                "productionDate_1_yyMMdd", "expiryDate_1_yyMMdd", "serialNo_1", "productionDate_yy_MM_dd"};
        String[] pca = {"gs1_21__90", "power", "serialNo", "productionDate", "expiryDate",
                "diNo", "productionDate_1_yyMMdd", "expiryDate_1_yyMMdd", "serialNo_1"};
        String[] aspheric = {"gs1_21__90", "diNo", "productionDate_1_yyMMdd", "expiryDate_1_yyMMdd",
                "serialNo", "power", "serialNo_1", "productionDate", "expiryDate"};
        var renamed = List.of(implant, new String[0], pca, new String[]{"power"},
                aspheric, new String[]{"power"}, aspheric, new String[]{"power"});
        for (int i = 0; i < names.size(); i++) {
            String template = names.get(i);
            var oldValues = EzdBindings.objectValues(template, VALUES);
            var targetNames = renamed.get(i);
            assertThat(oldValues).hasSize(targetNames.length);
            var expected = new LinkedHashMap<String, String>();
            var oldNames = List.copyOf(oldValues.keySet());
            for (int j = 0; j < targetNames.length; j++) {
                expected.put(targetNames[j], oldValues.get(oldNames.get(j)));
            }
            var allObjects = new java.util.ArrayList<>(entities(List.of(targetNames)));
            allObjects.add(new LaserEntity("static_logo", null, targetNames.length));
            var bindings = EzdDynamicParameters.discover(allObjects);
            assertThat(EzdDynamicParameters.objectValues(bindings, VALUES))
                    .as(template).containsExactlyInAnyOrderEntriesOf(expected);
        }
    }

    @Test
    void 只有UDI对象名可编辑且旧普通变量表达式不能覆盖文本值() {
        assertThat(List.of("udiCode", "udiCode_1", "udiCode_2", "udiCode2"))
                .allMatch(EzdDynamicParameters::isUdiCodeObject);
        assertThat(List.of("serialNo", "lotNo", "productionDate_1_yyMMdd", "gs1_21__90", "udiCode_old"))
                .noneMatch(EzdDynamicParameters::isUdiCodeObject);
        var expression = new EzdDynamicParameters.CodeExpression("(01)06975897616020(10)LOT1", 90);
        var bindings = EzdDynamicParameters.discover(entities(List.of("serialNo", "productionDate_1_yyMMdd")),
                Map.of("serialNo", expression, "productionDate_1_yyMMdd", expression));
        assertThat(bindings.values()).noneMatch(EzdDynamicParameters.Binding::isGs1);
        assertThat(EzdDynamicParameters.objectValues(bindings, VALUES)).containsExactlyInAnyOrderEntriesOf(
                Map.of("serialNo", "2607301629", "productionDate_1_yyMMdd", "240229"));
    }

    @Test
    void 重名和不可读动态对象均拒绝() {
        assertThatThrownBy(() -> EzdDynamicParameters.discover(entities(List.of("serialNo", "serialNo"))))
                .hasMessageContaining("重名");
        assertThatThrownBy(() -> EzdDynamicParameters.discover(List.of(new LaserEntity("power", null, 0))))
                .hasMessageContaining("缺少可更新对象");
    }

    private static List<LaserEntity> entities(List<String> names) {
        return IntStream.range(0, names.size()).mapToObj(i -> new LaserEntity(names.get(i), "original", i)).toList();
    }
}
