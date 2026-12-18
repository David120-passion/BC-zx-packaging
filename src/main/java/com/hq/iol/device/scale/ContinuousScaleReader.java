package com.hq.iol.device.scale;

import com.fazecast.jSerialComm.SerialPort;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ContinuousScaleReader implements AutoCloseable {

    private static final Pattern WEIGHT = Pattern.compile(
            "WT:\\s*([+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+))\\s*([A-Za-z]+)");
    private static final BigDecimal STABLE_TOLERANCE = new BigDecimal("0.01");

    private final SerialPort port;
    private final int address;
    private final LineBuffer buffer = new LineBuffer();

    private ContinuousScaleReader(SerialPort port, int address) {
        this.port = port;
        this.address = address;
    }

    public static ContinuousScaleReader open(ScaleProfile profile) throws IOException {
        SerialPort port = SerialPort.getCommPort(profile.port());
        port.setComPortParameters(profile.baud(), 8, SerialPort.ONE_STOP_BIT, SerialPort.NO_PARITY);
        port.setFlowControl(SerialPort.FLOW_CONTROL_DISABLED);
        port.setComPortTimeouts(SerialPort.TIMEOUT_READ_SEMI_BLOCKING, 200, 1500);
        if (!port.openPort()) {
            throw new IOException("串口打开失败: " + profile.port()
                    + "，请关闭其他串口工具并检查设备是否已连接");
        }
        return new ContinuousScaleReader(port, profile.address());
    }

    static ContinuousScaleReader fromPort(SerialPort port, int address) {
        return new ContinuousScaleReader(port, address);
    }

    public BigDecimal readCurrentWeight(Duration timeout) throws IOException, ScaleTimeoutException {
        return read(timeout, false);
    }

    public BigDecimal readStableWeight(Duration timeout) throws IOException, ScaleTimeoutException {
        return read(timeout, true);
    }

    private BigDecimal read(Duration timeout, boolean requireStable) throws IOException, ScaleTimeoutException {
        if (address == 0) {
            throw new IOException("广播地址 000 不返回数据，请将本机地址设为与秤一致的 001–255");
        }
        Instant deadline = Instant.now().plus(timeout);
        buffer.reset();
        send('P');
        BigDecimal previous = null;
        while (Instant.now().isBefore(deadline)) {
            String line = buffer.pollLine();
            if (line == null) {
                readChunk();
                continue;
            }
            String field = line.strip();
            if (field.isEmpty()) {
                continue;
            }
            Matcher matcher = WEIGHT.matcher(field);
            if (!matcher.matches()) {
                continue;
            }
            if (!"g".equalsIgnoreCase(matcher.group(2))) {
                throw new IOException("电子秤单位不是克，当前为: " + matcher.group(2));
            }
            BigDecimal current = new BigDecimal(matcher.group(1));
            if (!requireStable) {
                return current;
            }
            if (previous != null && current.subtract(previous).abs().compareTo(STABLE_TOLERANCE) <= 0) {
                return current;
            }
            previous = current;
        }
        throw new ScaleTimeoutException(timeout);
    }

    private void send(char command) throws IOException {
        byte[] data = (String.format("%03d", address) + command).getBytes(StandardCharsets.US_ASCII);
        int written = port.writeBytes(data, data.length);
        if (written != data.length) {
            throw new IOException("串口指令写入失败，已写入 " + written + "/" + data.length + " 字节");
        }
    }

    private void readChunk() throws IOException {
        byte[] chunk = new byte[256];
        int count = port.readBytes(chunk, chunk.length);
        if (count < 0) {
            throw new IOException("串口读取失败，请检查电子秤连接");
        }
        if (count > 0) {
            buffer.feed(chunk, count);
        }
    }

    @Override
    public void close() {
        port.closePort();
    }
}
