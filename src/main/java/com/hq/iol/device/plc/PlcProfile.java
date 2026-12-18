package com.hq.iol.device.plc;

public record PlcProfile(String host, int port, int unitId, int timeoutMs, boolean enabled) {
}
