package com.hq.iol.service.packaging;

import com.hq.iol.config.ConfigKeys;
import com.hq.iol.config.ConfigService;
import com.hq.iol.device.laser.EzdTemplateFiles;
import com.hq.iol.service.IndexedScaleService;
import com.hq.iol.service.LaserService;
import com.hq.iol.service.PlcService;
import com.hq.iol.service.PrintService;
import com.hq.iol.service.VariableService;
import com.hq.iol.ui.UiLogService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

@Service
public class PackagingWorkflowService {

    private static final Logger log = LoggerFactory.getLogger(PackagingWorkflowService.class);
    private static final String PLC_CAMERA_ID = "1";
    private static final int FIRST_COMMAND_ADDRESS = 101;
    private static final int REFRESH_COMMAND_ADDRESS = 106;
    private static final int VISUAL_RESULT_COMMAND_ADDRESS = 107;
    private static final int REFRESH_SERIAL_ADDRESS = 108;
    private static final int VISUAL_SERIAL_ADDRESS = 112;
    private static final int VISUAL_RESULT_ADDRESS = 205;
    private static final int INJECTOR_FINISH_COMMAND = 116;
    private static final int INJECTOR_FINISH_RESULT = 218;
    private static final int INJECTOR_SAVE_RETRIES = 3;
    private static final int VISUAL_ALL_PASSED = 100;
    private static final int DEFAULT_NG_TIMEOUT_SECONDS = 86400;
    private static final int[] RESULT_ADDRESSES = {202, 203, 204, 208, 209, 210};
    private static final long CONFIRMATION_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(10);
    private static final int REFRESH_SUCCESS = 1;
    private static final int REFRESH_NOT_FOUND = 2;
    private static final int REFRESH_FAILED = 3;
    private static final int FIRST_WEIGHT_ADDRESS = 212;
    private static final LocalDate TEST_PRODUCTION_DATE = LocalDate.of(2026, 1, 1);
    private static final LocalDate TEST_EXPIRY_DATE = TEST_PRODUCTION_DATE.plusYears(5).minusDays(1);


    private final ConfigService config;
    private final ProductionRepository production;
    private final LaserService laser;
    private final PrintService print;
    private final IndexedScaleService scale;
    private final PlcService plc;
    private final VariableService variables;
    private final UiLogService uiLog;
    private final VisionExceptionRepository exceptions;
    private final Map<String, Map<Integer, VisionResult>> completedVision = new HashMap<>();
    private final Map<String, Integer> completedPlcResults = new HashMap<>();
    private final ArrayDeque<QueuedBarcode> pendingBarcodes = new ArrayDeque<>();
    private volatile List<PendingBarcode> pendingBarcodeSnapshot = List.of();
    private final Map<String, PackagingRun> inProgress = new HashMap<>();

    private volatile ScheduledExecutorService executor;
    private volatile boolean plcTestMode;
    private PackagingRun testRun;
    private PackagingRun current;
    private ProductContext previous;
    private volatile String stage = "等待扫码";
    private volatile String lastError = "";
    private volatile int heartbeat;
    private volatile int currentRecipe;
    private long nextHeartbeat;
    private long lastPollError;
    private long lastCommandRead;
    private final int[] lastLoggedPrintCommands = new int[2];
    private final Object pollLock = new Object();
    private final Set<Integer> armedCommands = new HashSet<>();
    private final Map<Integer, CommandHandshake> handshakes = new HashMap<>();
    private final Executor deviceExecutor;

    @Autowired
    public PackagingWorkflowService(ConfigService config, ProductionRepository production,
                                    LaserService laser, PrintService print, IndexedScaleService scale, PlcService plc,
                                    VariableService variables, UiLogService uiLog, VisionExceptionRepository exceptions) {
        this(config, production, laser, print, scale, plc, variables, uiLog, exceptions,
                Executors.newFixedThreadPool(REFRESH_COMMAND_ADDRESS - FIRST_COMMAND_ADDRESS, task -> {
                    Thread thread = new Thread(task, "packaging-device");
                    thread.setDaemon(true);
                    return thread;
                }));
    }

    PackagingWorkflowService(ConfigService config, ProductionRepository production,
                             LaserService laser, PrintService print, IndexedScaleService scale, PlcService plc,
                             VariableService variables, UiLogService uiLog, VisionExceptionRepository exceptions,
                             Executor deviceExecutor) {
        this.config = config;
        this.production = production;
        this.laser = laser;
        this.print = print;
        this.scale = scale;
        this.plc = plc;
        this.variables = variables;
        this.uiLog = uiLog;
        this.exceptions = exceptions;
        this.deviceExecutor = deviceExecutor;
    }

    @PostConstruct
    public void startIfEnabled() {
        if (System.getProperty("app.mode") == null && Boolean.parseBoolean(config.get(ConfigKeys.WORKFLOW_ENABLED))) {
            start();
        }
    }

    public void start() {
        start(true);
    }

