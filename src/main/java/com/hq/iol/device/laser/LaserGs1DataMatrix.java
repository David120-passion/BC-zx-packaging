package com.hq.iol.device.laser;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.datamatrix.DataMatrixWriter;
import com.google.zxing.datamatrix.encoder.SymbolShapeHint;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.client.j2se.MatrixToImageWriter;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class LaserGs1DataMatrix {
    private static final char GROUP_SEPARATOR = '\u001d';

    private LaserGs1DataMatrix() {
    }

    public static BufferedImage preview(String content) {
        return MatrixToImageWriter.toBufferedImage(encode(content));
    }

    private static BitMatrix encode(String content) {
        if (content.isEmpty() || content.charAt(0) != GROUP_SEPARATOR) {
            throw new IllegalArgumentException("GS1 DataMatrix 缺少起始 FNC1");
        }
        return new DataMatrixWriter().encode(content.substring(1).replace("~~", "~"),
                BarcodeFormat.DATA_MATRIX, 0, 0, Map.of(
                        EncodeHintType.DATA_MATRIX_COMPACT, true,
                        EncodeHintType.GS1_FORMAT, true,
                        EncodeHintType.DATA_MATRIX_SHAPE, SymbolShapeHint.FORCE_SQUARE));
    }

    static Matrix vectorize(String content) {
        var matrix = encode(content);
        List<Run> runs = new ArrayList<>();
        for (int y = 0; y < matrix.getHeight(); y++) {
            int x = 0;
            while (x < matrix.getWidth()) {
                while (x < matrix.getWidth() && !matrix.get(x, y)) {
                    x++;
                }
                int start = x;
                while (x < matrix.getWidth() && matrix.get(x, y)) {
                    x++;
                }
                if (x > start) {
                    runs.add(new Run(start, y, x - start));
                }
            }
        }
        return new Matrix(matrix.getWidth(), List.copyOf(runs));
    }

    record Matrix(int size, List<Run> runs) {
    }

    record Run(int x, int y, int width) {
    }
}
