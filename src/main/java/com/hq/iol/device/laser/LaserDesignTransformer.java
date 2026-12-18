package com.hq.iol.device.laser;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class LaserDesignTransformer {

    private LaserDesignTransformer() {
    }

    public static LaserDesign apply(LaserDesign design, LaserTransform transform) {
        if (transform.isIdentity()) {
            return design;
        }
        double centerX = design.widthMm() / 2;
        double centerY = design.heightMm() / 2;
        List<LaserObject> objects = new ArrayList<>();
        for (LaserObject object : design.objects()) {
            objects.add(transform(object, centerX, centerY, transform));
        }
        preserveLabelValueGaps(design, objects, transform.scaleX());
        return new LaserDesign(design.name(), design.widthMm(), design.heightMm(), design.pen(), objects,
                design.process());
    }

    private static LaserObject transform(LaserObject object, double centerX, double centerY,
                                         LaserTransform transform) {
        Map<String, Object> attributes = new LinkedHashMap<>(object.attributes());
        if (transform.rotationDegrees() != 0) {
            attributes.put("rotationCx", centerX + transform.offsetXmm());
            attributes.put("rotationCy", centerY + transform.offsetYmm());
        } else if (object.attributes().containsKey("rotationCx") && object.attributes().containsKey("rotationCy")) {
            attributes.put("rotationCx", centerX
                    + (object.number("rotationCx", centerX) - centerX) * transform.scaleX() + transform.offsetXmm());
            attributes.put("rotationCy", centerY
                    + (object.number("rotationCy", centerY) - centerY) * transform.scaleY() + transform.offsetYmm());
        }

        double width = object.width() * transform.scaleX();
        double height = object.height() * transform.scaleY();
        double objectCenterX = object.x() + object.width() / 2;
        double objectCenterY = object.y() + object.height() / 2;
        double scaledCenterX = centerX + (objectCenterX - centerX) * transform.scaleX()
                + transform.offsetXmm();
        double scaledCenterY = centerY + (objectCenterY - centerY) * transform.scaleY()
                + transform.offsetYmm();
        return new LaserObject(object.kind(), object.name(), object.text(),
                scaledCenterX - width / 2, scaledCenterY - height / 2,
                width, height, object.rotation() + transform.rotationDegrees(),
                object.pen(), attributes);
    }

    private static void preserveLabelValueGaps(LaserDesign original, List<LaserObject> transformed,
                                               double scaleX) {
        if (scaleX <= 1) {
            return;
        }
        Map<String, String> pairs = Map.ofEntries(
                Map.entry("model_label", "model_value"),
                Map.entry("power_label", "power_value"),
                Map.entry("product_label", "product_value"),
                Map.entry("overall_label", "overall_value"),
                Map.entry("a_constant_label", "a_constant_value"),
                Map.entry("body_label", "body_value"),
                Map.entry("optic_label", "optic_value"),
                Map.entry("text_14", "text_19"),
                Map.entry("text_17", "text_21"),
                Map.entry("text_18", "text_20"),
                Map.entry("text_22", "text_27"),
                Map.entry("text_23", "text_26"),
                Map.entry("text_24", "text_25"),
                Map.entry("text_35", "text_34"));
        for (Map.Entry<String, String> pair : pairs.entrySet()) {
            LaserObject originalLabel = find(original.objects(), pair.getKey());
            LaserObject originalValue = find(original.objects(), pair.getValue());
            LaserObject transformedLabel = find(transformed, pair.getKey());
            LaserObject transformedValue = find(transformed, pair.getValue());
            if (originalLabel == null || originalValue == null || transformedLabel == null || transformedValue == null) {
                continue;
            }
            DeviceBounds labelBefore = deviceBounds(originalLabel, original);
            DeviceBounds valueBefore = deviceBounds(originalValue, original);
            DeviceBounds labelAfter = deviceBounds(transformedLabel, original);
            DeviceBounds valueAfter = deviceBounds(transformedValue, original);
            boolean horizontal = Math.abs(labelBefore.centerX() - valueBefore.centerX())
                    > Math.abs(labelBefore.centerY() - valueBefore.centerY());
            boolean labelAfterValue = horizontal
                    ? labelBefore.centerX() > valueBefore.centerX()
                    : labelBefore.centerY() > valueBefore.centerY();
            double originalGap = gap(labelBefore, valueBefore, horizontal, labelAfterValue);
            double transformedGap = gap(labelAfter, valueAfter, horizontal, labelAfterValue);
            double requiredGap = Math.max(0.1, originalGap);
            if (transformedGap >= requiredGap) {
                continue;
            }
            double shift = (requiredGap - transformedGap) * (labelAfterValue ? -1 : 1);
            int index = transformed.indexOf(transformedValue);
            transformed.set(index, new LaserObject(transformedValue.kind(), transformedValue.name(), transformedValue.text(),
                    horizontal ? transformedValue.x() + shift : transformedValue.x(),
                    horizontal ? transformedValue.y() : transformedValue.y() - shift,
                    transformedValue.width(), transformedValue.height(), transformedValue.rotation(),
                    transformedValue.pen(), transformedValue.attributes()));
        }
    }

    private static double gap(DeviceBounds label, DeviceBounds value, boolean horizontal, boolean labelAfterValue) {
        if (horizontal) {
            return labelAfterValue ? label.minX() - value.maxX() : value.minX() - label.maxX();
        }
        return labelAfterValue ? label.minY() - value.maxY() : value.minY() - label.maxY();
    }

    private static DeviceBounds deviceBounds(LaserObject object, LaserDesign design) {
        double radians = Math.toRadians(object.rotation());
        double cos = Math.abs(Math.cos(radians));
        double sin = Math.abs(Math.sin(radians));
        double centerX = object.x() + object.width() / 2 - design.widthMm() / 2;
        double centerY = design.heightMm() / 2 - object.y() - object.height() / 2;
        double width = object.width() * cos + object.height() * sin;
        double height = object.width() * sin + object.height() * cos;
        return new DeviceBounds(centerX, centerY, centerX - width / 2, centerX + width / 2,
                centerY - height / 2, centerY + height / 2);
    }

    private record DeviceBounds(double centerX, double centerY, double minX, double maxX,
                                double minY, double maxY) {
    }

    private static LaserObject find(List<LaserObject> objects, String name) {
        for (LaserObject object : objects) {
            if (object.name().equals(name)) {
                return object;
            }
        }
        return null;
    }
}
