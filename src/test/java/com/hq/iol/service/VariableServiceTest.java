package com.hq.iol.service;

import com.hq.iol.label.PrintTemplateVariables;
import com.hq.iol.label.TemplateVariable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class VariableServiceTest {

    private VariableService service;

    @BeforeEach
    void setUp() {
        service = new VariableService();
    }

    @Test
    void 默认打印变量固定加载且目录不可修改() {
        assertThat(service.list()).extracting(TemplateVariable::key)
                .containsExactly("diNo", "serialNo", "productionDate", "expiryDate", "power");
        assertThat(PrintTemplateVariables.databaseField("diNo")).isEqualTo("TypeInfo.DINo");
        assertThat(PrintTemplateVariables.databaseField("serialNo"))
                .isEqualTo("ProductInfo_LaserMark.ProductSN");
        assertThatThrownBy(() -> service.list().add(new TemplateVariable("custom", "自定义")))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThat(new VariableService().list()).isEqualTo(service.list());
    }

    @Test
    void 运行时值支持批量赋值覆盖和清除() {
        service.setValues(Map.of("type", "PCA81", "power", "+30.0D"));
        assertThat(service.withOverrides(Map.of("power", "+20.0D")))
                .containsExactlyInAnyOrderEntriesOf(Map.of("type", "PCA81", "power", "+20.0D"));
        assertThat(service.snapshot()).containsEntry("power", "+30.0D");
        assertThatThrownBy(() -> service.snapshot().put("other", "value"))
                .isInstanceOf(UnsupportedOperationException.class);
        service.setValue("type", null);
        assertThat(service.get("type")).isEmpty();
    }

    @Test
    void 运行时变量仍校验变量名格式() {
        assertThatThrownBy(() -> service.setValue("bad-key", "value"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("变量名");
        assertThatThrownBy(() -> service.setValue("中文键", "value"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