    public void start(boolean testMode) {
        synchronized (pollLock) {
            synchronized (this) {
                if (executor != null) {
                    if (plcTestMode != testMode) {
                        throw new IllegalStateException("请先停止自动流程再切换模式");
                    }
                    return;
                }
                if (plcTestMode != testMode && !handshakes.isEmpty()) {
                    throw new IllegalStateException("PLC 还有命令未完成，请用原模式启动并完成握手后再切换");
                }
                int pollMs = Math.max(50, config.getInt(ConfigKeys.WORKFLOW_POLL_MS));
                if (!testMode) {
                    restorePendingVisualResults();
                }
                config.saveAll(Map.of(ConfigKeys.WORKFLOW_ENABLED, "true"));
                if (plcTestMode != testMode) {
                    testRun = null;
                    armedCommands.clear();
                    lastError = "";
                    stage = testMode || current == null ? "等待 PLC 刷新" : "等待 PLC 命令";
                }
                plcTestMode = testMode;
                ScheduledExecutorService polling = Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread thread = new Thread(r, "packaging-plc-poller");
                    thread.setDaemon(true);
                    return thread;
                });
                executor = polling;
                polling.scheduleWithFixedDelay(() -> {
                    synchronized (pollLock) {
                        if (executor == polling) {
                            pollSafely();
                        }
                    }
                }, 0, pollMs, TimeUnit.MILLISECONDS);
            }
        }
    }

    public void stop() {
        synchronized (pollLock) {
            config.saveAll(Map.of(ConfigKeys.WORKFLOW_ENABLED, "false"));
            stopPolling();
        }
    }

    @PreDestroy
    public void close() {
        synchronized (pollLock) {
            stopPolling();
            if (deviceExecutor instanceof ExecutorService service) {
                service.shutdown();
            }
        }
    }

    private void stopPolling() {
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }

    public synchronized void acceptBarcode(String cameraId, String code) {
        if (plcTestMode) {
            return;
        }
        if (cameraId == null || cameraId.isBlank() || code == null || code.isBlank()) {
            throw new IllegalArgumentException("相机号和条码不能为空");
        }
        pendingBarcodes.add(new QueuedBarcode(new PendingBarcode(cameraId, code), new HashMap<>()));
        publishPendingBarcodes();
    }

    public List<PendingBarcode> pendingBarcodes() {
        return pendingBarcodeSnapshot;
    }

    private void publishPendingBarcodes() {
        pendingBarcodeSnapshot = pendingBarcodes.stream().map(QueuedBarcode::barcode).toList();
    }

    synchronized void acceptVisionResult(String cameraId, String code, VisionResult result) {
        if (plcTestMode) {
            return;
        }
        String serialNo = code;
        if (serialNo.isBlank()) {
            if (result.step() != VisionResult.BEFORE_PUSH_IN) {
                throw new IllegalArgumentException("只有推入前视觉检测允许条码为空");
            }
            if (previous == null || previous.kind() != ProductContext.Kind.LENS) {
                throw new IllegalArgumentException("没有可关联的刷新前晶体，请上传条码");
            }
            serialNo = previous.serialNo();
        }

        Map<Integer, VisionResult> saved = completedVision.get(serialNo);
        if (saved != null) {
            if (!result.equals(saved.get(result.step()))) {
                throw new IllegalArgumentException("该产品已完成，无法追加不同的视觉结果: " + serialNo);
            }
            return;
        }
        PackagingRun run = inProgress.get(serialNo);
        if (run != null) {
            if (run.product.kind() != ProductContext.Kind.LENS) {
                throw new IllegalArgumentException("只有晶体包装接收三步视觉结果");
            }
            storeVisionResult(cameraId, serialNo, run.vision, result);
            String failure = completeIfReady(run);
            if (failure != null) {
                throw new IllegalStateException(failure);
            }
            return;
        }
        String resolvedCode = serialNo;
        QueuedBarcode queued = pendingBarcodes.stream()
                .filter(queuedBarcode -> queuedBarcode.barcode().code().equals(resolvedCode))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("请先上传该产品条码: " + resolvedCode));
        storeVisionResult(cameraId, resolvedCode, queued.vision(), result);
    }

    private void storeVisionResult(String cameraId, String code, Map<Integer, VisionResult> results,
                                   VisionResult result) {
        VisionResult existing = results.putIfAbsent(result.step(), result);
        if (existing == null) {
            uiLog.info("收到视觉结果: " + cameraId + "/" + code + "/" + result.step() + "/"
                    + (result.passed() ? "OK" : "NG") + "/" + result.defectCode());
        } else if (!existing.equals(result)) {
            throw new IllegalArgumentException("同一步骤已收到不同的视觉结果: " + result.step());
        }
    }

    private synchronized int refreshProduct() throws IOException {
        if (plcTestMode) {
            if (currentRecipe == 0) {
                return reportRefreshIssue(REFRESH_FAILED, "PLC 测试需要非零配方号");
            }
            String serialNo = plc.readSerialNo(REFRESH_SERIAL_ADDRESS);
            ProductContext product = testProduct(currentRecipe, serialNo == null ? "" : serialNo);
            testRun = new PackagingRun(product, Map.of());
            stage = "测试数据已载入，等待 PLC 命令";
            lastError = "";
            uiLog.info("PLC 测试刷新: 配方 " + currentRecipe + "，编号 " + product.serialNo());
            return REFRESH_SUCCESS;
        }
        if (injectorOrderOpen() && currentRecipe != 1) {
            return reportRefreshIssue(REFRESH_FAILED, "植入器订单尚未结束，请恢复配方 1");
        }
        boolean injectorRecipe = currentRecipe == 1;
        QueuedBarcode barcode = injectorRecipe ? null : pendingBarcodes.poll();
        String code;
        String cameraId;
        Map<Integer, VisionResult> vision;
        if (barcode == null) {
            code = plc.readSerialNo(REFRESH_SERIAL_ADDRESS);
            cameraId = PLC_CAMERA_ID;
            vision = new HashMap<>();
            if (code == null || code.isBlank() || "0".equals(code)) {
                return reportRefreshIssue(REFRESH_FAILED, injectorRecipe
                        ? "PLC 未提供待刷新的生产批号" : "PLC 未提供待刷新的产品序列号");
            }
        } else {
            publishPendingBarcodes();
            code = barcode.barcode().code();
            cameraId = barcode.barcode().cameraId();
            vision = barcode.vision();
        }
        try {
            if (injectorOrderOpen()) {
                return current.product.serialNo().equals(code) ? REFRESH_SUCCESS
                        : reportRefreshIssue(REFRESH_FAILED, "植入器订单尚未结束，请先完成当前批次");
            }
            if (completedVision.containsKey(code) || completedPlcResults.containsKey(code)
                    || inProgress.containsKey(code)) {
                return reportRefreshIssue(REFRESH_FAILED, "该条码已处理: " + code);
            }
            ProductContext product = injectorRecipe ? production.findInjector(cameraId, code)
                    : production.findLens(cameraId, code);
            if (product == null) {
                return reportRefreshIssue(REFRESH_NOT_FOUND, "生产数据库未查询到序列号或批号: " + code);
            }
            loadProduct(product, vision);
            return REFRESH_SUCCESS;
        } catch (RuntimeException e) {
            return reportRefreshIssue(REFRESH_FAILED, "刷新条码 " + code + " 失败: " + e.getMessage());
        }
    }

    private synchronized boolean injectorOrderOpen() {
        return !plcTestMode && current != null
                && current.product.kind() == ProductContext.Kind.INJECTOR && !current.completed;
    }

    private static ProductContext testProduct(int recipe, String serialNo) {
        return new ProductContext(recipe == 1 ? ProductContext.Kind.INJECTOR : ProductContext.Kind.LENS,
                PLC_CAMERA_ID, serialNo, "测试配方 " + recipe, "+20.0D", "06912345678902",
                TEST_PRODUCTION_DATE, TEST_EXPIRY_DATE, null, 0);
    }

    private int reportRefreshIssue(int result, String message) {
        lastError = message;
        uiLog.error(message);
        return result;
    }

    private void loadProduct(ProductContext product, Map<Integer, VisionResult> vision) {
        variables.setValues(product.variables());
        PackagingRun loaded = new PackagingRun(product, vision);
        if (product.kind() == ProductContext.Kind.LENS) {
            loaded.visualTimeoutSeconds = visualTimeoutSeconds();
            loaded.refreshedAtMillis = System.currentTimeMillis();
            loaded.visualDeadlineMillis = loaded.refreshedAtMillis + loaded.visualTimeoutSeconds * 1000L;
            if (exceptions != null) {
                exceptions.registerPending(product.serialNo(), loaded.refreshedAtMillis,
                        loaded.visualDeadlineMillis, loaded.visualTimeoutSeconds);
            }
        }
        previous = current == null ? null : current.product;
        if (previous != null && previous.kind() == ProductContext.Kind.INJECTOR) {
            inProgress.remove(previous.serialNo());
        }
        current = loaded;
        inProgress.put(product.serialNo(), current);
        lastError = "";
        stage = product.kind() == ProductContext.Kind.LENS ? "晶体已载入，等待打标" : "植入器已载入，等待打标";
        uiLog.info("PLC 刷新已载入: " + product.cameraId() + "/" + product.serialNo() + "，型号=" + product.type());
    }

    private void pollSafely() {
        synchronized (pollLock) {
            long pollStarted = System.nanoTime();
            try {
                if (!plc.profile().enabled()) {
                    return;
                }
                if (!plcTestMode) {
                    expireVisualTimeouts(System.currentTimeMillis());
                }
                currentRecipe = plc.readHoldingRegisters(100, 1)[0];
                long now = System.currentTimeMillis();
                if (now >= nextHeartbeat) {
                    heartbeat = 1 - heartbeat;
                    plc.writeSingleRegister(200, heartbeat);
                    plc.writeSingleRegister(201, currentRecipe);
                    nextHeartbeat = now + 500;
                }
                int[] commands = plc.readHoldingRegisters(FIRST_COMMAND_ADDRESS, RESULT_ADDRESSES.length);
                int[] visualRegisters = plc.readHoldingRegisters(VISUAL_RESULT_COMMAND_ADDRESS, 1);
                int visualCommand = visualRegisters == null || visualRegisters.length == 0 ? 0 : visualRegisters[0];
                int[] finishRegisters = plc.readHoldingRegisters(INJECTOR_FINISH_COMMAND, 1);
                int finishCommand = finishRegisters == null || finishRegisters.length == 0 ? 0 : finishRegisters[0];
                long commandsRead = System.nanoTime();
                long sampleGapMs = lastCommandRead == 0 ? -1 : elapsedMillis(lastCommandRead, commandsRead);
                lastCommandRead = commandsRead;
                for (int address = 104; address <= 105; address++) {
                    int command = commands[address - FIRST_COMMAND_ADDRESS];
                    int printIndex = address - 104;
                    if (command == 0 || handshakes.containsKey(address)) {
                        lastLoggedPrintCommands[printIndex] = 0;
                    } else if (command != lastLoggedPrintCommands[printIndex]
                            && currentRecipe != 0 && armedCommands.contains(address)) {
                        lastLoggedPrintCommands[printIndex] = command;
                        log.info("PLC 读到打印命令 MW{}={}，本轮读到命令耗时={} ms，距上次读取={} ms",
                                address, command, elapsedMillis(pollStarted, commandsRead), sampleGapMs);
                    }
                }
                for (int i = 0; i < commands.length; i++) {
                    if (commands[i] == 0 && !handshakes.containsKey(FIRST_COMMAND_ADDRESS + i)) {
                        armedCommands.add(FIRST_COMMAND_ADDRESS + i);
                    }
                }
                if (visualCommand == 0 && !handshakes.containsKey(VISUAL_RESULT_COMMAND_ADDRESS)) {
                    armedCommands.add(VISUAL_RESULT_COMMAND_ADDRESS);
                }
                if (finishCommand == 0 && !handshakes.containsKey(INJECTOR_FINISH_COMMAND)) {
                    armedCommands.add(INJECTOR_FINISH_COMMAND);
                }
                if (injectorOrderOpen() && currentRecipe != 1) {
                    reportPollError("植入器订单尚未结束，请恢复配方 1");
                }
                if (tryCommand(REFRESH_COMMAND_ADDRESS, commands[REFRESH_COMMAND_ADDRESS - FIRST_COMMAND_ADDRESS])) {
                    return;
                }
                for (int address = FIRST_COMMAND_ADDRESS; address < REFRESH_COMMAND_ADDRESS; address++) {
                    tryCommand(address, commands[address - FIRST_COMMAND_ADDRESS]);
                }
                tryCommand(VISUAL_RESULT_COMMAND_ADDRESS, visualCommand);
                if (handshakes.containsKey(INJECTOR_FINISH_COMMAND)
                        || (visualCommand == 0 && !handshakes.containsKey(VISUAL_RESULT_COMMAND_ADDRESS))) {
                    tryCommand(INJECTOR_FINISH_COMMAND, finishCommand);
                }
            } catch (Exception e) {
                reportPollError(e.getMessage());
            }
        }
    }

    private static long elapsedMillis(long start, long end) {
        return TimeUnit.NANOSECONDS.toMillis(end - start);
    }

    private void reportPollError(String message) {
        lastError = message;
        long now = System.currentTimeMillis();
        if (now - lastPollError > 10000) {
            uiLog.error("PLC 流程轮询失败: " + message);
            lastPollError = now;
        }
    }

    private boolean tryCommand(int address, int command) {
        try {
            return processCommand(address, command);
        } catch (Exception e) {
            reportPollError("MW" + address + "：" + e.getMessage());
            return false;
        }
    }

    private boolean processCommand(int address, int command) throws Exception {
        int resultAddress = switch (address) {
            case VISUAL_RESULT_COMMAND_ADDRESS -> VISUAL_RESULT_ADDRESS;
            case INJECTOR_FINISH_COMMAND -> INJECTOR_FINISH_RESULT;
            default -> RESULT_ADDRESSES[address - FIRST_COMMAND_ADDRESS];
        };
        CommandHandshake handshake = handshakes.get(address);
        if (handshake != null) {
            advanceHandshake(address, command, resultAddress, handshake);
            return false;
        }
        if (command == 0) {
            return false;
        }
        if (!armedCommands.contains(address)) {
            throw new IllegalStateException("启动后尚未读到命令位归零，请确认设备状态后复位命令");
        }
        boolean singleValueCommand = address == 105 || address == REFRESH_COMMAND_ADDRESS
                || address == INJECTOR_FINISH_COMMAND;
        boolean visualResult = address == VISUAL_RESULT_COMMAND_ADDRESS
                && (plcTestMode || injectorOrderOpen() || currentRecipe == 1 || command >= 1 && command <= 9
                        || command == VISUAL_ALL_PASSED);
        if (!visualResult && command != 1 && (singleValueCommand || command != 2)) {
            throw new IllegalStateException("不支持的命令值: " + command);
        }
        if ((address == 104 || address == 105) && currentRecipe == 0) {
            return false;
        }
        if (injectorOrderOpen() && currentRecipe != 1 && address < REFRESH_COMMAND_ADDRESS) {
            throw new IllegalStateException("植入器订单尚未结束，请恢复配方 1");
        }
        long resultCheckStarted = System.nanoTime();
        int idleResult = plc.readHoldingRegisters(resultAddress, 1)[0];
        if (idleResult != 0 && !(address == 105 && idleResult == 5)) {
            throw new IllegalStateException("结果位 MW" + resultAddress + " 尚有未确认的结果: " + idleResult);
        }

        handshake = new CommandHandshake(command);
        handshakes.put(address, handshake);
        lastError = "";
        boolean printing = address == 104 || address == 105;
        if (printing) {
            log.info("PLC 开始处理打印命令 MW{}={}，轮内等待={} ms，检查结果位耗时={} ms", address, command,
                    elapsedMillis(lastCommandRead, resultCheckStarted),
                    elapsedMillis(resultCheckStarted, System.nanoTime()));
        }
        if (address >= FIRST_COMMAND_ADDRESS && address < REFRESH_COMMAND_ADDRESS) {
            Callable<CommandResult> operation = prepareDeviceCommand(address, command);
            handshake.executionStarted = System.nanoTime();
            handshake.execution = CompletableFuture.supplyAsync(() -> executeDeviceCommand(operation), deviceExecutor);
            handshake.phase = HandshakePhase.EXECUTING;
        } else {
            handshake.result = executeCommand(address, command);
            handshake.phase = HandshakePhase.PUBLISH_RESULT;
        }
        advanceHandshake(address, command, resultAddress, handshake);
        return true;
    }

    private CommandResult executeDeviceCommand(Callable<CommandResult> operation) {
        try {
            return operation.call();
        } catch (Exception e) {
            throw new CompletionException(e);
        }
    }

    private void advanceHandshake(int address, int command, int resultAddress, CommandHandshake handshake)
            throws IOException {
        if (command != 0 && command != handshake.command) {
            throw new IllegalStateException("上一条命令尚未完成握手，请先复位命令");
        }
        if (handshake.phase == HandshakePhase.EXECUTING) {
            handshake.abandoned |= command == 0;
            if (!handshake.execution.isDone()) {
                return;
            }
            try {
                handshake.result = handshake.execution.join();
                handshake.phase = HandshakePhase.PUBLISH_RESULT;
            } catch (CompletionException e) {
                handshake.phase = HandshakePhase.EXECUTION_FAILED;
                reportPollError("MW" + address + "：" + e.getCause().getMessage());
            } finally {
                handshake.execution = null;
                if (address == 104 || address == 105) {
                    log.info("PLC 打印命令 MW{}={} 执行耗时={} ms，结果={}", address, handshake.command,
                            elapsedMillis(handshake.executionStarted, System.nanoTime()),
                            handshake.result == null ? "执行异常" : handshake.result.status());
                }
            }
            if (handshake.abandoned) {
                handshakes.remove(address);
                armedCommands.remove(address);
                return;
            }
        }

        switch (handshake.phase) {
            case EXECUTION_FAILED -> {
                if (command == 0) {
                    handshakes.remove(address);
                }
            }
            case PUBLISH_RESULT -> {
                if (command == 0) {
                    handshakes.remove(address);
                    return;
                }
                CommandResult result = handshake.result;
                if (result.weight() != null && !handshake.weightWritten) {
                    int weightAddress = FIRST_WEIGHT_ADDRESS + (address - FIRST_COMMAND_ADDRESS) * 2;
                    plc.writeReal(weightAddress, result.weight());
                    handshake.weightWritten = true;
                }
                long writeStarted = System.nanoTime();
                plc.writeSingleRegister(resultAddress, result.status());
                if (address == 104 || address == 105) {
                    log.info("PLC 打印结果 MW{}={} 已回写，耗时={} ms", resultAddress, result.status(),
                            elapsedMillis(writeStarted, System.nanoTime()));
                }
                handshake.phase = HandshakePhase.WAIT_FOR_CONFIRMATION;
                handshake.confirmationDeadline = System.nanoTime() + CONFIRMATION_TIMEOUT_NANOS;
                result.onPublished().run();
            }
            case WAIT_FOR_CONFIRMATION -> {
                if (plc.readHoldingRegisters(resultAddress, 1)[0] == 0) {
                    handshake.phase = HandshakePhase.CLEAR_COMMAND;
                    clearCommand(address, command);
                } else if (!handshake.timeoutReported && System.nanoTime() - handshake.confirmationDeadline >= 0) {
                    handshake.timeoutReported = true;
                    lastError = "MW" + address + " 等待 PLC 清零 MW" + resultAddress + " 超时";
                    uiLog.error(lastError);
                }
            }
            case CLEAR_COMMAND -> clearCommand(address, command);
        }
    }

    private void clearCommand(int address, int command) throws IOException {
        if (command != 0) {
            plc.writeSingleRegister(address, 0);
            if (address == REFRESH_COMMAND_ADDRESS) {
                plc.writeMultipleRegisters(REFRESH_SERIAL_ADDRESS, new int[4]);
            } else if (address == VISUAL_RESULT_COMMAND_ADDRESS) {
                plc.writeMultipleRegisters(VISUAL_SERIAL_ADDRESS, new int[4]);
            }
        }
        handshakes.remove(address);
    }

    private CommandResult executeCommand(int address, int command) throws Exception {
        return switch (address) {
            case REFRESH_COMMAND_ADDRESS -> {
                int result = refreshProduct();
                yield new CommandResult(result, null, () -> {
                    if (!plcTestMode && result == REFRESH_SUCCESS) {
                        synchronized (this) {
                            completeIfReady(current);
                        }
                    }
                });
            }
            case VISUAL_RESULT_COMMAND_ADDRESS -> executePlcVisualResult(command);
            case INJECTOR_FINISH_COMMAND -> finishInjectorOrder();
            default -> throw new IllegalArgumentException("不支持的 PLC 命令地址: MW" + address);
        };
    }

    private enum HandshakePhase {
        EXECUTING, EXECUTION_FAILED, PUBLISH_RESULT, WAIT_FOR_CONFIRMATION, CLEAR_COMMAND
    }

    private static final class CommandHandshake {
        private final int command;
        private HandshakePhase phase = HandshakePhase.EXECUTION_FAILED;
        private CompletableFuture<CommandResult> execution;
        private long executionStarted;
        private boolean abandoned;
        private CommandResult result;
        private boolean weightWritten;
        private long confirmationDeadline;
        private boolean timeoutReported;

        private CommandHandshake(int command) {
            this.command = command;
        }
    }

    private record CommandResult(int status, BigDecimal weight, Runnable onPublished) {
        private CommandResult(int status) {
            this(status, null, () -> {});
        }
    }

    public record PendingBarcode(String cameraId, String code) { }

    private record QueuedBarcode(PendingBarcode barcode, Map<Integer, VisionResult> vision) { }

    private static final class PackagingRun {
        private final ProductContext product;
        private final Map<Integer, VisionResult> vision;
        private final Map<Integer, BigDecimal> weights = new HashMap<>();
        private boolean laserDone;
        private boolean printDone;
        private boolean completed;
        private boolean visualResultReceived;
        private int injectorPassed;
        private int injectorRejected;
        private boolean injectorClosing;
        private long refreshedAtMillis;
        private long visualDeadlineMillis;
        private int visualTimeoutSeconds;

        private PackagingRun(ProductContext product, Map<Integer, VisionResult> vision) {
            this.product = product;
            this.vision = vision;
        }
    }

    private synchronized CommandResult executePlcVisualResult(int phenomenon) throws IOException {
        String serialNo = plc.readSerialNo(VISUAL_SERIAL_ADDRESS);
        if (plcTestMode) {
            stage = "测试视觉结果已接收";
            uiLog.info("PLC 测试视觉结果: 编号 " + serialNo + "，结果码 " + phenomenon);
            return new CommandResult(1);
        }
        if (serialNo == null || serialNo.isBlank() || "0".equals(serialNo)) {
            return visualResultFailure("PLC 未提供视觉结果序列号");
        }
        if (currentRecipe == 1 || injectorOrderOpen()) {
            if (currentRecipe != 1 || !injectorOrderOpen() || current.injectorClosing
                    || !current.product.serialNo().equals(serialNo)) {
                return visualResultFailure("视觉结果批号不对应正在包装的植入器订单: " + serialNo);
            }
            if (phenomenon == VISUAL_ALL_PASSED) {
                current.injectorPassed++;
            } else {
                current.injectorRejected++;
            }
            stage = "植入器包装中，合格 " + current.injectorPassed + "，不合格 " + current.injectorRejected;
            return new CommandResult(1);
        }
        Integer completedResult = completedPlcResults.get(serialNo);
        if (completedResult != null) {
            if (completedResult == phenomenon) {
                return new CommandResult(1);
            }
            return visualResultFailure("该产品已保存不同的视觉结果: " + serialNo);
        }
        PackagingRun run = inProgress.get(serialNo);
        if (run == null || run.product.kind() != ProductContext.Kind.LENS) {
            return visualResultFailure("序列号未刷新、已超时或已完成: " + serialNo);
        }
        run.visualResultReceived = true;
        try {
            savePlcVisualResult(run, phenomenon);
        } catch (RuntimeException e) {
            return visualResultFailure("视觉结果写入 MES 失败: " + serialNo + "，" + e.getMessage());
        }
        if (exceptions != null) {
            try {
                exceptions.removePending(serialNo);
            } catch (RuntimeException e) {
                reportPollError("视觉等待记录清理失败: " + serialNo + "，" + e.getMessage());
            }
        }
        run.completed = true;
        completedPlcResults.put(serialNo, phenomenon);
        inProgress.remove(serialNo);
        if (run == current) {
            lastError = "";
            stage = phenomenon == VISUAL_ALL_PASSED ? "视觉检测全部合格，结果已保存" : "视觉 NG 结果已保存";
        }
        uiLog.info("PLC 视觉结果已保存: " + serialNo + "，结果码=" + phenomenon);
        return new CommandResult(1);
    }

    private synchronized CommandResult finishInjectorOrder() {
        if (plcTestMode) {
            if (currentRecipe != 1) {
                return visualResultFailure("植入器完工命令需要配方 1");
            }
            stage = "测试植入器完工";
            return new CommandResult(1);
        }
        if (current == null || current.product.kind() != ProductContext.Kind.INJECTOR) {
            lastError = "没有可结束的植入器订单";
            uiLog.error(lastError);
            return new CommandResult(2);
        }
        if (current.completed) {
            return new CommandResult(1);
        }
        if (currentRecipe != 1) {
            lastError = "植入器订单尚未结束，请恢复配方 1";
            uiLog.error(lastError);
            return new CommandResult(2);
        }
        current.injectorClosing = true;
        ProductContext product = current.product;
        for (int attempt = 0; attempt <= INJECTOR_SAVE_RETRIES; attempt++) {
            try {
                production.saveInjectorResult(product, current.injectorPassed, current.injectorRejected);
            } catch (RuntimeException e) {
                lastError = "植入器包装结果保存失败: " + product.serialNo() + "，" + e.getMessage();
                uiLog.error(lastError);
                continue;
            }
            current.completed = true;
            completedVision.put(product.serialNo(), Map.of());
            inProgress.remove(product.serialNo());
            lastError = "";
            stage = "植入器包装结果已保存，合格 " + current.injectorPassed + "，不合格 " + current.injectorRejected;
            uiLog.info(stage + "，批号 " + product.serialNo());
            return new CommandResult(1);
        }
        stage = "植入器包装结果保存失败，等待重新发送完工命令";
        return new CommandResult(2);
    }

    private CommandResult visualResultFailure(String message) {
        lastError = message;
        uiLog.error(message);
        return new CommandResult(2);
    }

    private void savePlcVisualResult(PackagingRun run, int phenomenon) {
        Boolean productVision;
        Boolean beforePushIn;
        Boolean finishVision;
        int defectCode = phenomenon == VISUAL_ALL_PASSED ? 0 : phenomenon;
        if (phenomenon == VISUAL_ALL_PASSED) {
            productVision = true;
            beforePushIn = true;
            finishVision = true;
        } else if (phenomenon <= 4) {
            productVision = false;
            beforePushIn = null;
            finishVision = null;
        } else if (phenomenon <= 6) {
            productVision = true;
            beforePushIn = false;
            finishVision = null;
        } else {
            productVision = true;
            beforePushIn = true;
            finishVision = false;
        }
        ProductContext product = run.product;
        boolean finalResult = phenomenon == VISUAL_ALL_PASSED || phenomenon >= 7;
        boolean weightsReady = run.weights.containsKey(1) && run.weights.containsKey(2) && run.weights.containsKey(3);
        if (finalResult && weightsReady) {
            production.saveLensResults(product, run.weights.get(1), run.weights.get(2), run.weights.get(3),
                    productVision, beforePushIn, finishVision, defectCode);
        } else {
            production.saveVisionResult(product, productVision, beforePushIn, finishVision, defectCode);
        }
    }

    private int visualTimeoutSeconds() {
        try {
            int configured = config.getInt(ConfigKeys.VISION_NG_TIMEOUT_SECONDS);
            return configured > 0 ? configured : DEFAULT_NG_TIMEOUT_SECONDS;
        } catch (RuntimeException e) {
            return DEFAULT_NG_TIMEOUT_SECONDS;
        }
    }

    synchronized void restorePendingVisualResults() {
        if (exceptions == null) {
            return;
        }
        for (PendingVision pending : exceptions.findPending()) {
            if (inProgress.containsKey(pending.serialNo())) {
                continue;
            }
            ProductContext product;
            try {
                product = production.findLens(PLC_CAMERA_ID, pending.serialNo());
            } catch (RuntimeException e) {
                uiLog.error("恢复视觉等待任务失败: " + pending.serialNo() + "，" + e.getMessage());
                continue;
            }
            if (product == null) {
                uiLog.error("恢复视觉等待任务失败，MES 未查询到序列号: " + pending.serialNo());
                continue;
            }
            PackagingRun run = new PackagingRun(product, new HashMap<>());
            run.refreshedAtMillis = pending.refreshedAtMillis();
            run.visualDeadlineMillis = pending.deadlineAtMillis();
            run.visualTimeoutSeconds = pending.timeoutSeconds();
            inProgress.put(product.serialNo(), run);
            if (current == null || run.refreshedAtMillis >= current.refreshedAtMillis) {
                current = run;
            }
        }
        if (current != null) {
            variables.setValues(current.product.variables());
            stage = current.completed ? stage : "已恢复视觉等待任务";
        }
    }

    synchronized void expireVisualTimeouts(long now) {
        List<PackagingRun> expired = inProgress.values().stream()
                .filter(run -> run.product.kind() == ProductContext.Kind.LENS)
                .filter(run -> !run.completed && !run.visualResultReceived)
                .filter(run -> run.visualDeadlineMillis > 0 && now >= run.visualDeadlineMillis)
                .toList();
        for (PackagingRun run : expired) {
            String serialNo = run.product.serialNo();
            try {
                if (exceptions != null) {
                    exceptions.recordTimeout(serialNo, run.refreshedAtMillis, now, run.visualTimeoutSeconds);
                }
            } catch (RuntimeException e) {
                reportPollError("视觉超时异常保存失败: " + serialNo + "，" + e.getMessage());
                continue;
            }
            inProgress.remove(serialNo);
            if (run == current) {
                stage = "等待视觉结果超时";
                lastError = "序列号等待视觉结果超时: " + serialNo;
            }
            uiLog.error("序列号等待视觉结果超时: " + serialNo);
        }
    }

    private Callable<CommandResult> prepareDeviceCommand(int address, int command) {
        if (address < 104) {
            PackagingRun run = activeRun();
            return () -> executeScale(run, address - 100, command);
        }
        if (plcTestMode) {
            PackagingRun run = requireRun(null);
            int recipe = currentRecipe;
            Map<String, String> values = testProduct(recipe, run.product.serialNo()).variables();
            return address == 104 ? () -> executeLaser(run, recipe, command, values)
                    : () -> executePrint(run, recipe, values, true);
        }
        PackagingRun run = requireRun(address == 105 ? ProductContext.Kind.LENS : null);
        int recipe = currentRecipe;
        // R1–R4 must match the loaded product. Additional print recipes come from MW100.
        if (address == 104 || recipe <= 4) {
            requireMatchingRecipe(run.product, recipe);
        }
        Map<String, String> values = run.product.variables();
        return address == 104 ? () -> executeLaser(run, recipe, command, values)
                : () -> executePrint(run, recipe, values, false);
    }

    private CommandResult executeLaser(PackagingRun run, int recipe, int command, Map<String, String> values)
            throws Exception {
        ProductContext product = run.product;
        boolean front = command == 1;
        laser.markEzd(EzdTemplateFiles.recipeTemplateName(recipe, front), values);
        String markStage = front ? "正面打标完成" : "侧面打标完成";
        return new CommandResult(command, null, () -> {
            uiLog.info(markStage + ": " + product.serialNo());
            synchronized (this) {
                run.laserDone = true;
                if (run == activeRun() && !run.completed) {
                    stage = markStage;
                }
                completeIfReady(run);
            }
        });
    }

    private CommandResult executePrint(PackagingRun run, int recipe, Map<String, String> values, boolean testMode) {
        ProductContext product = run.product;
        try {
            if (testMode) {
                print.printForPackaging(recipe, values, TEST_PRODUCTION_DATE.atStartOfDay());
            } else {
                print.printForPackaging(recipe, values);
            }
        } catch (Exception e) {
            lastError = "标签打印失败: " + e.getMessage();
            uiLog.error(lastError);
            return new CommandResult(2);
        }
        return new CommandResult(1, null, () -> {
            uiLog.info("标签打印完成: " + product.serialNo());
            synchronized (this) {
                run.printDone = true;
                if (run == activeRun() && !run.completed) {
                    stage = "标签打印完成";
                }
                completeIfReady(run);
            }
        });
    }

    private CommandResult executeScale(PackagingRun run, int index, int command) throws Exception {
        if (command == 1) {
            scale.zero(index);
            return new CommandResult(1);
        }
        BigDecimal weight = scale.readStableWeight(index);
        return new CommandResult(2, weight, () -> recordWeight(run, index, weight));
    }

    private synchronized PackagingRun activeRun() {
        return plcTestMode ? testRun : current;
    }

    private synchronized void recordWeight(PackagingRun run, int index, BigDecimal weight) {
        if (run != null && !run.completed) {
            run.weights.put(index, weight);
            if (run == activeRun()) {
                stage = index + "#电子秤读取完成";
            }
            completeIfReady(run);
        }
    }

    private String completeIfReady(PackagingRun run) {
        if (run == testRun || run.completed || run.product.kind() == ProductContext.Kind.INJECTOR
                || plcTestMode) {
            return null;
        }
        ProductContext product = run.product;
        String completedStage = "包装结果已保存";
        try {
            VisionResult beforePushIn = run.vision.get(VisionResult.BEFORE_PUSH_IN);
            VisionResult secondary = run.vision.get(VisionResult.SECONDARY_PACKAGING);
            VisionResult finish = run.vision.get(VisionResult.FINISHED_PACKAGING);
            if (beforePushIn != null && !beforePushIn.passed()) {
                saveBeforePushInFailure(product, run.vision, beforePushIn);
                run.weights.clear();
                completedStage = "推入前视觉检测不合格，已记录且未称重";
            } else {
                if (!run.laserDone || !run.printDone || beforePushIn == null || secondary == null || finish == null
                        || !run.weights.containsKey(1) || !run.weights.containsKey(2)
                        || !run.weights.containsKey(3)) return null;
                // The database stores one code. Keep the NG from the lowest-numbered step.
                int defectCode = secondary.passed() ? finish.defectCode() : secondary.defectCode();
                production.saveLensResults(product, run.weights.get(1), run.weights.get(2), run.weights.get(3),
                        secondary.passed(), beforePushIn.passed(), finish.passed(), defectCode);
            }
            if (completedStage.equals("包装结果已保存")) {
                uiLog.info("包装数据保存完成: " + product.serialNo());
            }
            run.completed = true;
            if (exceptions != null) {
                exceptions.removePending(product.serialNo());
            }
            completedVision.put(product.serialNo(), Map.copyOf(run.vision));
            inProgress.remove(product.serialNo());
            if (run == current) {
                lastError = "";
                stage = completedStage;
            }
            return null;
        } catch (RuntimeException e) {
            String failure = "包装数据保存失败: " + product.serialNo() + "，" + e.getMessage();
            if (run == current) {
                lastError = failure;
                stage = "数据保存失败";
            }
            uiLog.error(failure);
            return failure;
        }
    }

    private void saveBeforePushInFailure(ProductContext product, Map<Integer, VisionResult> results,
                                         VisionResult beforePushIn) {
        VisionResult secondary = results.get(VisionResult.SECONDARY_PACKAGING);
        VisionResult finish = results.get(VisionResult.FINISHED_PACKAGING);
        production.saveVisionResult(product, secondary == null ? null : secondary.passed(), false,
                finish == null ? null : finish.passed(), beforePushIn.defectCode());
        uiLog.info("推入前视觉检测不合格，已记录且未称重: "
                + product.serialNo() + "，DefectCode=" + beforePushIn.defectCode());
    }

    private void requireMatchingRecipe(ProductContext product, int recipe) {
        int expected = product.kind() == ProductContext.Kind.INJECTOR ? 1
                : product.type().startsWith("L-312") ? 3
                : product.type().startsWith("L-313") ? 4 : 2;
        if (recipe != expected) {
            throw new IllegalStateException("PLC 配方与当前产品不匹配: MW100=" + recipe
                    + "，应为 " + expected);
        }
    }

    private synchronized PackagingRun requireRun(ProductContext.Kind kind) {
        PackagingRun run = activeRun();
        if (run == null || run.completed) {
            throw new IllegalStateException("请先通过 PLC 刷新载入产品");
        }
        if (kind != null && run.product.kind() != kind) {
            throw new IllegalStateException("当前产品类型不支持该操作: " + run.product.kind());
        }
        return run;
    }

    public boolean isRunning() {
        return executor != null;
    }

    public boolean isPlcTestMode() {
        return plcTestMode;
    }

    public synchronized Optional<ProductContext> currentProduct() {
        return Optional.ofNullable(activeRun()).map(run -> run.product);
    }

    public String stage() {
        return stage;
    }

    public String lastError() {
        return lastError;
    }

    public synchronized Map<Integer, BigDecimal> weights() {
        PackagingRun run = activeRun();
        return run == null ? Map.of() : Map.copyOf(run.weights);
    }

    public synchronized boolean isCompleted() {
        PackagingRun run = activeRun();
        return run != null && run.completed;
    }
}
