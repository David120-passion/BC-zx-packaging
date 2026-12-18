package com.hq.iol.device.printer;

import io.vertx.core.Vertx;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TscPrinterDriverTest {

    private Vertx vertx;

    @BeforeEach
    void createVertx() {
        vertx = Vertx.vertx();
    }

    @AfterEach
    void closeVertx() throws Exception {
        vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @Test
    void 状态就绪时下发打印数据() throws Exception {
        try (FakeTscPrinterServer fake = new FakeTscPrinterServer()) {
            TscPrinterDriver d = new TscPrinterDriver(vertx, "127.0.0.1", fake.port(), 1000);
            d.print("SIZE 60 mm,40 mm\r\nPRINT 1,1\r\n");
            assertThat(fake.received())
                    .isEqualTo("SIZE 60 mm,40 mm\r\nPRINT 1,1\r\n".getBytes(StandardCharsets.UTF_8));
        }
    }

    @Test
    void 位图按真实二进制数据下发() throws Exception {
        try (FakeTscPrinterServer fake = new FakeTscPrinterServer()) {
            TscPrinterDriver d = new TscPrinterDriver(vertx, "127.0.0.1", fake.port(), 1000);
            d.print("BITMAP 0,0,3,1,0,80FF01\r\nPRINT 1,1\r\n");
            java.io.ByteArrayOutputStream expected = new java.io.ByteArrayOutputStream();
            expected.write("BITMAP 0,0,3,1,0,".getBytes(StandardCharsets.UTF_8));
            expected.write(0x80);
            expected.write(0xFF);
            expected.write(0x01);
            expected.write("\r\nPRINT 1,1\r\n".getBytes(StandardCharsets.UTF_8));
            assertThat(fake.received()).isEqualTo(expected.toByteArray());
        }
    }

    @Test
    void 包装打印等待停止走纸且相同标签只发打印指令() throws Exception {
        try (FakeTscPrinterServer fake = new FakeTscPrinterServer()) {
            fake.setPrintFeedback(0x20, true);
            String first = "CLS\r\nBAR 0,0,1,1\r\nPRINT 1,1\r\n";
            String second = first.replace("BAR 0,0", "BAR 1,0");
            try (TscPrinterDriver d = new TscPrinterDriver(vertx, "127.0.0.1", fake.port(), 1000)) {
                d.printAndWait(first);
                int firstQueries = fake.statusQueries();
                assertThat(firstQueries).isGreaterThanOrEqualTo(4);
                d.printAndWait(first);
                d.printAndWait(second);
                assertThat(fake.statusQueries()).isGreaterThanOrEqualTo(firstQueries + 8);
            }
            String sent = new String(fake.received(), StandardCharsets.US_ASCII);
            assertThat(sent.replaceAll("EOJ\\r\\nOUT \"\\{IOL-\";\"[0-9a-f]+\\}\"\\r\\n", ""))
                    .isEqualTo(first + "PRINT 1,1\r\n" + second);
        }
    }

    @Test
    void 没有任务标记时可通过打印到就绪确认完成() throws Exception {
        try (FakeTscPrinterServer fake = new FakeTscPrinterServer();
             TscPrinterDriver d = new TscPrinterDriver(vertx, "127.0.0.1", fake.port(), 1000)) {
            fake.setPrintFeedback(0x20, false);
            d.printAndWait("CLS\r\nPRINT 1,1\r\n");
            assertThat(fake.statusQueries()).isGreaterThanOrEqualTo(4);
        }
    }

    @Test
    void 未采到打印中但收到本任务标记时可结合稳定就绪确认() throws Exception {
        try (FakeTscPrinterServer fake = new FakeTscPrinterServer();
             TscPrinterDriver d = new TscPrinterDriver(vertx, "127.0.0.1", fake.port(), 1000)) {
            fake.setPrintFeedback(0x00, true);
            d.printAndWait("CLS\r\nPRINT 1,1\r\n");
            assertThat(fake.statusQueries()).isGreaterThanOrEqualTo(4);
        }
    }

    @Test
    void 仅有就绪状态和其他任务标记时无法确认本次打印() throws Exception {
        try (FakeTscPrinterServer fake = new FakeTscPrinterServer();
             TscPrinterDriver d = new TscPrinterDriver(vertx, "127.0.0.1", fake.port(), 1000)) {
            fake.setPrintFeedback(0x00, false);
            assertThatThrownBy(() -> d.printAndWait("CLS\r\nPRINT 1,1\r\n"))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("打印完成确认超时");
        }
    }

    @Test
    void 首张打印丢失状态回包但收到任务完成标记时确认成功() throws Exception {
        try (FakeTscPrinterServer fake = new FakeTscPrinterServer();
             TscPrinterDriver driver = new TscPrinterDriver(vertx, "127.0.0.1", fake.port(), 1000)) {
            fake.setPrintFeedback(0, true);
            fake.dropPrintStatus();

            driver.printAndWait("CLS\r\nPRINT 1,1\r\n");

            assertThat(new String(fake.received(), StandardCharsets.US_ASCII).split("PRINT 1,1"))
                    .hasSize(2);
        }
    }

    @Test
    void 即使已收到任务标记出纸故障也会报错() throws Exception {
        try (FakeTscPrinterServer fake = new FakeTscPrinterServer();
             TscPrinterDriver d = new TscPrinterDriver(vertx, "127.0.0.1", fake.port(), 1000)) {
            fake.setPrintFeedback(0x04, true);
            assertThatThrownBy(() -> d.printAndWait("CLS\r\nPRINT 1,1\r\n"))
                    .isInstanceOf(TscPrinterDriver.PrinterNotReadyException.class)
                    .hasMessageContaining("缺纸");
            assertThat(fake.statusQueries()).isEqualTo(2);
        }
    }

    @Test
    void 状态非就绪时拒绝下发并抛异常() throws Exception {
        try (FakeTscPrinterServer fake = new FakeTscPrinterServer()) {
            fake.setStatus(0x04);
            TscPrinterDriver d = new TscPrinterDriver(vertx, "127.0.0.1", fake.port(), 1000);
            assertThatThrownBy(() -> d.print("PRINT 1\r\n"))
                    .isInstanceOf(TscPrinterDriver.PrinterNotReadyException.class)
                    .hasMessageContaining("缺纸");
            assertThat(fake.received()).isEmpty();
        }
    }

    @Test
    void 查询状态返回原始字节() throws Exception {
        try (FakeTscPrinterServer fake = new FakeTscPrinterServer()) {
            fake.setStatus(0x10);
            TscPrinterDriver d = new TscPrinterDriver(vertx, "127.0.0.1", fake.port(), 1000);
            assertThat(d.queryStatus()).isEqualTo(0x10);
        }
    }

    @Test
    void 状态查询等待固件慢于两秒应答() throws Exception {
        try (SlowStatusServer slow = new SlowStatusServer(2100, 0)) {
            TscPrinterDriver d = new TscPrinterDriver(vertx, "127.0.0.1", slow.port(), 1000);
            assertThat(d.queryStatus()).isZero();
        }
    }

    @Test
    void 出纸状态慢于两秒仍等待真实打印完成() throws Exception {
        try (SlowStatusServer slow = new SlowStatusServer(0, 2100);
             TscPrinterDriver d = new TscPrinterDriver(vertx, "127.0.0.1", slow.port(), 1000)) {
            d.printAndWait("CLS\r\nPRINT 1,1\r\n");
            assertThat(slow.statusQueries()).isGreaterThanOrEqualTo(4);
        }
    }

    @Test
    void 无状态应答时抛出IOException() {
        try (FakeTscPrinterServer fake = new FakeTscPrinterServer()) {
            fake.setRespond(false);
            TscPrinterDriver d = new TscPrinterDriver(vertx, "127.0.0.1", fake.port(), 1000);
            assertThatThrownBy(d::queryStatus)
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("状态");
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void 探测返回就绪状态() throws Exception {
        try (FakeTscPrinterServer fake = new FakeTscPrinterServer()) {
            TscPrinterDriver d = new TscPrinterDriver(vertx, "127.0.0.1", fake.port(), 1000);
            PrinterProbe probe = d.probe();
            assertThat(probe.tcpConnected()).isTrue();
            assertThat(probe.status()).isEqualTo(0);
        }
    }

    @Test
    void 无应答仍属于Tcp已连接() throws Exception {
        try (FakeTscPrinterServer fake = new FakeTscPrinterServer()) {
            fake.setRespond(false);
            TscPrinterDriver d = new TscPrinterDriver(vertx, "127.0.0.1", fake.port(), 1000);
            PrinterProbe probe = d.probe();
            assertThat(probe.tcpConnected()).isTrue();
            assertThat(probe.status()).isNull();
        }
    }

    @Test
    void 连接失败时探测为离线() {
        TscPrinterDriver d = new TscPrinterDriver(vertx, "127.0.0.1", 1, 300);
        PrinterProbe probe = d.probe();
        assertThat(probe.tcpConnected()).isFalse();
        assertThat(probe.status()).isNull();
    }

    @Test
    void 连接不上抛IOException() {
        TscPrinterDriver d = new TscPrinterDriver(vertx, "127.0.0.1", 1, 300);
        assertThatThrownBy(() -> d.print("PRINT 1\r\n")).isInstanceOf(IOException.class);
    }

    private static final class SlowStatusServer implements AutoCloseable {
        private final ServerSocket server;
        private final long initialDelayMs;
        private final long printDelayMs;
        private volatile int statusQueries;

        private SlowStatusServer(long initialDelayMs, long printDelayMs) throws IOException {
            this.server = new ServerSocket(0);
            this.initialDelayMs = initialDelayMs;
            this.printDelayMs = printDelayMs;
            Thread thread = new Thread(this::serve);
            thread.setDaemon(true);
            thread.start();
        }

        private int port() {
            return server.getLocalPort();
        }

        private int statusQueries() {
            return statusQueries;
        }

        private void serve() {
            try (Socket socket = server.accept()) {
                InputStream in = socket.getInputStream();
                OutputStream out = socket.getOutputStream();
                StringBuilder command = new StringBuilder();
                boolean printed = false;
                boolean firstPrintQuery = true;
                int value;
                while ((value = in.read()) >= 0) {
                    if (value == 0x1B) {
                        in.read();
                        if (in.read() != '?') continue;
                        statusQueries++;
                        if (!pause(printed ? printDelayMs : initialDelayMs)) return;
                        out.write(printed && firstPrintQuery ? 0x20 : 0x00);
                        if (printed) firstPrintQuery = false;
                        out.flush();
                        continue;
                    }
                    command.append((char) value);
                    if (value == '\n') {
                        if (command.toString().strip().equals("PRINT 1,1")) printed = true;
                        command.setLength(0);
                    }
                }
            } catch (IOException ignored) {
            }
        }

        private static boolean pause(long millis) {
            if (millis <= 0) return true;
            try {
                Thread.sleep(millis);
                return true;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }

        @Override
        public void close() throws IOException {
            server.close();
        }
    }
}
