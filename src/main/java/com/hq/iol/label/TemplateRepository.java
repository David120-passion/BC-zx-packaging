package com.hq.iol.label;

import com.hq.iol.config.DbInitializer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;

/** 标签模板 CRUD。内置模板（builtin=1）禁止删除；seed 幂等。 */
@org.springframework.context.annotation.Primary
@Repository
public class TemplateRepository {

    private final JdbcTemplate jdbc;
    private final String table;

    @org.springframework.beans.factory.annotation.Autowired
    public TemplateRepository(JdbcTemplate jdbc, DbInitializer initializer) {
        this(jdbc, initializer, "label_template");
    }

    public TemplateRepository(JdbcTemplate jdbc, DbInitializer initializer, String table) {
        if (!java.util.Set.of("label_template", "laser_template").contains(table)) {
            throw new IllegalArgumentException("不支持的模板表: " + table);
        }
        this.jdbc = jdbc;
        this.table = table;
    }

    public List<LabelTemplate> findAll() {
        return jdbc.query("SELECT id,name,design_json,builtin,updated_at FROM "+table+" ORDER BY id",
                (rs, n) -> new LabelTemplate(rs.getLong(1), rs.getString(2),
                        rs.getString(3), rs.getInt(4) == 1, rs.getString(5)));
    }

    public LabelTemplate findByName(String name) {
        List<LabelTemplate> list = jdbc.query(
                "SELECT id,name,design_json,builtin,updated_at FROM "+table+" WHERE name=?",
                (rs, n) -> new LabelTemplate(rs.getLong(1), rs.getString(2),
                        rs.getString(3), rs.getInt(4) == 1, rs.getString(5)), name);
        if (list.isEmpty()) {
            throw new IllegalStateException("模板不存在: " + name);
        }
        return list.get(0);
    }

    public LabelTemplate findPrintTemplate(int recipe) {
        List<LabelTemplate> matches = printTemplatesForRecipe(recipe);
        if (matches.isEmpty()) {
            throw new IllegalStateException("未找到 PLC 配方 R" + recipe + " 对应的打印模板。");
        }
        if (matches.size() > 1) {
            throw new IllegalStateException("PLC 配方 R" + recipe + " 对应多个打印模板，请修正模板名称。");
        }
        return matches.getFirst();
    }

    public synchronized void insertPrintTemplate(String name, String designJson) {
        validatePrintName(null, name);
        insert(name, designJson, false);
    }

    public synchronized void savePrintTemplate(String oldName, String name, String designJson) {
        validatePrintName(oldName, name);
        int count = jdbc.update("UPDATE " + table + " SET name=?, design_json=?, updated_at=? WHERE name=?",
                name, designJson, Instant.now().toString(), oldName);
        if (count == 0) {
            throw new IllegalStateException("模板不存在: " + oldName);
        }
    }

    private void validatePrintName(String oldName, String name) {
        int recipe = PrintTemplateName.requireRecipe(name);
        boolean used = printTemplatesForRecipe(recipe).stream()
                .anyMatch(template -> !template.name().equals(oldName));
        if (used) {
            throw new IllegalArgumentException("配方 R" + recipe + " 已有打印模板，请使用其他配方号。");
        }
    }

    private List<LabelTemplate> printTemplatesForRecipe(int recipe) {
        return jdbc.query("SELECT id,name,design_json,builtin,updated_at FROM " + table + " WHERE name GLOB ?",
                (rs, n) -> new LabelTemplate(rs.getLong(1), rs.getString(2),
                        rs.getString(3), rs.getInt(4) == 1, rs.getString(5)), "R" + recipe + "-*")
                .stream().filter(template -> PrintTemplateName.recipeOf(template.name()) == recipe && recipe > 0)
                .toList();
    }

    public void insert(String name, String designJson, boolean builtin) {
        if (jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE name=?",
                Integer.class, name) > 0) {
            throw new IllegalStateException("模板已存在: " + name);
        }
        jdbc.update("INSERT INTO "+table+"(name,design_json,builtin,updated_at) VALUES(?,?,?,?)",
                name, designJson, builtin ? 1 : 0, Instant.now().toString());
    }

    public void update(String name, String designJson) {
        int n = jdbc.update("UPDATE "+table+" SET design_json=?, updated_at=? WHERE name=?",
                designJson, Instant.now().toString(), name);
        if (n == 0) {
            throw new IllegalStateException("模板不存在: " + name);
        }
    }

    /** 同名模板已存在则拒绝（含内置模板，内置模板内容升级用迁移而非 seed）。 */
    public void seed(String name, String designJson, boolean builtin) {
        if (jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE name=?",
                Integer.class, name) == 0) {
            jdbc.update("INSERT INTO "+table+"(name,design_json,builtin,updated_at) VALUES(?,?,?,?)",
                    name, designJson, builtin ? 1 : 0, Instant.now().toString());
        }
    }

    public void delete(String name) {
        LabelTemplate t = findByNameOrNull(name);
        if (t == null) {
            return;
        }
        if (t.builtin()) {
            throw new IllegalStateException("内置模板不可删除: " + name);
        }
        jdbc.update("DELETE FROM "+table+" WHERE name=?", name);
    }

    private LabelTemplate findByNameOrNull(String name) {
        List<LabelTemplate> list = jdbc.query(
                "SELECT id,name,design_json,builtin,updated_at FROM "+table+" WHERE name=?",
                (rs, n) -> new LabelTemplate(rs.getLong(1), rs.getString(2),
                        rs.getString(3), rs.getInt(4) == 1, rs.getString(5)), name);
        return list.isEmpty() ? null : list.get(0);
    }
}
