package com.hq.iol.label;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.LuminanceSource;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.client.j2se.BufferedImageLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class LabelRendererPreviewTest {

    @Test
    void 预览按8px每毫米进行高分辨率采样() {
        BufferedImage img = LabelRenderer.renderPreview(LabelSeed.LENS_JSON, Map.of(
                "diNo", "06975897610400", "sterileDate", "2026-05-28", "expiryDate", "2031-05-28", "serialNo", "2605283500"));
        assertThat(img.getWidth()).isEqualTo(480);
        assertThat(img.getHeight()).isEqualTo(320);
    }

    @Test
    void 预览中的DataMatrix可被ZXing解码回GS1流() throws Exception {
        BufferedImage img = LabelRenderer.renderPreview(LabelSeed.LENS_JSON, Map.of(
                "diNo", "06975897610400", "sterileDate", "2026-05-28", "expiryDate", "2031-05-28", "serialNo", "2605283500"));
        // 8px/mm 下 DataMatrix 元素 x=3mm,y=16mm,sizeMm=20 → (24,128,160)。
        // 裁剪符号邻域，避免整图中心定位影响解码。
        BufferedImage crop = img.getSubimage(16, 120, 176, 176);
        LuminanceSource source = new BufferedImageLuminanceSource(crop);
        String decoded = new MultiFormatReader().decode(
                new BinaryBitmap(new HybridBinarizer(source))).getText();
        assertThat(decoded).isEqualTo("\u001d01" + "06975897610400"
                + "11" + "260528" + "17" + "310528" + "21" + "2605283500");
    }

    @Test
    void GS1DataMatrix旋转九十度仍可渲染和解码() throws Exception {
        String json = "{\"version\":1,\"dpi\":600,\"widthMm\":30,\"heightMm\":30,\"elements\":["
                + "{\"id\":\"dm\",\"type\":\"datamatrix\",\"x\":5,\"y\":5,\"sizeMm\":20,"
                + "\"rotation\":90,\"gs1\":true,\"contentMode\":\"variable\","
                + "\"content\":\"(01){{diNo}}(11){{sterileDate}}(17){{expiryDate}}(21){{serialNo}}\"}]}";
        BufferedImage img = LabelRenderer.renderPreview(json, Map.of(
                "diNo", "06912345678901", "sterileDate", "2026-01-01",
                "expiryDate", "2031-01-01", "serialNo", "2607301628"));
        String decoded = new MultiFormatReader().decode(new BinaryBitmap(
                new HybridBinarizer(new BufferedImageLuminanceSource(img)))).getText();
        assertThat(decoded).isEqualTo("\u001d01069123456789011126010117310101212607301628");
    }

    @Test
    void 右对齐文本超过设定框宽度时仍保持右边界() {
        String json = "{\"version\":1,\"dpi\":600,\"widthMm\":30,\"heightMm\":10,\"elements\":["
                + "{\"id\":\"t\",\"type\":\"text\",\"x\":5,\"y\":1,\"widthMm\":1,\"heightMm\":5,"
                + "\"fontSizeMm\":5,\"fontFamily\":\"等线\",\"textAlign\":\"right\",\"content\":\"WWWW\"}]}";
        BufferedImage img = LabelRenderer.renderPreview(json, Map.of());
        int minX = img.getWidth();
        int maxX = -1;
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                if ((img.getRGB(x, y) & 0x00ffffff) != 0x00ffffff) {
                    minX = Math.min(minX, x);
                    maxX = Math.max(maxX, x);
                }
            }
        }
        assertThat(minX).isLessThan(40);
        assertThat(maxX).isLessThanOrEqualTo(50);
    }

    @Test
    void 预览中的CODE128条码可解码() throws Exception {
        String json = "{\"version\":1,\"dpi\":600,\"widthMm\":60,\"heightMm\":40,\"elements\":["
                + "{\"id\":\"b\",\"type\":\"barcode\",\"x\":5,\"y\":5,\"widthMm\":40,\"heightMm\":15,\"moduleMm\":0.3,\"displayText\":false,\"content\":\"ABC123\"}]}";
        BufferedImage img = LabelRenderer.renderPreview(json, Map.of());
        String decoded = new MultiFormatReader().decode(new BinaryBitmap(
                new HybridBinarizer(new BufferedImageLuminanceSource(img)))).getText();
        assertThat(decoded).isEqualTo("ABC123");
    }
}
