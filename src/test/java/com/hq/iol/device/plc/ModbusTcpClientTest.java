package com.hq.iol.device.plc;

import io.vertx.core.Vertx;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ModbusTcpClientTest {

    private Vertx vertx;

    @BeforeEach
    void setUp() {
        vertx = Vertx.vertx();
    }

    @AfterEach
    void tearDown() throws Exception {
        vertx.close().toCompletionStage().toCompletableFuture().get();
    }

    @Test
    void 读取线圈和离散量按Modbus位顺序解包() throws Exception {
        try (FakePlcServer server = new FakePlcServer();
             ModbusTcpClient client = client(server)) {
            assertThat(client.readCoils(0, 10)).containsExactly(
                    true, false, true, false, true, false, true, false, true, false);
            assertThat(client.readDiscreteInputs(16, 8)).containsExactly(
                    true, false, true, false, true, false, true, false);
        }
    }

    @Test
    void 读取保持和输入寄存器使用无符号16位数值() throws Exception {
        try (FakePlcServer server = new FakePlcServer();
             ModbusTcpClient client = client(server)) {
            assertThat(client.readHoldingRegisters(0, 3)).containsExactly(100, 101, 102);
            assertThat(client.readInputRegisters(2, 2)).containsExactly(202, 203);
        }
    }

    @Test
    void 写单线圈和单寄存器校验回显() throws Exception {
        try (FakePlcServer server = new FakePlcServer();
             ModbusTcpClient client = client(server)) {
            client.writeSingleCoil(7, true);
            assertThat(server.lastPdu()).containsExactly(5, 0, 7, 0xFF, 0);
            client.writeSingleRegister(20, 0x1234);
            assertThat(server.lastPdu()).containsExactly(6, 0, 20, 0x12, 0x34);
        }
    }

    @Test
    void 批量写寄存器按功能16发送重量数据() throws Exception {
        try (FakePlcServer server = new FakePlcServer();
             ModbusTcpClient client = client(server)) {
            client.writeMultipleRegisters(212, new int[] {0x70A4, 0x4145});
            assertThat(server.lastPdu()).containsExactly(16, 0, 212, 0, 2, 4,
                    0x70, 0xA4, 0x41, 0x45);
        }
    }

    @Test
    void PLC异常响应保留异常码和含义() throws Exception {
        try (FakePlcServer server = new FakePlcServer();
             ModbusTcpClient client = client(server)) {
            server.exception = true;
            assertThatThrownBy(() -> client.readHoldingRegisters(0, 1))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("异常码 2")
                    .hasMessageContaining("非法数据地址");
        }
    }

    @Test
    void 无应答时有界超时() throws Exception {
        try (FakePlcServer server = new FakePlcServer();
             ModbusTcpClient client = client(server)) {
            server.respond = false;
            assertThatThrownBy(() -> client.readCoils(0, 1))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("超时");
        }
    }

    private ModbusTcpClient client(FakePlcServer server) {
        return new ModbusTcpClient(vertx,
                new PlcProfile("127.0.0.1", server.port(), 1, 300, true));
    }

    private static final class FakePlcServer implements AutoCloseable {
        private final ServerSocket server;
        private final Thread thread;
        private volatile boolean respond = true;
        private volatile boolean exception;
        private volatile byte[] lastPdu = new byte[0];

        private FakePlcServer() throws IOException {
            server = new ServerSocket(0);
            thread = new Thread(this::serve);
            thread.setDaemon(true);
            thread.start();
        }

        private int port() {
            return server.getLocalPort();
        }

        private byte[] lastPdu() {
            return lastPdu;
        }

        private void serve() {
            try {
                while (!server.isClosed()) {
                    try (Socket socket = server.accept()) {
                        DataInputStream in = new DataInputStream(socket.getInputStream());
                        OutputStream out = socket.getOutputStream();
                        while (!socket.isClosed()) {
                            int transaction = in.readUnsignedShort();
                            in.readUnsignedShort();
                            int length = in.readUnsignedShort();
                            int unit = in.readUnsignedByte();
                            byte[] pdu = in.readNBytes(length - 1);
                            lastPdu = pdu;
                            if (!respond) {
                                continue;
                            }
                            byte[] responsePdu = response(pdu);
                            ByteArrayOutputStream frame = new ByteArrayOutputStream();
                            frame.write(transaction >>> 8);
                            frame.write(transaction & 0xFF);
                            frame.write(0);
                            frame.write(0);
                            int responseLength = responsePdu.length + 1;
                            frame.write(responseLength >>> 8);
                            frame.write(responseLength & 0xFF);
                            frame.write(unit);
                            frame.write(responsePdu);
                            out.write(frame.toByteArray());
                            out.flush();
                        }
                    }
                }
            } catch (IOException ignored) {
                // 测试结束关闭监听 socket
            }
        }

        private byte[] response(byte[] pdu) {
            if (exception) {
                return new byte[] {(byte) (pdu[0] | 0x80), 2};
            }
            int function = pdu[0] & 0xFF;
            if (function == 1 || function == 2) {
                int count = ((pdu[3] & 0xFF) << 8) | (pdu[4] & 0xFF);
                int bytes = (count + 7) / 8;
                byte[] response = new byte[bytes + 2];
                response[0] = pdu[0];
                response[1] = (byte) bytes;
                for (int i = 0; i < bytes; i++) {
                    response[2 + i] = 0x55;
                }
                return response;
            }
            if (function == 3 || function == 4) {
                int address = ((pdu[1] & 0xFF) << 8) | (pdu[2] & 0xFF);
                int count = ((pdu[3] & 0xFF) << 8) | (pdu[4] & 0xFF);
                byte[] response = new byte[count * 2 + 2];
                response[0] = pdu[0];
                response[1] = (byte) (count * 2);
                int base = function == 3 ? 100 : 200;
                for (int i = 0; i < count; i++) {
                    int value = base + address + i;
                    response[2 + i * 2] = (byte) (value >>> 8);
                    response[3 + i * 2] = (byte) value;
                }
                return response;
            }
            if (function == 16) {
                return new byte[] {pdu[0], pdu[1], pdu[2], pdu[3], pdu[4]};
            }
            return pdu;
        }

        @Override
        public void close() throws IOException {
            server.close();
        }
    }
}
