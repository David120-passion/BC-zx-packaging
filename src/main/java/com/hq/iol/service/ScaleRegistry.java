package com.hq.iol.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hq.iol.config.ConfigKeys;
import com.hq.iol.config.ConfigService;
import com.hq.iol.device.scale.ScaleProfile;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** 最多三台电子秤的命名配置与当前设备选择。 */
@Service
public class ScaleRegistry {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<List<ScaleProfile>> PROFILE_LIST = new TypeReference<>() {
    };

    private final ConfigService config;

    public ScaleRegistry(ConfigService config) {
        this.config = config;
    }

    public List<ScaleProfile> list() {
        String json = config.get(ConfigKeys.SCALE_PROFILES);
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<ScaleProfile> profiles = MAPPER.readValue(json, PROFILE_LIST);
            return List.copyOf(profiles);
        } catch (Exception e) {
            if (e instanceof IllegalStateException illegalState) {
                throw illegalState;
            }
            throw new IllegalStateException("电子秤配置无法解析，请重新保存设备列表", e);
        }
    }

    public ScaleProfile get(int index) {
        if (index < 1 || index > 3) {
            throw new IllegalArgumentException("电子秤编号仅支持 1–3: " + index);
        }
        String number = Integer.toString(index);
        return list().stream().filter(profile -> profile.name().contains(number)).findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "未配置名称中包含 " + number + " 的电子秤，请在电子秤连接中添加并命名"));
    }

    public ScaleProfile active() {
        return findActive().orElseThrow(() -> new IllegalStateException("尚未配置电子秤，请先扫描串口并添加"));
    }

    public Optional<ScaleProfile> findActive() {
        String activeId = config.get(ConfigKeys.SCALE_ACTIVE);
        List<ScaleProfile> profiles = list();
        return profiles.stream().filter(profile -> profile.id().equals(activeId)).findFirst()
                .or(() -> profiles.stream().findFirst());
    }

    public void setActive(String id) {
        saveAll(list(), id);
    }

    public synchronized void saveAll(List<ScaleProfile> profiles, String activeId) {
        if (profiles == null) {
            throw new IllegalArgumentException("电子秤列表不能为空");
        }
        if (profiles.size() > 3) {
            throw new IllegalArgumentException("最多支持三台电子秤");
        }
        Set<String> ids = new HashSet<>();
        profiles.forEach(profile -> {
            if (!ids.add(profile.id())) {
                throw new IllegalArgumentException("电子秤 ID 重复: " + profile.id());
            }
        });
        ScaleProfile active = profiles.stream().filter(profile -> profile.id().equals(activeId))
                .findFirst().orElse(null);
        if (!profiles.isEmpty() && active == null) {
            throw new IllegalArgumentException("当前电子秤不存在: " + activeId);
        }
        if (profiles.isEmpty() && activeId != null && !activeId.isBlank()) {
            throw new IllegalArgumentException("空电子秤列表不能设置当前设备: " + activeId);
        }
        try {
            config.saveAll(java.util.Map.of(
                    ConfigKeys.SCALE_PROFILES, MAPPER.writeValueAsString(List.copyOf(profiles)),
                    ConfigKeys.SCALE_ACTIVE, active == null ? "" : active.id(),
                    ConfigKeys.SCALE_PORT, active == null ? "" : active.port()));
        } catch (Exception e) {
            if (e instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException("电子秤配置保存失败", e);
        }
    }
}
