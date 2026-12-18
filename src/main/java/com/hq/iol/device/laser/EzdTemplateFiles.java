package com.hq.iol.device.laser;

import com.hq.iol.config.ConfigKeys;
import com.hq.iol.config.ConfigService;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class EzdTemplateFiles {

    private static final String CONFIG_PREFIX = "laser.ezd.file.";
    // Only verified, migrated assets belong in the runtime fallback directory.
    private static final String BUNDLED_DIRECTORY = "ezd-templates/migrated/";
    private static final Pattern RECIPE_REQUEST = Pattern.compile("R[1-9][0-9]*-(正面|侧面)");
    private static final Pattern RECIPE_FILENAME = Pattern.compile("(R[1-9][0-9]*)-(.+)-(正面|侧面)");
    private final ConfigService config;
    private final Map<String, Path> bundledFiles = new HashMap<>();

    public EzdTemplateFiles(ConfigService config) {
        this.config = config;
    }

    public Path resolve(String template) throws IOException {
        if (template == null || template.isBlank() || template.length() > 251
                || template.matches(".*[\\\\/:*?\"<>|\\x00-\\x1F].*")) {
            throw new IllegalArgumentException("EZD 模板名称无效");
        }
        String directory = config.get(ConfigKeys.LASER_EZD_DIRECTORY);
        if (directory != null && !directory.isBlank()) {
            return resolveRecipeFile(Path.of(directory), template);
        }
        if (RECIPE_REQUEST.matcher(template).matches() || recipeKey(template) != null) {
            throw new FileNotFoundException("请先在打标客户端选择 EZD 文件夹: " + template);
        }
        if (template.contains("..")) throw new IllegalArgumentException("EZD 模板名称无效");
        String configured = config.get(CONFIG_PREFIX + template);
        if (configured != null && !configured.isBlank()) {
            return checkedFile(Path.of(configured));
        }
        Path cached = bundledFiles.get(template);
        if (cached != null && Files.isRegularFile(cached)) return cached;
        var matches = bundledResources().stream()
                .filter(resource -> matchesTemplate(Path.of(resource.getFilename()), template)).toList();
        if (matches.size() > 1) throw new IOException("内置 EZD 模板存在多个匹配文件: " + template);
        if (matches.isEmpty()) throw new FileNotFoundException("打标机未配置已迁移的 EZD 文件: " + template);
        try (InputStream source = matches.getFirst().getInputStream()) {
            Path copy = Files.createTempFile("iol-ezd-", ".ezd");
            copy.toFile().deleteOnExit();
            Files.copy(source, copy, StandardCopyOption.REPLACE_EXISTING);
            bundledFiles.put(template, copy);
            return copy;
        }
    }

    public void set(String template, Path file) throws IOException {
        config.saveAll(Map.of(CONFIG_PREFIX + template, checkedFile(file).toString()));
    }

    public static List<Path> listDirectory(Path directory) throws IOException {
        Path path = directory.toAbsolutePath().normalize();
        if (!Files.isDirectory(path)) {
            throw new FileNotFoundException("EZD 文件夹不存在: " + path);
        }
        try (var files = Files.list(path)) {
            return files.filter(Files::isRegularFile)
                    .filter(file -> file.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".ezd"))
                    .sorted(Comparator.comparing(file -> file.getFileName().toString(), String.CASE_INSENSITIVE_ORDER))
                    .toList();
        }
    }

    public static boolean matchesTemplate(Path file, String template) {
        String fileName = file.getFileName().toString();
        String expected = template + ".ezd";
        if (fileName.equalsIgnoreCase(expected)) return true;
        int separator = fileName.indexOf('-');
        return separator > 0
                && fileName.substring(0, separator).chars().allMatch(Character::isDigit)
                && fileName.substring(separator + 1).equalsIgnoreCase(expected);
    }

    public static String templateName(Path file) {
        return fileStem(file).replaceFirst("^[0-9]+-(?=.)", "");
    }

    private static String fileStem(Path file) {
        String fileName = file.getFileName().toString();
        return fileName.substring(0, fileName.length() - 4);
    }

    public static String recipeTemplateName(int recipe, boolean front) {
        if (recipe <= 0) throw new IllegalArgumentException("PLC 配方号无效: " + recipe);
        return "R" + recipe + (front ? "-正面" : "-侧面");
    }

    public static List<String> listRecipeTemplates(Path directory) throws IOException {
        return listDirectory(directory).stream().map(EzdTemplateFiles::fileStem)
                .filter(name -> recipeKey(name) != null)
                .toList();
    }

    private static Path resolveRecipeFile(Path directory, String template) throws IOException {
        boolean recipeRequest = RECIPE_REQUEST.matcher(template).matches();
        String key = recipeRequest ? template : recipeKey(template);
        if (key == null) {
            throw new FileNotFoundException("EZD 模板名称须符合 R<配方号>-<名称>-正面/侧面: " + template);
        }

        List<Path> matches = listDirectory(directory).stream()
                .filter(file -> key.equals(recipeKey(fileStem(file))))
                .toList();
        if (matches.size() > 1) {
            String names = matches.stream().map(file -> file.getFileName().toString())
                    .collect(Collectors.joining("、"));
            throw new IOException("EZD 模板存在多个匹配文件 " + key + ": " + names);
        }
        if (matches.isEmpty() || (!recipeRequest && !template.equals(fileStem(matches.getFirst())))) {
            throw new FileNotFoundException("未找到 EZD 模板: " + template);
        }
        return checkedFile(matches.getFirst());
    }

    private static String recipeKey(String name) {
        var matcher = RECIPE_FILENAME.matcher(name);
        return matcher.matches() && !matcher.group(2).isBlank()
                ? matcher.group(1) + "-" + matcher.group(3) : null;
    }

    public static List<String> bundledTemplateNames() {
        try {
            return bundledResources().stream().map(resource -> templateName(Path.of(resource.getFilename())))
                    .distinct().sorted().toList();
        } catch (IOException e) {
            throw new IllegalStateException("无法列出内置 EZD 模板", e);
        }
    }

    private static List<org.springframework.core.io.Resource> bundledResources() throws IOException {
        return Arrays.asList(new PathMatchingResourcePatternResolver()
                .getResources("classpath*:" + BUNDLED_DIRECTORY + "*.ezd"));
    }

    public static Path checkedFile(Path file) throws IOException {
        Path path = file.toAbsolutePath().normalize();
        if (!path.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".ezd")
                || !Files.isRegularFile(path) || Files.size(path) == 0) {
            throw new FileNotFoundException("EZD 文件不存在或为空: " + path);
        }
        return path;
    }
}

