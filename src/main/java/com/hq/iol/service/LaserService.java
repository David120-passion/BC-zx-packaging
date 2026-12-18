package com.hq.iol.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hq.iol.config.ConfigKeys;
import com.hq.iol.config.ConfigService;
import com.hq.iol.device.laser.EzdDynamicParameters;
import com.hq.iol.device.laser.EzdTemplateFiles;
import com.hq.iol.device.laser.LaserDesign;
import com.hq.iol.device.laser.LaserDesignCompiler;
import com.hq.iol.device.laser.LaserDesignTransformer;
import com.hq.iol.device.laser.LaserEntity;
import com.hq.iol.device.laser.LaserProcessSettings;
import com.hq.iol.device.laser.LaserTransform;
import com.hq.iol.device.laser.LaserTransformSettings;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collections;
import java.util.Map;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

@Service
@ConditionalOnProperty(name = "app.mode", havingValue = "LASER_CLIENT", matchIfMissing = true)
public class LaserService {

    private static final Logger log = LoggerFactory.getLogger(LaserService.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<Map<String, EzdDynamicParameters.CodeExpression>> EZD_EXPRESSIONS =
            new TypeReference<>() {};
    private final ConfigService config;
    private final Supplier<LaserOperations> operationsFactory;
    private final EzdTemplateFiles ezdFiles;
    private final Object lifecycleLock = new Object();
    private final AtomicLong stopRequests = new AtomicLong();

    private volatile LaserOperations operations;
    private volatile boolean marking;
    private Path sdkDirectory;
    private LaserDesign design;
    private boolean testMode = true;

    @Autowired
    public LaserService(ConfigService config, ObjectProvider<LaserOperations> provider) {
        this(config, () -> Objects.requireNonNull(provider.getIfAvailable(),
                "激光打标桥接未初始化"));
    }

    public LaserService(ConfigService config, Supplier<LaserOperations> operationsFactory) {
        this.config = config;
        this.operationsFactory = operationsFactory;
        this.ezdFiles = new EzdTemplateFiles(config);
    }

    public List<LaserEntity> inspectEzd(String template) throws Exception {
        synchronized (lifecycleLock) {
            return loadEzd(ezdFiles.resolve(template));
        }
    }

    public Map<String, EzdDynamicParameters.CodeExpression> ezdExpressions(String template) throws IOException {
        synchronized (lifecycleLock) {
            return readEzdExpressions(ezdFiles.resolve(template));
        }
    }

    public void saveEzdExpression(String template, LaserEntity object, EzdDynamicParameters.CodeExpression expression)
            throws IOException {
        saveEzdExpressions(template, Collections.singletonMap(object, expression));
    }

    public Map<String, EzdDynamicParameters.CodeExpression> saveEzdExpressions(
            String template, Map<LaserEntity, EzdDynamicParameters.CodeExpression> changes) throws IOException {
        changes.forEach((object, expression) -> {
            if (expression != null && (!object.isText() || !EzdDynamicParameters.isUdiCodeObject(object.name()))) {
                throw new IllegalArgumentException("只有 udiCode 系列的 EZD 条码文本对象可以保存码表达式");
            }
        });
        synchronized (lifecycleLock) {
            Path file = ezdFiles.resolve(template);
            var rules = new LinkedHashMap<>(readEzdExpressions(file));
            changes.forEach((object, expression) -> {
                if (expression == null) {
                    rules.remove(object.name());
                } else {
                    rules.put(object.name(), expression);
                }
            });
            if (!changes.isEmpty()) config.saveAll(Map.of(ezdExpressionKey(file), MAPPER.writeValueAsString(rules)));
            return Map.copyOf(rules);
        }
    }

    private Map<String, EzdDynamicParameters.CodeExpression> readEzdExpressions(Path file) throws IOException {
        String json = config.get(ezdExpressionKey(file));
        if (json == null || json.isBlank()) {
            Path sidecar = file.resolveSibling(file.getFileName() + ".gs1.json");
            if (!Files.exists(sidecar)) return Map.of();
            return Map.copyOf(MAPPER.readValue(Files.readAllBytes(sidecar), EZD_EXPRESSIONS));
        }
        return Map.copyOf(MAPPER.readValue(json, EZD_EXPRESSIONS));
    }

    private static String ezdExpressionKey(Path file) {
        return "laser.ezd.expressions." + file.toAbsolutePath().normalize();
    }

    public List<LaserEntity> selectEzdFile(String template, Path file) throws Exception {
        synchronized (lifecycleLock) {
            List<LaserEntity> entities = loadEzd(EzdTemplateFiles.checkedFile(file));
            ezdFiles.set(template, file);
            return entities;
        }
    }

    public List<Path> listEzdFiles(Path directory) throws IOException {
        return EzdTemplateFiles.listDirectory(directory);
    }

    public List<String> listEzdTemplates(Path directory) throws IOException {
        return EzdTemplateFiles.listRecipeTemplates(directory);
    }

    public List<LaserEntity> verifyEzd(String template, Map<String, String> variables) throws Exception {
        synchronized (lifecycleLock) {
            return prepareEzd(template, variables);
        }
    }

    public void markEzd(String template, Map<String, String> variables) throws Exception {
        LaserOperations active = startEzdOutput(template, variables);
        try {
            active.mark(Duration.ofMillis(config.getInt(ConfigKeys.LASER_MARK_TIMEOUT_MS)));
        } finally {
            marking = false;
        }
    }

    public void redLightEzd(String template, Map<String, String> variables) throws Exception {
        LaserOperations active = startEzdOutput(template, variables);
        try {
            active.redLight();
        } finally {
            marking = false;
        }
    }

    private LaserOperations startEzdOutput(String template, Map<String, String> variables) throws Exception {
        long request = stopRequests.get();
        synchronized (lifecycleLock) {
            prepareEzd(template, variables);
            if (request != stopRequests.get()) throw new IllegalStateException("EZD 操作已取消");
            marking = true;
            return operations;
        }
    }

    private List<LaserEntity> prepareEzd(String template, Map<String, String> variables) throws Exception {
        Path file = ezdFiles.resolve(template);
        List<LaserEntity> entities = loadEzd(file);
        try {
            var bindings = EzdDynamicParameters.discover(entities, readEzdExpressions(file));
            Map<String, String> values = EzdDynamicParameters.objectValues(bindings, variables);
            if (values.isEmpty()) return entities;
            for (var entry : values.entrySet()) {
                operations.updateEzdText(entry.getKey(), entry.getValue());
            }
            List<LaserEntity> updated = operations.readEzdEntities();
            verifyEzdReadback(entities, updated, values);
            for (var entry : bindings.entrySet()) {
                if (entry.getValue().isGs1()) {
                    operations.replaceEzdGs1(entry.getKey(), values.get(entry.getKey()), entry.getValue().rotation());
                }
            }
            return updated;
        } catch (Exception e) {
            closeConnection();
            throw e;
        }
    }

    private List<LaserEntity> loadEzd(Path file) throws Exception {
        ensureIdle();
        prepareConnection(false);
        try {
            List<LaserEntity> entities = operations.loadEzd(file);
            if (entities.isEmpty()) throw new IllegalStateException("EZD 模板没有可读取对象");
            EzdDynamicParameters.discover(entities);
            design = null;
            return entities;
        } catch (Exception e) {
            closeConnection();
            throw e;
        }
    }

    private static void verifyEzdReadback(List<LaserEntity> original, List<LaserEntity> updated,
                                          Map<String, String> values) {
        EzdDynamicParameters.discover(updated);
        Map<String, LaserEntity> actual = new HashMap<>();
        updated.forEach(entity -> actual.put(entity.name(), entity));
        for (LaserEntity entity : original) {
            var readback = actual.get(entity.name());
            if (readback == null) throw new IllegalStateException("EZD 缺少对象: " + entity.name());
            String expected = values.getOrDefault(entity.name(), entity.text());
            if (!Objects.equals(expected, readback.text())) {
                throw new IllegalStateException("EZD 参数写入后读回不一致: " + entity.name());
            }
        }
        if (original.size() != updated.size()) throw new IllegalStateException("EZD 对象数量在写入后发生变化");
    }

    public String previewDesign(String designJson, Map<String, String> variables) {
        return compileDesign(designJson, variables).summary();
    }

    public byte[] previewDesignImage(String designJson, Map<String, String> variables,
                                     LaserTransform transform, LaserProcessSettings process) throws Exception {
        LaserDesign compiled = LaserDesignTransformer.apply(
                LaserDesignCompiler.compile(process.applyToTemplate(designJson), variables), transform);
        synchronized (lifecycleLock) {
            ensureIdle();
            Path sdk = sdkDirectory();
            if (operations == null || !sdk.equals(sdkDirectory)) {
                prepareConnection(sdk, true, true);
            }
            try {
                operations.buildDesign(compiled);
                byte[] png = operations.previewPng();
                design = compiled;
                return png;
            } catch (Exception e) {
                closeConnection();
                throw e;
            }
        }
    }

    public void markDesign(String designJson, Map<String, String> variables, boolean useTestMode) throws Exception {
        long started = System.nanoTime();
        LaserDesign compiled = compileDesign(designJson, variables);
        long compiledAt = System.nanoTime();
        LaserOperations active;
        synchronized (lifecycleLock) {
            ensureIdle();
            prepareConnection(useTestMode);
            try {
                operations.buildDesign(compiled);
                design = compiled;
                marking = true;
                active = operations;
            } catch (Exception e) {
                closeConnection();
                throw e;
            }
        }
        long markingStarted = System.nanoTime();
        log.info("激光打标模板编译耗时={} ms，准备设备及构建设计耗时={} ms",
                TimeUnit.NANOSECONDS.toMillis(compiledAt - started),
                TimeUnit.NANOSECONDS.toMillis(markingStarted - compiledAt));
        try {
            active.mark(Duration.ofMillis(config.getInt(ConfigKeys.LASER_MARK_TIMEOUT_MS)));
        } finally {
            marking = false;
            log.info("激光设备打标调用耗时={} ms",
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - markingStarted));
        }
    }

