package com.hq.iol.service;

import com.hq.iol.label.PrintTemplateVariables;
import com.hq.iol.label.TemplateVariable;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.regex.Pattern;

@Service
public class VariableService {

    private static final Pattern VALID_KEY = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,63}");

    private final ConcurrentMap<String, String> values = new ConcurrentHashMap<>();

    public List<TemplateVariable> list() {
        return PrintTemplateVariables.all();
    }

    public void setValue(String key, String value) {
        String normalized = normalizeKey(key);
        if (value == null) {
            values.remove(normalized);
        } else {
            values.put(normalized, value);
        }
    }

    public void setValues(Map<String, String> entries) {
        entries.forEach(this::setValue);
    }

    public Optional<String> get(String key) {
        return Optional.ofNullable(values.get(key));
    }

    public Map<String, String> snapshot() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    public Map<String, String> withOverrides(Map<String, String> overrides) {
        Map<String, String> merged = new LinkedHashMap<>(values);
        merged.putAll(overrides);
        return Collections.unmodifiableMap(merged);
    }

    private static String normalizeKey(String key) {
        String normalized = key == null ? "" : key.trim();
        if (!VALID_KEY.matcher(normalized).matches()) {
            throw new IllegalArgumentException(
                    "变量名须以字母或下划线开头，仅含字母、数字、下划线，最多 64 个字符");
        }
        return normalized;
    }
}
