package com.hq.iol.device.plc;

import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.net.NetClient;
import io.vertx.core.net.NetClientOptions;
import io.vertx.core.net.NetSocket;

import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** 标准 Modbus TCP 客户端，支持常用线圈、离散量和寄存器读写。 */
public final class ModbusTcpClient implements AutoCloseable {

    private final Vertx vertx;
    private final String host;
    private final int port;
    private final int unitId;
    private final int timeoutMs;
    private NetClient client;
    private NetSocket socket;
    private int transactionId;

    public ModbusTcpClient(Vertx vertx, PlcProfile profile) {
        this(vertx, profile.host(), profile.port(), profile.unitId(), profile.timeoutMs());
    }

    public ModbusTcpClient(Vertx vertx, String host, int port, int unitId, int timeoutMs) {
        this.vertx = vertx;
        this.host = host;
        this.port = port;
        this.unitId = unitId;
        this.timeoutMs = timeoutMs;
    }

    public void connect() throws IOException {
        if (socket != null) {
            return;
        }
        client = vertx.createNetClient(new NetClientOptions()
                .setConnectTimeout(timeoutMs)
                .setReuseAddress(true)
                .setTcpNoDelay(true));
        try {
            socket = await(client.connect(port, host).toCompletionStage(),
                    timeoutMs + 500L, "PLC 连接失败: " + host);
        } catch (IOException | RuntimeException e) {
            client.close();
            client = null;
            throw e;
        }
    }

    public synchronized boolean[] readCoils(int address, int count) throws IOException {
        return readBits(1, address, count);
    }

    public synchronized boolean[] readDiscreteInputs(int address, int count) throws IOException {
        return readBits(2, address, count);
    }

    public synchronized int[] readHoldingRegisters(int address, int count) throws IOException {
        return readRegisters(3, address, count);
    }

    public synchronized int[] readInputRegisters(int address, int count) throws IOException {
        return readRegisters(4, address, count);
    }

    public synchronized void writeSingleCoil(int address, boolean value) throws IOException {
        validateAddress(address);
        byte[] response = request(new byte[] {5, high(address), low(address),
                (byte) (value ? 0xFF : 0), 0});
        if (!Arrays.equals(response, new byte[] {5, high(address), low(address),
                (byte) (value ? 0xFF : 0), 0})) {
            throw new IOException("PLC 写线圈应答与请求不一致");
        }
    }

    public synchronized void writeSingleRegister(int address, int value) throws IOException {
        validateAddress(address);
        validateValue(value);
        byte[] response = request(new byte[] {6, high(address), low(address), high(value), low(value)});
        if (!Arrays.equals(response, new byte[] {6, high(address), low(address), high(value), low(value)})) {
            throw new IOException("PLC 写寄存器应答与请求不一致");
        }
    }

    public synchronized void writeMultipleRegisters(int address, int[] values) throws IOException {
        validateAddress(address);
        if (values == null || values.length == 0 || values.length > 123) {
            throw new IllegalArgumentException("写寄存器数量必须在 1–123 之间");
        }
        byte[] pdu = new byte[6 + values.length * 2];
        pdu[0] = 16;
        pdu[1] = high(address);
        pdu[2] = low(address);
        pdu[3] = high(values.length);
        pdu[4] = low(values.length);
        pdu[5] = (byte) (values.length * 2);
        for (int i = 0; i < values.length; i++) {
            validateValue(values[i]);
            pdu[6 + i * 2] = high(values[i]);
            pdu[7 + i * 2] = low(values[i]);
        }
        byte[] response = request(pdu);
        if (!Arrays.equals(response, new byte[] {16, high(address), low(address),
                high(values.length), low(values.length)})) {
            throw new IOException("PLC 批量写寄存器应答与请求不一致");
        }
    }

    private boolean[] readBits(int function, int address, int count) throws IOException {
        validateAddress(address);
        validateCount(count, 2000);
        byte[] response = request(new byte[] {(byte) function, high(address), low(address), high(count), low(count)});
        int byteCount = (count + 7) / 8;
        requireDataLength(response, byteCount, "位数据");
        boolean[] values = new boolean[count];
        for (int i = 0; i < count; i++) {
            values[i] = (response[2 + i / 8] & (1 << (i % 8))) != 0;
        }
        return values;
    }

    private int[] readRegisters(int function, int address, int count) throws IOException {
        validateAddress(address);
        validateCount(count, 125);
        byte[] response = request(new byte[] {(byte) function, high(address), low(address), high(count), low(count)});
        requireDataLength(response, count * 2, "寄存器数据");
        int[] values = new int[count];
        for (int i = 0; i < count; i++) {
            values[i] = ((response[2 + i * 2] & 0xFF) << 8) | (response[3 + i * 2] & 0xFF);
        }
        return values;
    }

