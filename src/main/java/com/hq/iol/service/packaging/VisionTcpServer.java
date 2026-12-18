package com.hq.iol.service.packaging;

import com.hq.iol.config.ConfigKeys;
import com.hq.iol.config.ConfigService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class VisionTcpServer {

    private final ConfigService config;
    private final PackagingWorkflowService workflow;
    private final Set<Socket> clients = ConcurrentHashMap.newKeySet();

    private ServerSocket server;
    private ExecutorService acceptExecutor;
    private ExecutorService barcodeExecutor;
    private volatile String lastError = "";

    public VisionTcpServer(ConfigService config, PackagingWorkflowService workflow) {
        this.config = config;
        this.workflow = workflow;
    }

    @PostConstruct
    public void startIfEnabled() {
        if (System.getProperty("app.mode") == null && Boolean.parseBoolean(config.get(ConfigKeys.VISION_ENABLED))) {
            start();
        }
    }

    public synchronized void start() {
        if (server != null) {
            return;
        }
        try {
            String host = config.get(ConfigKeys.VISION_HOST).trim();
            int port = config.getInt(ConfigKeys.VISION_PORT);
            config.saveAll(java.util.Map.of(ConfigKeys.VISION_ENABLED, "true"));
            server = new ServerSocket();
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress(InetAddress.getByName(host), port));
            acceptExecutor = Executors.newSingleThreadExecutor(r -> daemon(r, "vision-accept"));
            barcodeExecutor = Executors.newCachedThreadPool(r -> daemon(r, "vision-barcode"));
            acceptExecutor.execute(this::acceptLoop);
            lastError = "";
        } catch (Exception e) {
            closeResources();
            lastError = "视觉 TCP 服务启动失败: " + e.getMessage();
            throw new IllegalStateException(lastError, e);
        }
    }

    private void acceptLoop() {
        while (server != null && !server.isClosed()) {
            try {
                Socket client = server.accept();
                client.setSoTimeout(250);
                clients.add(client);
                barcodeExecutor.execute(() -> handleClient(client));
            } catch (IOException e) {
                if (server != null && !server.isClosed()) {
                    lastError = e.getMessage();
                }
            }
        }
    }

    private void handleClient(Socket client) {
        try (client;
             InputStream input = client.getInputStream();
             BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(client.getOutputStream(), StandardCharsets.UTF_8))) {
            StringBuilder pending = new StringBuilder();
            byte[] buffer = new byte[1024];
            while (true) {
                try {
                    int count = input.read(buffer);
                    if (count < 0) {
                        break;
                    }
                    pending.append(new String(buffer, 0, count, StandardCharsets.UTF_8));
                    int newline;
                    while ((newline = pending.indexOf("\n")) >= 0) {
                        String line = pending.substring(0, newline).replace("\r", "");
                        pending.delete(0, newline + 1);
                        processLine(writer, line);
                    }
                } catch (SocketTimeoutException e) {
                    if (!pending.isEmpty()) {
                        processLine(writer, pending.toString().replace("\r", ""));
                        pending.setLength(0);
                    }
                }
            }
            if (!pending.isEmpty()) {
                processLine(writer, pending.toString().replace("\r", ""));
            }
        } catch (IOException ignored) {
        } finally {
            clients.remove(client);
        }
    }

    private void processLine(BufferedWriter writer, String line) throws IOException {
        if (line.isBlank()) {
            return;
        }
        if (line.getBytes(StandardCharsets.UTF_8).length > 256) {
            write(writer, "ERROR 条码消息超过 256 字节\n");
            return;
        }
        try {
            String[] fields = line.strip().split("/", -1);
            if (fields.length == 4) {
                fields = new String[]{fields[0], "", fields[1], fields[2], fields[3]};
            }
            BarcodeMessage barcode = BarcodeMessage.parse(fields);
            if (fields.length == 2) {
                workflow.acceptBarcode(barcode.cameraId(), barcode.code());
            } else {
                VisionResult result = VisionResult.parse(fields[2], fields[3], fields[4]);
                if (barcode.code().isBlank() && result.step() != VisionResult.BEFORE_PUSH_IN) {
                    throw new IllegalArgumentException("只有推入前视觉检测允许条码为空");
                }
                workflow.acceptVisionResult(barcode.cameraId(), barcode.code(), result);
            }
            String accepted = fields.length == 2 ? barcode.cameraId() + "/" + barcode.code() : line.strip();
            write(writer, "OK " + accepted + "\n");
        } catch (Exception e) {
            write(writer, "ERROR " + e.getMessage() + "\n");
        }
    }

    private static void write(BufferedWriter writer, String value) throws IOException {
        writer.write(value);
        writer.flush();
    }

    public boolean isRunning() {
        return server != null && !server.isClosed();
    }

    public synchronized String endpoint() {
        return isRunning() ? server.getInetAddress().getHostAddress() + ":" + server.getLocalPort() : "未启动";
    }

    public int actualPort() {
        return isRunning() ? server.getLocalPort() : -1;
    }

    public String lastError() {
        return lastError;
    }

    public synchronized void stop() {
        config.saveAll(java.util.Map.of(ConfigKeys.VISION_ENABLED, "false"));
        closeResources();
    }

    @PreDestroy
    private synchronized void closeResources() {
        for (Socket client : clients) {
            try { client.close(); } catch (IOException ignored) { }
        }
        clients.clear();
        if (server != null) {
            try { server.close(); } catch (IOException ignored) { }
            server = null;
        }
        if (acceptExecutor != null) acceptExecutor.shutdownNow();
        if (barcodeExecutor != null) barcodeExecutor.shutdownNow();
        acceptExecutor = null;
        barcodeExecutor = null;
    }

    private static Thread daemon(Runnable task, String name) {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        return thread;
    }

    private record BarcodeMessage(String cameraId, String code) {
        static BarcodeMessage parse(String[] fields) {
            if (fields.length != 2 && fields.length != 5) {
                throw new IllegalArgumentException("应发送 机位号/编码 或 机位号/编码/步骤/OK或NG/错误代码");
            }
            String camera = fields[0].trim();
            String code = fields[1].trim();
            if (camera.isBlank() || (fields.length == 2 && code.isBlank()) || code.length() > 64
                    || camera.chars().anyMatch(Character::isWhitespace)
                    || code.chars().anyMatch(Character::isWhitespace)) {
                throw new IllegalArgumentException("相机号或条码为空、过长或包含空白字符");
            }
            return new BarcodeMessage(camera, code);
        }
    }
}
