package com.hq.iol.device.laser;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;

public final class LaserAreaPreview {

    private LaserAreaPreview() {
    }

    public static BufferedImage render(LaserDesign design, LaserTransform transform) {
        BufferedImage image = new BufferedImage(1000, 700, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, image.getWidth(), image.getHeight());
            double scale = Math.min(880 / design.widthMm(), 540 / design.heightMm());
            double centerX = 500, centerY = 330;
            double viewCenterX = design.widthMm() / 2 + transform.offsetXmm();
            double viewCenterY = design.heightMm() / 2 + transform.offsetYmm();
            drawBorder(g, 0, 0, design.widthMm(), design.heightMm(), transform.rotationDegrees(),
                    viewCenterX, viewCenterY, viewCenterX, viewCenterY, scale, centerX, centerY,
                    new Color(42, 112, 214), 3);
            g.setColor(new Color(42, 112, 214));
            g.fillOval((int) centerX - 4, (int) centerY - 4, 8, 8);
            for (LaserObject object : design.objects()) {
                double rotationCx = object.number("rotationCx", object.x() + object.width() / 2);
                double rotationCy = object.number("rotationCy", object.y() + object.height() / 2);
                drawBorder(g, object.x(), object.y(), object.width(), object.height(), object.rotation(),
                        rotationCx, rotationCy, viewCenterX, viewCenterY, scale, centerX, centerY,
                        new Color(24, 148, 99), 1.5f);
            }
            g.setColor(new Color(35, 45, 58));
            g.setFont(new Font("Microsoft YaHei UI", Font.BOLD, 20));
            g.drawString(String.format("区域：%.2f × %.2f mm · 旋转 %.2f° · 缩放 %.1f%% / %.1f%% · 偏移 %.2f / %.2f mm",
                    design.widthMm(), design.heightMm(), transform.rotationDegrees(),
                    transform.scaleX() * 100, transform.scaleY() * 100,
                    transform.offsetXmm(), transform.offsetYmm()), 45, 620);
            g.setFont(new Font("Microsoft YaHei UI", Font.PLAIN, 16));
            g.drawString("蓝线：实际模板边界；绿线：组件边界。请用红光对准蓝色角点，不看外接框大小。", 45, 655);
        } finally {
            g.dispose();
        }
        return image;
    }

    private static void drawBorder(Graphics2D g, double x, double y, double width, double height,
                                   double rotation, double rotationCenterX, double rotationCenterY,
                                   double viewCenterX, double viewCenterY,
                                   double scale, double screenCenterX, double screenCenterY,
                                   Color color, float stroke) {
        double angle = Math.toRadians(rotation);
        double cos = Math.cos(angle), sin = Math.sin(angle);
        int[] xs = new int[5];
        int[] ys = new int[5];
        double[][] corners = {{x, y}, {x + width, y}, {x + width, y + height}, {x, y + height}, {x, y}};
        for (int i = 0; i < corners.length; i++) {
            double dx = corners[i][0] - rotationCenterX;
            double dy = corners[i][1] - rotationCenterY;
            double rotatedX = rotationCenterX + dx * cos - dy * sin;
            double rotatedY = rotationCenterY + dx * sin + dy * cos;
            xs[i] = (int) Math.round(screenCenterX + (rotatedX - viewCenterX) * scale);
            ys[i] = (int) Math.round(screenCenterY - (rotatedY - viewCenterY) * scale);
        }
        g.setColor(color);
        g.setStroke(new BasicStroke(stroke));
        g.drawPolygon(xs, ys, 5);
        for (int i = 0; i < 4; i++) {
            g.fillOval(xs[i] - 4, ys[i] - 4, 8, 8);
        }
    }
}
