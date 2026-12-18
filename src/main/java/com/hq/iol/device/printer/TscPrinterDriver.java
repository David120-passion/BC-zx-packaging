package com.hq.iol.device.printer;

import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.net.NetClient;
import io.vertx.core.net.NetClientOptions;
import io.vertx.core.net.NetSocket;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/** TSC 打印机网口传输通道，使用 Vert.x NetClient 实现短连接 RAW 9100 通信。 */
public final class TscPrinterDriver implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(TscPrinterDriver.class);
    private static final byte[] CMD_STATUS = {0x1B, 0x21, 0x3F};
    private static final int IO_TIMEOUT_MS = 2000;
    private static final int STATUS_RESPONSE_TIMEOUT_MS = 5000;
    private static final int PRINT_IO_TIMEOUT_MS = 10000;
    private static final int COMPLETION_TIMEOUT_MS = 10000;
    private static final int STATUS_POLL_MS = 50;
    private static final int READY_STABLE_MS = 250;
    private static final int PRINTING_STATUS = 0x20;
    private static final String PRINT_ONE = "PRINT 1,1\r\n";

    private final Vertx vertx;
    private final String host;
    private final int port;
    private final int connectTimeoutMs;
    private Connection printConnection;
    private String confirmedLabel;

    public TscPrinterDriver(Vertx vertx, String host, int port, int connectTimeoutMs) {
        this.vertx = vertx;
        this.host = host;
        this.port = port;
        this.connectTimeoutMs = connectTimeoutMs;
    }

    public int queryStatus() throws IOException {
        try (Connection connection = openConnection()) {
            return requestStatus(connection);
        }
    }

    /** 分别报告 TCP 连通性和 TSPL 状态，避免通用 TCP 服务被误判为离线。 */
    public PrinterProbe probe() {
        try (Connection connection = openConnection()) {
            try {
                return new PrinterProbe(true, requestStatus(connection));
            } catch (IOException | RuntimeException e) {
                return new PrinterProbe(true, null);
            }
        } catch (IOException | RuntimeException e) {
            return new PrinterProbe(false, null);
        }
    }

    /** 查询状态并打印。状态非就绪时抛 PrinterNotReadyException，不下发指令。 */
    public void print(String tspl) throws IOException, PrinterNotReadyException {
        long started = System.nanoTime();
        try (Connection connection = openConnection()) {
            long connected = System.nanoTime();
            int status = requestStatus(connection);
            long statusRead = System.nanoTime();
            log.info("标签打印机 TCP 连接耗时={} ms，读取设备状态耗时={} ms",
                    TimeUnit.NANOSECONDS.toMillis(connected - started),
                    TimeUnit.NANOSECONDS.toMillis(statusRead - connected));
            if (!PrinterStatus.isReady(status)) {
                throw new PrinterNotReadyException(status);
            }
            await(connection.socket().write(Buffer.buffer()
                            .appendBytes(TsplBinaryCodec.encode(tspl))).toCompletionStage(),
                    PRINT_IO_TIMEOUT_MS, "打印数据发送失败");
            log.info("标签打印机 TSPL 已发送，编码及发送耗时={} ms",
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - statusRead));
        }
    }

    /** PLC 单张打印。仅在当前连接已确认过同一图像时复用打印机缓存。 */
    public synchronized void printAndWait(String tspl) throws IOException, PrinterNotReadyException {
        if (!tspl.endsWith(PRINT_ONE)) {
            throw new IllegalArgumentException("PLC 打印仅支持单张标签");
        }
        try {
            long started = System.nanoTime();
            if (printConnection == null || printConnection.closed) {
                close();
                printConnection = openConnection();
            }
            NetSocket socket = printConnection.socket();
            int status = requestStatus(printConnection);
            if (!PrinterStatus.isReady(status)) {
                throw new PrinterNotReadyException(status);
            }

            boolean repeat = tspl.equals(confirmedLabel);
            String jobId = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
            PrintProgress progress = new PrintProgress("{IOL-" + jobId + "}");
            String job = (repeat ? PRINT_ONE : tspl) + "EOJ\r\nOUT \"{IOL-\";\"" + jobId + "}\"\r\n";
            CompletableFuture<Integer> firstStatus = receivePrintStatus(printConnection, progress);
            long ready = System.nanoTime();
            byte[] payload = TsplBinaryCodec.encode(job);
            await(socket.write(Buffer.buffer().appendBytes(payload)).toCompletionStage(),
                    PRINT_IO_TIMEOUT_MS, "打印数据发送失败");
            long sent = System.nanoTime();
            waitForPaperMotionToStop(printConnection, progress, firstStatus);
            if (printConnection != null) {
                confirmedLabel = tspl;
            }
            log.info("标签打印机任务 {} 完成，收到任务标记={}，复用图像缓存={}，字节数={}，"
                            + "连接及状态检查={} ms，编码及发送={} ms，等待出纸={} ms",
                    jobId, progress.markerSeen, repeat, payload.length, TimeUnit.NANOSECONDS.toMillis(ready - started),
                    TimeUnit.NANOSECONDS.toMillis(sent - ready),
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - sent));
        } catch (IOException | PrinterNotReadyException | RuntimeException e) {
            close();
            throw e;
        }
    }

    private CompletableFuture<Integer> receivePrintStatus(Connection connection, PrintProgress progress) {
        CompletableFuture<Integer> response = new CompletableFuture<>();
        receive(connection, response, buffer -> progress.accept(buffer, response));
        return response;
    }

    private void waitForPaperMotionToStop(Connection connection, PrintProgress progress,
                                          CompletableFuture<Integer> response)
            throws IOException, PrinterNotReadyException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(COMPLETION_TIMEOUT_MS);
        long readySince = 0;
        boolean printingSeen = false;
        int lastStatus = 0;
        while (System.nanoTime() < deadline) {
            boolean markerBeforeQuery = progress.markerSeen;
            await(connection.socket().write(Buffer.buffer().appendBytes(CMD_STATUS)).toCompletionStage(),
                    IO_TIMEOUT_MS, "出纸状态指令发送失败");
            long remainingMs = Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
            int status;
            try {
                status = await(response, remainingMs, "打印机出纸状态读取超时");
            } catch (IOException e) {
                if (e.getCause() instanceof TimeoutException && progress.markerSeen) {
                    // OUT follows EOJ. The matching marker confirms this job even if the status query times out.
                    close();
                    return;
                }
                throw e;
            }
            lastStatus = status;
            if (!PrinterStatus.isReady(status) && status != PRINTING_STATUS) {
                throw new PrinterNotReadyException(status);
            }
            printingSeen |= status == PRINTING_STATUS;
            if (PrinterStatus.isReady(status) && (markerBeforeQuery || printingSeen)) {
                long now = System.nanoTime();
                if (readySince == 0) {
                    readySince = now;
                }
                if (now - readySince >= TimeUnit.MILLISECONDS.toNanos(READY_STABLE_MS)) {
                    return;
                }
            } else {
                readySince = 0;
            }
            try {
                Thread.sleep(STATUS_POLL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("等待打印机出纸时被中断", e);
            }
            response = receivePrintStatus(connection, progress);
        }
        throw new IOException("打印完成确认超时，收到任务标记=" + progress.markerSeen
                + "，观察到打印中=" + printingSeen + "，最后状态=0x%02X".formatted(lastStatus));
    }

    private static final class PrintProgress {
        private final String marker;
        private final StringBuilder line = new StringBuilder();
        private volatile boolean markerSeen;
        private boolean afterTextFrame;

        private PrintProgress(String marker) {
            this.marker = marker;
        }

        private void accept(Buffer buffer, CompletableFuture<Integer> response) {
            for (int i = 0; i < buffer.length(); i++) {
                int value = buffer.getUnsignedByte(i);
                if (value >= '!' && value <= '~') {
                    if (value == '{') {
                        line.setLength(0);
                    }
                    if (line.length() < 64) {
                        line.append((char) value);
                    }
                    if (value == '}') {
                        markerSeen |= marker.contentEquals(line);
                        afterTextFrame = true;
                        line.setLength(0);
                    }
                } else if (!afterTextFrame || (value != '\r' && value != '\n')) {
                    afterTextFrame = false;
                    response.complete(value);
                }
            }
        }
    }

    @Override
    public synchronized void close() {
        confirmedLabel = null;
        if (printConnection != null) {
            printConnection.close();
            printConnection = null;
        }
    }

    private int requestStatus(Connection connection) throws IOException {
        CompletableFuture<Integer> response = new CompletableFuture<>();
        receive(connection, response, buffer -> {
            if (buffer.length() > 0) {
                response.complete(buffer.getByte(0) & 0xFF);
            }
        });
        await(connection.socket().write(Buffer.buffer().appendBytes(CMD_STATUS)).toCompletionStage(),
                IO_TIMEOUT_MS, "状态指令发送失败");
        return await(response, STATUS_RESPONSE_TIMEOUT_MS, "打印机状态读取超时");
    }

    private void receive(Connection connection, CompletableFuture<?> response, Consumer<Buffer> handler) {
        connection.response = response;
        connection.socket().handler(handler::accept);
    }

    private Connection openConnection() throws IOException {
        NetClient client = vertx.createNetClient(new NetClientOptions()
                .setConnectTimeout(connectTimeoutMs)
                .setReuseAddress(true)
                .setTcpNoDelay(true));
        try {
            NetSocket socket = await(client.connect(port, host).toCompletionStage(),
                    connectTimeoutMs + 500L, "打印机连接失败: " + host);
            return new Connection(client, socket);
        } catch (IOException | RuntimeException e) {
            client.close();
            throw e;
        }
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

    private final class Connection implements AutoCloseable {
        private final NetClient client;
        private final NetSocket socket;
        private volatile boolean closed;
        private volatile CompletableFuture<?> response;

        private Connection(NetClient client, NetSocket socket) {
            this.client = client;
            this.socket = socket;
            socket.exceptionHandler(this::disconnected);
            socket.closeHandler(v -> disconnected(new IOException("打印机连接已关闭: " + host)));
        }

        private NetSocket socket() {
            return socket;
        }

        private void disconnected(Throwable failure) {
            closed = true;
            CompletableFuture<?> waiting = response;
            if (waiting != null) {
                waiting.completeExceptionally(failure);
            }
        }

        @Override
        public void close() {
            socket.close();
            client.close();
        }
    }

    public static final class PrinterNotReadyException extends Exception {

        private final int status;

        PrinterNotReadyException(int status) {
            super("打印机未就绪: " + PrinterStatus.describe(status));
            this.status = status;
        }

        public int status() {
            return status;
        }
    }
}
