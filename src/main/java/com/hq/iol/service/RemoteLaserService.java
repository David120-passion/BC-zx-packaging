package com.hq.iol.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hq.iol.config.ConfigKeys;
import com.hq.iol.config.ConfigService;
import com.hq.iol.device.laser.LaserProcessSettings;
import com.hq.iol.device.laser.EzdDynamicParameters;
import com.hq.iol.device.laser.LaserEntity;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
@ConditionalOnProperty(name = "app.mode", havingValue = "HOST")
public class RemoteLaserService extends LaserService {

    private final ConfigService config;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).build();

    public RemoteLaserService(ConfigService config, ObjectProvider<LaserOperations> previewOperations) {
        super(config, previewOperations);
        this.config = config;
        String configured = config.get(ConfigKeys.LASER_REMOTE_URL);
        if (configured == null || configured.isBlank()
                || "http://127.0.0.1:8023".equals(configured.trim())) {
            config.saveAll(Map.of(ConfigKeys.LASER_REMOTE_URL, "http://192.168.100.120:8023"));
        }
    }

    @Override
    public void markDesign(String designJson, Map<String, String> variables, boolean useTestMode) throws Exception {
        post("mark", Map.of("designJson", LaserProcessSettings.applySaved(config, designJson),
                "variables", variables, "testMode", useTestMode));
    }

    @Override
    public void redLightDesign(String designJson, Map<String, String> variables) throws Exception {
        post("redLight", Map.of("designJson", LaserProcessSettings.applySaved(config, designJson), "variables", variables));
    }

    @Override
    public void stopMarking() throws Exception {
        post("stop", Map.of());
    }

    @Override
    public List<LaserEntity> inspectEzd(String template) throws Exception {
        return entities(post("ezd/inspect", Map.of("template", template)));
    }

    @Override
    public List<LaserEntity> verifyEzd(String template, Map<String, String> variables) throws Exception {
        return entities(post("ezd/verify", ezdRequest(template, variables)));
    }

    @Override
    public void markEzd(String template, Map<String, String> variables) throws Exception {
        long markMillis = Math.max(120_000, config.getInt(ConfigKeys.LASER_MARK_TIMEOUT_MS));
        post("ezd/mark", ezdRequest(template, variables), Duration.ofMillis(markMillis + 45_000));
    }

    @Override
    public void redLightEzd(String template, Map<String, String> variables) throws Exception {
        post("ezd/redLight", ezdRequest(template, variables));
    }

    @Override
    public List<LaserEntity> selectEzdFile(String template, Path file) {
        throw new UnsupportedOperationException("请在打标机客户端选择本地 EZD 文件");
    }

    private static Map<String, ?> ezdRequest(String template, Map<String, String> variables) {
        Map<String, String> selected = new LinkedHashMap<>();
        for (String key : EzdDynamicParameters.KEYS) {
            String value = variables.get(key);
            if (value != null) selected.put(key, value);
        }
        return Map.of("template", template, "variables", selected);
    }

    private List<LaserEntity> entities(JsonNode response) {
        return mapper.convertValue(response.path("result"), new TypeReference<List<LaserEntity>>() {});
    }

    private JsonNode post(String action, Map<String, ?> body) throws Exception {
        return post(action, body, Duration.ofSeconds(30));
    }

    private JsonNode post(String action, Map<String, ?> body, Duration timeout) throws Exception {
        String base = config.get(ConfigKeys.LASER_REMOTE_URL).trim();
        if (base.isEmpty()) {
            throw new IllegalStateException("激光打标机客户端地址未配置");
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(base + "/api/laser/" + action))
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                .build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            if (response.statusCode() == 404 && action.startsWith("ezd/")) {
                throw new IllegalStateException("打标机客户端尚未升级 EZD 动态打标接口");
            }
            throw new IllegalStateException("远程激光调用失败: " + response.body());
        }
        JsonNode result = mapper.readTree(response.body());
        if (!result.path("ok").asBoolean()) throw new IllegalStateException("远程激光调用失败: " + response.body());
        return result;
    }
}
