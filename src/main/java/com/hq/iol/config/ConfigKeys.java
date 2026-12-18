package com.hq.iol.config;

import java.util.LinkedHashMap;
import java.util.Map;

/** 配置键常量与默认值。键名风格：设备.参数。 */
public final class ConfigKeys {

    public static final String PRINTER_HOST = "printer.host";
    public static final String PRINTER_PORT = "printer.port";
    public static final String PRINTER_DPI = "printer.dpi";
    public static final String PRINTER_PROFILES = "printer.profiles.json";
    public static final String PRINTER_ACTIVE = "printer.active";
    public static final String SCALE_PORT = "scale.port";
    public static final String SCALE_PROFILES = "scale.profiles.json";
    public static final String SCALE_ACTIVE = "scale.active";
    public static final String SCALE_READ_TIMEOUT_MS = "scale.readTimeoutMs";
    public static final String LASER_SDK_DIRECTORY = "laser.sdkDirectory";
    public static final String LASER_EZD_DIRECTORY = "laser.ezd.directory";
    public static final String LASER_TEMPLATE = "laser.template";
    public static final String LASER_TEST_MODE = "laser.testMode";
    public static final String LASER_MARK_TIMEOUT_MS = "laser.markTimeoutMs";
    public static final String LASER_TRANSFORM_GLOBAL = "laser.transform.global";
    public static final String LASER_VARIABLE_DEFAULT_PREFIX = "laser.variable.default.";
    public static final String LASER_REMOTE_URL = "laser.remote.url";
    public static final String LASER_SERVER_HOST = "laser.server.host";
    public static final String LASER_SERVER_PORT = "laser.server.port";
    public static final String PLC_ENABLED = "plc.enabled";
    public static final String PLC_HOST = "plc.host";
    public static final String PLC_PORT = "plc.port";
    public static final String PLC_UNIT_ID = "plc.unitId";
    public static final String PLC_TIMEOUT_MS = "plc.timeoutMs";
    public static final String VISION_ENABLED = "vision.enabled";
    public static final String VISION_HOST = "vision.host";
    public static final String VISION_PORT = "vision.port";
    public static final String WORKFLOW_ENABLED = "workflow.enabled";
    public static final String WORKFLOW_POLL_MS = "workflow.pollMs";
    public static final String VISION_NG_TIMEOUT_SECONDS = "vision.ngTimeoutSeconds";
    public static final String PRODUCTION_JDBC_URL = "production.jdbcUrl";
    public static final String PRODUCTION_JDBC_USER = "production.jdbcUser";
    public static final String PRODUCTION_JDBC_PASSWORD = "production.jdbcPassword";

    public static final Map<String, String> DEFAULTS = new LinkedHashMap<>();

    static {
        DEFAULTS.put(PRINTER_HOST, "192.168.1.100");
        DEFAULTS.put(PRINTER_PORT, "9100");
        DEFAULTS.put(PRINTER_DPI, "600"); // 旧模板未设置 DPI 时的回退值
        DEFAULTS.put(PRINTER_PROFILES, "");
        DEFAULTS.put(PRINTER_ACTIVE, "default");
        DEFAULTS.put(SCALE_PORT, "");
        DEFAULTS.put(SCALE_PROFILES, "");
        DEFAULTS.put(SCALE_ACTIVE, "");
        DEFAULTS.put(SCALE_READ_TIMEOUT_MS, "3000");
        DEFAULTS.put(LASER_SDK_DIRECTORY, "");
        DEFAULTS.put(LASER_EZD_DIRECTORY, "");
        DEFAULTS.put(LASER_TEMPLATE, "");
        DEFAULTS.put(LASER_TEST_MODE, "true");
        DEFAULTS.put(LASER_MARK_TIMEOUT_MS, "120000");
        DEFAULTS.put(LASER_TRANSFORM_GLOBAL, "{\"x\":0,\"y\":0,\"rotation\":0}");
        DEFAULTS.put(LASER_VARIABLE_DEFAULT_PREFIX + "power", "+20.0D");
        DEFAULTS.put(LASER_VARIABLE_DEFAULT_PREFIX + "diNo", "06912345678901");
        DEFAULTS.put(LASER_VARIABLE_DEFAULT_PREFIX + "serialNo", "2607301628");
        DEFAULTS.put(LASER_VARIABLE_DEFAULT_PREFIX + "productionDate", "2026-01-01");
        DEFAULTS.put(LASER_VARIABLE_DEFAULT_PREFIX + "expiryDate", "2031-01-01");
        DEFAULTS.put(LASER_REMOTE_URL, "http://192.168.100.120:8023");
        DEFAULTS.put(LASER_SERVER_HOST, "0.0.0.0");
        DEFAULTS.put(LASER_SERVER_PORT, "8023");
        DEFAULTS.put(PLC_ENABLED, "false");
        DEFAULTS.put(PLC_HOST, "192.168.100.100");
        DEFAULTS.put(PLC_PORT, "502");
        DEFAULTS.put(PLC_UNIT_ID, "1");
        DEFAULTS.put(PLC_TIMEOUT_MS, "2000");
        DEFAULTS.put(VISION_ENABLED, "false");
        DEFAULTS.put(VISION_HOST, "127.0.0.1");
        DEFAULTS.put(VISION_PORT, "8022");
        DEFAULTS.put(WORKFLOW_ENABLED, "false");
        DEFAULTS.put(WORKFLOW_POLL_MS, "200");
        DEFAULTS.put(VISION_NG_TIMEOUT_SECONDS, "86400");
        DEFAULTS.put(PRODUCTION_JDBC_URL, "jdbc:sqlite:data/production.db");
        DEFAULTS.put(PRODUCTION_JDBC_USER, "");
        DEFAULTS.put(PRODUCTION_JDBC_PASSWORD, "");
    }

    private ConfigKeys() {
    }
}