    public void redLightDesign(String designJson, Map<String, String> variables) throws Exception {
        LaserDesign compiled = compileDesign(designJson, variables);
        LaserOperations active;
        synchronized (lifecycleLock) {
            ensureIdle();
            prepareConnection(false);
            try {
                operations.buildDesign(compiled);
                design = compiled;
                marking = true;
                active = operations;
            } catch (Exception e) {
                closeConnection();
                throw e;
            }
        }
        try {
            active.redLight();
        } finally {
            marking = false;
        }
    }

    public void stopMarking() throws Exception {
        stopRequests.incrementAndGet();
        LaserOperations active = operations;
        if (active != null) {
            active.stopMarking();
        }
    }

    public boolean isMarking() {
        return marking;
    }

    public boolean isLoaded() {
        return design != null;
    }

    public Path sdkDirectory() {
        String configured = config.get(ConfigKeys.LASER_SDK_DIRECTORY);
        if (configured != null && !configured.isBlank()) {
            return Path.of(configured).toAbsolutePath().normalize();
        }
        String executable = System.getProperty("jpackage.app-path", "");
        if (!executable.isBlank()) {
            return Path.of(executable).toAbsolutePath().getParent().resolve("laser-sdk");
        }
        return Path.of("src/main/laser-sdk").toAbsolutePath().normalize();
    }

