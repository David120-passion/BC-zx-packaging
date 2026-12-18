package com.hq.iol.device.laser;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class LaserAreaPreviewTest {

    @Test
    void 预览显示真实旋转边界而不是外接框尺寸() {
        LaserObject text = new LaserObject(LaserObject.Kind.TEXT, "text", "A", 10, 10, 8, 3, 0, 0, Map.of());
        LaserDesign design = new LaserDesign("test", 60, 30, 0, List.of(text));
        var image = LaserAreaPreview.render(design, new LaserTransform(1, 2, 45));
        assertThat(image.getWidth()).isEqualTo(1000);
        assertThat(image.getHeight()).isEqualTo(700);
        int nonWhite = 0;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                if ((image.getRGB(x, y) & 0x00ffffff) != 0x00ffffff) nonWhite++;
            }
        }
        assertThat(nonWhite).isGreaterThan(100);
    }
}
