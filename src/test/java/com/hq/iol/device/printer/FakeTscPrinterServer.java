package com.hq.iol.device.printer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/** 虚拟 TSC 打印机：9100 行为仿真，应答状态字节并记录收到的打印数据。 */
final class FakeTscPrinterServer implements AutoCloseable {

    private final ServerSocket server;
    private final Thread thread;
    private final ByteArrayOutputStream received = new ByteArrayOutputStream();
    private volatile int statusToReturn = 0x00;
    private volatile boolean respond = true;
    private volatile int firstPrintStatus;
    private volatile boolean sendMarker;
    private volatile boolean dropPrintStatus;
    private volatile int statusQueries;

    FakeTscPrinterServer() throws IOException {
        server = new ServerSocket(0);
        thread = new Thread(this::serve);
        thread.setDaemon(true);
        thread.start();
    }

    int port() {
        return server.getLocalPort();
    }

    void setStatus(int status) {
        this.statusToReturn = status;
    }

    void setRespond(boolean respond) {
        this.respond = respond;
    }

    void setPrintFeedback(int firstStatus, boolean marker) {
        firstPrintStatus = firstStatus;
        sendMarker = marker;
    }

    int statusQueries() {
        return statusQueries;
    }

    void dropPrintStatus() {
        dropPrintStatus = true;
    }

    byte[] received() {
        try {
            thread.join(5000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("等待虚拟打印机接收数据时被中断", e);
        }
        if (thread.isAlive()) {
            throw new AssertionError("虚拟打印机未在 5 秒内收到完整连接数据");
        }
        return received.toByteArray();
    }

    private void serve() {
        try (Socket s = server.accept()) {
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            StringBuilder command = new StringBuilder();
            boolean firstQueryAfterPrint = false;
            int b;
            while ((b = in.read()) >= 0) {
                if (b == 0x1B) {
                    in.read();
                    int query = in.read();
                    // 仿真现场固件，只应答单字节状态查询。
                    if (respond && query == '?' && !(dropPrintStatus && firstQueryAfterPrint)) {
                        statusQueries++;
                        out.write(firstQueryAfterPrint ? firstPrintStatus : statusToReturn);
                        firstQueryAfterPrint = false;
                        out.flush();
                    }
                } else {
                    received.write(b);
                    command.append((char) b);
                    if (b == '\n') {
                        String line = command.toString().strip();
                        command.setLength(0);
                        if (line.equals("PRINT 1,1")) {
                            firstQueryAfterPrint = true;
                        } else if (line.startsWith("OUT \"{IOL-\";\"")) {
                            out.write("{IOL-OTHER}\r\n".getBytes(StandardCharsets.US_ASCII));
                            if (sendMarker) {
                                String[] parts = line.split("\"");
                                out.write(parts[1].getBytes(StandardCharsets.US_ASCII));
                                out.flush();
                                out.write(parts[3].getBytes(StandardCharsets.US_ASCII));
                                out.write('\r');
                                out.write('\n');
                            }
                            out.flush();
                        }
                    }
                }
            }
        } catch (IOException ignored) {
            // 测试结束关闭时正常退出
        }
    }

    @Override
    public void close() throws IOException {
        server.close();
    }
}
