package com.hq.iol.device.laser;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class LaserDesignTransformerTest {

    @Test
    void 文本和曲线使用同一个模板中心由SDK旋转一次() {
        LaserDesign design = new LaserDesign("test", 100, 100, 0, List.of(
                new LaserObject(LaserObject.Kind.TEXT, "text", "A", 10, 20, 4, 4, 0, 0, Map.of()),
                new LaserObject(LaserObject.Kind.CURVE, "curve", "", 10, 20, 4, 4, 0, 0,
                        Map.of("points", List.of(10.0, 20.0, 14.0, 24.0)))));

        LaserDesign transformed = LaserDesignTransformer.apply(design, new LaserTransform(1, 2, 90));
        LaserObject text = transformed.objects().get(0);
        assertThat(text.x()).isCloseTo(11, within(0.000001));
        assertThat(text.y()).isCloseTo(22, within(0.000001));
        assertThat(text.rotation()).isEqualTo(90);
        assertThat(text.number("rotationCx", 0)).isEqualTo(51);
        assertThat(text.number("rotationCy", 0)).isEqualTo(52);
        double centerX = text.x() + text.width() / 2;
        double centerY = text.y() + text.height() / 2;
        double rotationCx = text.number("rotationCx", 0);
        double rotationCy = text.number("rotationCy", 0);
        assertThat(rotationCx - (centerY - rotationCy)).isCloseTo(79, within(0.000001));
        assertThat(rotationCy + (centerX - rotationCx)).isCloseTo(14, within(0.000001));
        LaserObject curve = transformed.objects().get(1);
        assertThat(curve.x()).isCloseTo(11, within(0.000001));
        assertThat(curve.y()).isCloseTo(22, within(0.000001));
        assertThat(curve.width()).isEqualTo(4);
        assertThat(curve.height()).isEqualTo(4);
        assertThat(curve.points()).containsExactly(10.0, 20.0, 14.0, 24.0);
        assertThat(curve.number("rotationCx", 0)).isEqualTo(51);
        assertThat(curve.number("rotationCy", 0)).isEqualTo(52);
    }

    @Test
    void 横线旋转和平移后仍保留最小非零尺寸() {
        List<Double> points = List.of(10.0, 20.0, 20.0, 20.0);
        LaserObject line = new LaserObject(LaserObject.Kind.CURVE, "line", "", 10, 20, 10, 0.01, 0, 0,
                Map.of("points", points));
        LaserDesign design = new LaserDesign("test", 100, 100, 0, List.of(line));
        LaserDesign transformed = LaserDesignTransformer.apply(design, new LaserTransform(0.5, 0.5, 90));
        assertThat(transformed.objects().get(0).width()).isGreaterThan(0);
        assertThat(transformed.objects().get(0).height()).isGreaterThan(0);
    }

    @Test
    void 微调超出原模板时仍允许继续调试() {
        LaserDesign design = new LaserDesign("test", 100, 100, 0, List.of(
                new LaserObject(LaserObject.Kind.TEXT, "text", "A", 99, 99, 4, 4, 0, 0, Map.of())));
        LaserDesign transformed = LaserDesignTransformer.apply(design, new LaserTransform(0, 0, 45));
        assertThat(transformed.objects()).hasSize(1);
        assertThat(transformed.objects().get(0).x()).isFinite();
        assertThat(transformed.objects().get(0).y()).isFinite();
    }

    @Test
    void 宽高缩放围绕模板中心应用() {
        LaserDesign design = new LaserDesign("test", 100, 100, 0, List.of(
                new LaserObject(LaserObject.Kind.TEXT, "text", "A", 10, 20, 4, 4, 0, 0, Map.of())));

        LaserObject scaled = LaserDesignTransformer.apply(design,
                new LaserTransform(0, 0, 0, 0.5, 0.75)).objects().get(0);

        assertThat(scaled.x()).isCloseTo(30, within(0.000001));
        assertThat(scaled.y()).isCloseTo(27.5, within(0.000001));
        assertThat(scaled.width()).isCloseTo(2, within(0.000001));
        assertThat(scaled.height()).isCloseTo(3, within(0.000001));
        assertThat(scaled.attributes()).doesNotContainKeys("rotationCx", "rotationCy");
    }

    @Test
    void 放大宽度时按旋转后的设备边界保留标签与动态值原始间距() {
        LaserObject label = new LaserObject(LaserObject.Kind.TEXT, "model_label", "型号", 0, 11, 10, 2, 90, 0, Map.of());
        LaserObject value = new LaserObject(LaserObject.Kind.TEXT, "model_value", "PCA81", 0, 0, 10, 2, 90, 0, Map.of());
        LaserDesign design = new LaserDesign("test", 100, 100, 0, List.of(label, value));

        LaserDesign transformed = LaserDesignTransformer.apply(design,
                new LaserTransform(0, 0, 0, 1.1, 1));
        LaserObject transformedLabel = transformed.objects().get(0);
        LaserObject shifted = transformed.objects().get(1);

        assertThat(shifted.y()).isCloseTo(-1, within(0.000001));
        double labelMaxDeviceY = 50 - transformedLabel.y() - transformedLabel.height() / 2
                + transformedLabel.width() / 2;
        double valueMinDeviceY = 50 - shifted.y() - shifted.height() / 2 - shifted.width() / 2;
        assertThat(valueMinDeviceY - labelMaxDeviceY).isCloseTo(1, within(0.000001));
    }
}