    private byte[] request(byte[] pdu) throws IOException {
        connect();
        int id = transactionId;
        transactionId = (transactionId + 1) & 0xFFFF;
        Buffer packet = Buffer.buffer();
        appendShort(packet, id);
        appendShort(packet, 0);
        appendShort(packet, pdu.length + 1);
        packet.appendByte((byte) unitId).appendBytes(pdu);

        CompletableFuture<byte[]> response = new CompletableFuture<>();
        Buffer received = Buffer.buffer();
        int[] expectedLength = {-1};
        socket.handler(buffer -> {
            received.appendBuffer(buffer);
            if (expectedLength[0] < 0 && received.length() >= 6) {
                expectedLength[0] = 6 + received.getUnsignedShort(4);
            }
            if (expectedLength[0] >= 7 && received.length() >= expectedLength[0]) {
                response.complete(received.getBuffer(0, expectedLength[0]).getBytes());
            }
        });
        socket.exceptionHandler(response::completeExceptionally);
        socket.closeHandler(v -> response.completeExceptionally(new IOException("PLC 连接已关闭: " + host)));
        await(socket.write(packet).toCompletionStage(), timeoutMs, "PLC 请求发送失败");
        byte[] frame = await(response, timeoutMs, "PLC 应答超时");
        validateFrame(frame, id, pdu[0]);
        return Arrays.copyOfRange(frame, 7, frame.length);
    }

    private void validateFrame(byte[] frame, int expectedId, byte expectedFunction) throws IOException {
        if (frame.length < 9 || ((frame[0] & 0xFF) << 8 | (frame[1] & 0xFF)) != expectedId
                || frame[2] != 0 || frame[3] != 0 || (frame[6] & 0xFF) != unitId) {
            throw new IOException("PLC 应答帧头不匹配");
        }
        if ((frame[7] & 0xFF) == ((expectedFunction | 0x80) & 0xFF)) {
            int code = frame[8] & 0xFF;
            throw new IOException("PLC 返回异常码 " + code + "（" + exceptionText(code) + "）");
        }
        if (frame[7] != expectedFunction) {
            throw new IOException("PLC 应答功能码不匹配: " + (frame[7] & 0xFF));
        }
    }

    private static void requireDataLength(byte[] response, int expected, String what) throws IOException {
        if (response.length < 2 || (response[1] & 0xFF) != expected || response.length != expected + 2) {
            throw new IOException("PLC " + what + "长度不正确: 期望数据字节=" + expected
                    + ", 声明字节=" + (response.length < 2 ? "缺失" : response[1] & 0xFF)
                    + ", 实际 PDU 长度=" + response.length);
        }
    }

    private static String exceptionText(int code) {
        return switch (code) {
            case 1 -> "非法功能";
            case 2 -> "非法数据地址";
            case 3 -> "非法数据值";
            case 4 -> "设备故障";
            case 6 -> "设备忙";
            default -> "Modbus 异常";
        };
    }

    private static void validateAddress(int address) {
        if (address < 0 || address > 65535) {
            throw new IllegalArgumentException("Modbus 地址必须在 0–65535 之间");
        }
    }

    private static void validateCount(int count, int max) {
        if (count <= 0 || count > max) {
            throw new IllegalArgumentException("读取数量必须在 1–" + max + " 之间");
        }
    }

    private static void validateValue(int value) {
        if (value < 0 || value > 65535) {
            throw new IllegalArgumentException("寄存器值必须在 0–65535 之间");
        }
    }

    private static void appendShort(Buffer buffer, int value) {
        buffer.appendByte(high(value)).appendByte(low(value));
    }

    private static byte high(int value) {
        return (byte) ((value >>> 8) & 0xFF);
    }

    private static byte low(int value) {
        return (byte) (value & 0xFF);
    }

    private static <T> T await(CompletionStage<T> stage, long timeoutMs, String action) throws IOException {
        try {
            return stage.toCompletableFuture().get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new IOException(action + "（" + timeoutMs + " ms 超时）", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            String detail = cause.getMessage() != null ? ": " + cause.getMessage() : "";
            throw new IOException(action + detail, cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(action + "（线程被中断）", e);
        }
    }

    @Override
    public void close() {
        if (socket != null) {
            socket.close();
            socket = null;
        }
        if (client != null) {
            client.close();
            client = null;
        }
    }
}
