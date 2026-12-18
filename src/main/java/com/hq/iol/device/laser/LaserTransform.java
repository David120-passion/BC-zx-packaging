package com.hq.iol.device.laser;

public record LaserTransform(double offsetXmm, double offsetYmm, double rotationDegrees,
                             double scaleX, double scaleY) {

    public LaserTransform(double offsetXmm, double offsetYmm, double rotationDegrees) {
        this(offsetXmm, offsetYmm, rotationDegrees, 1, 1);
    }

    public LaserTransform {
        if (!Double.isFinite(scaleX) || !Double.isFinite(scaleY) || scaleX <= 0 || scaleY <= 0) {
            throw new IllegalArgumentException("宽高缩放必须为正数");
        }
    }

    public boolean isIdentity() {
        return offsetXmm == 0 && offsetYmm == 0 && rotationDegrees == 0 && scaleX == 1 && scaleY == 1;
    }
}