    private LaserDesign compileDesign(String designJson, Map<String, String> variables) {
        LaserDesign compiled = LaserDesignCompiler.compile(LaserProcessSettings.applySaved(config, designJson),
                variables);
        return LaserDesignTransformer.apply(compiled, LaserTransformSettings.load(config, compiled.name()));
    }

    private void prepareConnection(boolean useTestMode) throws Exception {
        prepareConnection(sdkDirectory(), useTestMode, false);
    }

    private void prepareConnection(Path sdk, boolean useTestMode, boolean preview) throws Exception {
        if (operations != null && sdk.equals(sdkDirectory) && testMode == useTestMode) {
            return;
        }
        closeConnection();
        if (!Files.isRegularFile(sdk.resolve("MarkEzd.dll"))) {
            throw new IllegalArgumentException("SDK 目录缺少 MarkEzd.dll: " + sdk);
        }
        if (!Files.isRegularFile(sdk.resolve("EZCAD.CFG"))) {
            throw new IllegalArgumentException("SDK 目录缺少 EZCAD.CFG: " + sdk);
        }
        operations = Objects.requireNonNull(operationsFactory.get(), "激光打标桥接未初始化");
        try {
            if (preview) {
                operations.initializeForPreview(sdk);
            } else {
                operations.initialize(sdk, useTestMode);
            }
            sdkDirectory = sdk;
            testMode = useTestMode;
        } catch (Exception e) {
            closeConnection();
            throw e;
        }
    }

    private void ensureIdle() {
        if (marking) {
            throw new IllegalStateException("正在打标，请先停止或等待完成");
        }
    }

    @PreDestroy
    public void close() {
        synchronized (lifecycleLock) {
            closeConnection();
        }
    }

    private void closeConnection() {
        LaserOperations current = operations;
        operations = null;
        sdkDirectory = null;
        design = null;
        testMode = true;
        if (current != null) {
            current.close();
        }
    }
}
