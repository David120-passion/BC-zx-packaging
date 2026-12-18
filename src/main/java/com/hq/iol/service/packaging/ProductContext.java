package com.hq.iol.service.packaging;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

public record ProductContext(
        Kind kind,
        String cameraId,
        String serialNo,
        String type,
        String power,
        String diNo,
        LocalDate productionDate,
        LocalDate expiryDate,
        BigDecimal weightPrimary,
        int planQty,
        boolean qrCodeCheck,
        boolean iolInPosition) {

    public ProductContext(Kind kind, String cameraId, String serialNo, String type, String power, String diNo,
                          LocalDate productionDate, LocalDate expiryDate, BigDecimal weightPrimary, int planQty) {
        this(kind, cameraId, serialNo, type, power, diNo, productionDate, expiryDate, weightPrimary, planQty,
                true, true);
    }

    public enum Kind {
        LENS, INJECTOR
    }

    public Map<String, String> variables() {
        Map<String, String> values = new java.util.LinkedHashMap<>(Map.of(
                "diNo", diNo,
                "serialNo", serialNo,
                "productionDate", productionDate.toString(),
                "expiryDate", expiryDate.toString(),
                "power", power == null ? "" : power));
        if (kind == Kind.INJECTOR) {
            values.put("lotNo", serialNo);
        }
        return Map.copyOf(values);
    }
}
