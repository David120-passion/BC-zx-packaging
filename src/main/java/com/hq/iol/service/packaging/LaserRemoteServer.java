package com.hq.iol.service.packaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.hq.iol.config.ConfigKeys;
import com.hq.iol.config.ConfigService;
import com.hq.iol.device.laser.LaserEntity;
import com.hq.iol.service.LaserService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

@Service
@ConditionalOnProperty(name = "app.mode", havingValue = "LASER_CLIENT")
public class LaserRemoteServer {

    private final LaserService laser;
    private final ConfigService config;
    private final ObjectMapper mapper = new ObjectMapper();
    private HttpServer server;

    public LaserRemoteServer(LaserService laser, ConfigService config) {
        this.laser = laser;
        this.config = config;
    }

    @PostConstruct
    public void start() throws IOException {
        String host = config.get(ConfigKeys.LASER_SERVER_HOST).trim();
        int port = config.getInt(ConfigKeys.LASER_SERVER_PORT);
        server = HttpServer.create(new InetSocketAddress(InetAddress.getByName(host), port), 0);
        server.createContext("/api/laser/status", this::status);
        server.createContext("/api/laser/ezd/inspect", exchange -> handle(exchange, () -> {
            JsonNode body = readBody(exchange);
            return entityResult(laser.inspectEzd(body.path("template").asText()));
        }));
        server.createContext("/api/laser/ezd/verify", exchange -> handle(exchange, () -> {
            JsonNode body = readBody(exchange);
            return entityResult(laser.verifyEzd(body.path("template").asText(), textVariables(body)));
        }));
        server.createContext("/api/laser/ezd/mark", exchange -> handle(exchange, () -> {
            JsonNode body = readBody(exchange);
            laser.markEzd(body.path("template").asText(), textVariables(body));
            return "打标完成";
        }));
        server.createContext("/api/laser/ezd/redLight", exchange -> handle(exchange, () -> {
            JsonNode body = readBody(exchange);
            laser.redLightEzd(body.path("template").asText(), textVariables(body));
            return "红光已结束";
        }));
        server.createContext("/api/laser/mark", exchange -> handle(exchange, () -> {
            JsonNode body = readBody(exchange);
            laser.markDesign(body.path("designJson").asText(), variables(body), body.path("testMode").asBoolean(false));
            return "打标完成";
        }));
        server.createContext("/api/laser/redLight", exchange -> handle(exchange, () -> {
            JsonNode body = readBody(exchange);
            laser.redLightDesign(body.path("designJson").asText(), variables(body));
            return "红光已结束";
        }));
        server.createContext("/api/laser/stop", exchange -> handle(exchange, () -> {
            laser.stopMarking();
            return "已停止";
        }));
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread thread = new Thread(r, "laser-http-worker");
            thread.setDaemon(true);
            return thread;
        }));
        server.start();
    }

    private void status(HttpExchange exchange) throws IOException {
        respond(exchange, 200, mapper.createObjectNode().put("ok", true).put("status", "ready"));
    }

    private void handle(HttpExchange exchange, Action action) throws IOException {
        try {
            if (!"POST".equals(exchange.getRequestMethod())) {
                respond(exchange, 405, mapper.createObjectNode().put("ok", false).put("message", "请使用 POST"));
                return;
            }
            Object result = action.run();
            var response = mapper.createObjectNode().put("ok", true);
            if (result instanceof String message) {
                response.put("message", message);
            } else {
                response.set("result", (JsonNode) result);
            }
            respond(exchange, 200, response);
        } catch (Exception e) {
            respond(exchange, 400, mapper.createObjectNode().put("ok", false)
                    .put("message", e.getMessage() == null ? e.toString() : e.getMessage()));
        } finally {
            exchange.close();
        }
    }

    private JsonNode readBody(HttpExchange exchange) throws IOException {
        return mapper.readTree(exchange.getRequestBody().readAllBytes());
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> variables(JsonNode body) {
        return body.path("variables").isObject() ? mapper.convertValue(body.path("variables"), Map.class) : Map.of();
    }

    private static Map<String, String> textVariables(JsonNode body) {
        JsonNode variables = body.path("variables");
        if (!variables.isObject()) throw new IllegalArgumentException("缺少动态参数");
        Map<String, String> result = new LinkedHashMap<>();
        variables.fields().forEachRemaining(field -> {
            if (!field.getValue().isTextual()) throw new IllegalArgumentException("参数须为文本: " + field.getKey());
            result.put(field.getKey(), field.getValue().textValue());
        });
        return result;
    }

    private ArrayNode entityResult(List<LaserEntity> entities) {
        ArrayNode result = mapper.createArrayNode();
        for (LaserEntity entity : entities) {
            result.addObject().put("name", entity.name()).put("text", entity.text()).put("order", entity.order());
        }
        return result;
    }

    private static void respond(HttpExchange exchange, int status, JsonNode body) throws IOException {
        byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    public int actualPort() {
        return server == null ? -1 : server.getAddress().getPort();
    }

    @PreDestroy
    public void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    @FunctionalInterface
    private interface Action {
        Object run() throws Exception;
    }
}
