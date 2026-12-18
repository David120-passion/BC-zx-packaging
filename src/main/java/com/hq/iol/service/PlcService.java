package com.hq.iol.service;

import com.hq.iol.config.ConfigKeys;
import com.hq.iol.config.ConfigService;
import com.hq.iol.device.plc.ModbusTcpClient;
import com.hq.iol.device.plc.PlcProfile;
import io.vertx.core.Vertx;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.nio.ByteBuffer;

@Service
public class PlcService {

    private final ConfigService config;
    private final Vertx vertx;

    public PlcService(ConfigService config, Vertx vertx) {
        this.config = config;
        this.vertx = vertx;
    }

    public PlcProfile profile() {
        String host = config.get(ConfigKeys.PLC_HOST);
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("PLC 主机地址不能为空");
        }
        int port = number(ConfigKeys.PLC_PORT, 1, 65535);
        int unitId = number(ConfigKeys.PLC_UNIT_ID, 0, 247);
        int timeout = number(ConfigKeys.PLC_TIMEOUT_MS, 100, 60000);
        return new PlcProfile(host.trim(), port, unitId, timeout,
                Boolean.parseBoolean(config.get(ConfigKeys.PLC_ENABLED)));
    }

    public String testConnection() throws IOException {
        PlcProfile profile = profile();
        try (ModbusTcpClient client = new ModbusTcpClient(vertx, profile)) {
            client.connect();
            return "PLC 连接成功: " + profile.host() + ":" + profile.port()
                    + "，站号 " + profile.unitId();
        }
    }

    public boolean[] readCoils(int address, int count) throws IOException {
        return call(client -> client.readCoils(address, count));
    }

    public boolean[] readDiscreteInputs(int address, int count) throws IOException {
        return call(client -> client.readDiscreteInputs(address, count));
    }

    public int[] readHoldingRegisters(int address, int count) throws IOException {
        return call(client -> client.readHoldingRegisters(address, count));
    }

    public int[] readInputRegisters(int address, int count) throws IOException {
        return call(client -> client.readInputRegisters(address, count));
    }

    public void writeSingleCoil(int address, boolean value) throws IOException {
        call(client -> {
            client.writeSingleCoil(address, value);
            return null;
        });
    }

    public void writeSingleRegister(int address, int value) throws IOException {
        call(client -> {
            client.writeSingleRegister(address, value);
            return null;
        });
    }

    public void writeMultipleRegisters(int address, int[] values) throws IOException {
        call(client -> {
            client.writeMultipleRegisters(address, values);
            return null;
        });
    }

    public void writeScaledInteger(int address, BigDecimal weight) throws IOException {
        writeMultipleRegisters(address, scaledWeightRegisters(weight));
    }

    public void writeReal(int address, BigDecimal weight) throws IOException {
        writeMultipleRegisters(address, realRegisters(weight));
    }

    public void writeDouble(int address, double value) throws IOException {
        writeMultipleRegisters(address, doubleRegisters(value));
    }

    public String readSerialNo(int address) throws IOException {
        return serialNo(readHoldingRegisters(address, 4));
    }

    static String serialNo(int[] registers) {
        if (registers == null || registers.length != 4) {
            throw new IllegalArgumentException("ULINT 序列号必须包含四个寄存器");
        }
        BigInteger value = BigInteger.ZERO;
        for (int i = registers.length - 1; i >= 0; i--) {
            value = value.shiftLeft(16).or(BigInteger.valueOf(registers[i]));
        }
        return value.toString();
    }

    static int[] realRegisters(BigDecimal weight) {
        if (weight == null) {
            throw new IllegalArgumentException("重量不能为空");
        }
        float value = weight.floatValue();
        if (!Float.isFinite(value)) {
            throw new IllegalArgumentException("重量超出 REAL 范围: " + weight);
        }
        int bits = Float.floatToRawIntBits(value);
        return new int[]{bits & 0xFFFF, bits >>> 16};
    }

    static int[] scaledWeightRegisters(BigDecimal weight) {
        if (weight == null) {
            throw new IllegalArgumentException("重量不能为空");
        }
        final int scaled;
        try {
            scaled = weight.movePointRight(2).setScale(0, RoundingMode.HALF_UP).intValueExact();
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("重量×100后超出有符号 INT16 范围: " + weight, e);
        }
        if (scaled < -32768 || scaled > 32767) {
            throw new IllegalArgumentException("重量×100后超出有符号 INT16 范围: " + weight);
        }
        return new int[]{scaled & 0xFFFF};
    }

    static int[] doubleRegisters(double value) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("重量必须为有限数值");
        }
        byte[] bytes = ByteBuffer.allocate(8).putDouble(value).array();
        int[] registers = new int[4];
        for (int i = 0; i < registers.length; i++) {
            registers[i] = ((bytes[i * 2] & 0xFF) << 8) | (bytes[i * 2 + 1] & 0xFF);
        }
        return registers;
    }

    private <T> T call(PlcAction<T> action) throws IOException {
        PlcProfile profile = profile();
        if (!profile.enabled()) {
            throw new IllegalStateException("PLC 通信未启用，请先在系统配置中启用并保存");
        }
        try (ModbusTcpClient client = new ModbusTcpClient(vertx, profile)) {
            client.connect();
            return action.run(client);
        }
    }

    private int number(String key, int min, int max) {
        int value;
        try {
            value = config.getInt(key);
        } catch (Exception e) {
            throw new IllegalArgumentException("配置 " + key + " 必须为整数", e);
        }
        if (value < min || value > max) {
            throw new IllegalArgumentException("配置 " + key + " 必须在 " + min + "–" + max + " 之间");
        }
        return value;
    }

    @FunctionalInterface
    private interface PlcAction<T> {
        T run(ModbusTcpClient client) throws IOException;
    }
}
