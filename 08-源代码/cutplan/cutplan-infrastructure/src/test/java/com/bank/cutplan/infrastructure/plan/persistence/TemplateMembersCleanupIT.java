package com.bank.cutplan.infrastructure.plan.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.infrastructure.support.PostgresTestSupport;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 存量模板骨架清洗迁移（G-88-1 / 切片 S-105）真库核对。
 *
 * <p>只有真库才验得出：jsonb 路径改写是否只动 members、数组长度判空是否漏掉空数组、
 * 重复执行是否幂等。拿内存库或纯文本断言等于没测。
 */
class TemplateMembersCleanupIT {

    private static final String URL = PostgresTestSupport.url();
    private static final String USER = PostgresTestSupport.username();
    private static final String PASSWORD = PostgresTestSupport.password();
    private static final String SCRIPT = "/db/migration/V2027010101__plan_template_clear_members.sql";

    private static String sql;

    @BeforeAll
    static void initSchema() throws Exception {
        Flyway.configure()
            .dataSource(URL, USER, PASSWORD)
            .locations("classpath:db/migration")
            .baselineOnMigrate(true)
            .load()
            .migrate();
        try (InputStream in = TemplateMembersCleanupIT.class.getResourceAsStream(SCRIPT)) {
            assertThat(in).as("迁移脚本必须在 classpath 上：" + SCRIPT).isNotNull();
            sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @BeforeEach
    void clean() throws Exception {
        exec("DELETE FROM plan_template");
    }

    @Test
    @DisplayName("存量骨架：members 清成空数组，tasks/fields 一字不动，第二次执行影响 0 行")
    void clearsMembersOnlyAndIsIdempotent() throws Exception {
        exec("INSERT INTO plan_template (template_key, template_name, version, structure,"
            + " created_by, updated_by) VALUES ('legacy_key', '老模板', 1,"
            + " '{\"tasks\":[{\"ref\":\"T1\",\"name\":\"切换\",\"durationMinutes\":60}],"
            + "\"dependencies\":[],\"fields\":[{\"fieldKey\":\"k1\",\"fieldName\":\"字段\","
            + "\"fieldType\":\"TEXT\"}],\"members\":[{\"userId\":1001,\"role\":\"OWNER\","
            + "\"dataScope\":\"全行\"},{\"userId\":1002,\"role\":\"VIEWER\","
            + "\"dataScope\":\"sys-a,sys-b\"}]}'::jsonb, 9, 9)");

        assertThat(run()).as("首次执行应清掉 1 行").isEqualTo(1);

        String members = text("SELECT structure->'members' FROM plan_template"
            + " WHERE template_key = 'legacy_key'");
        assertThat(members).isEqualTo("[]");
        assertThat(text("SELECT structure->'tasks'->0->>'name' FROM plan_template"
            + " WHERE template_key = 'legacy_key'")).isEqualTo("切换");
        assertThat(text("SELECT jsonb_array_length(structure->'tasks') FROM plan_template"
            + " WHERE template_key = 'legacy_key'")).isEqualTo("1");
        assertThat(text("SELECT structure->'fields'->0->>'fieldKey' FROM plan_template"
            + " WHERE template_key = 'legacy_key'")).isEqualTo("k1");
        assertThat(text("SELECT structure->'dependencies' FROM plan_template"
            + " WHERE template_key = 'legacy_key'")).isEqualTo("[]");

        assertThat(run()).as("重复执行幂等（已清空的行不再命中）").isEqualTo(0);
    }

    @Test
    @DisplayName("无 members 键 / 已是空数组 / 非数组的行一律不碰（不替业务校验兜底）")
    void skipsRowsWithoutMembersArray() throws Exception {
        exec("INSERT INTO plan_template (template_key, template_name, version, structure,"
            + " created_by, updated_by) VALUES"
            + " ('no_key', '缺键', 1, '{\"tasks\":[]}'::jsonb, 9, 9),"
            + " ('empty_arr', '已空', 1, '{\"tasks\":[],\"members\":[]}'::jsonb, 9, 9),"
            + " ('not_arr', '非数组', 1, '{\"tasks\":[],\"members\":null}'::jsonb, 9, 9)");

        assertThat(run()).as("三行都不该命中").isEqualTo(0);

        assertThat(text("SELECT structure::text FROM plan_template"
            + " WHERE template_key = 'no_key'")).isEqualTo("{\"tasks\": []}");
        assertThat(text("SELECT structure->'members' FROM plan_template"
            + " WHERE template_key = 'empty_arr'")).isEqualTo("[]");
        assertThat(text("SELECT jsonb_typeof(structure->'members') FROM plan_template"
            + " WHERE template_key = 'not_arr'")).isEqualTo("null");
    }

    @Test
    @DisplayName("脚本不碰审计列：updated_at / updated_by 保持原值")
    void keepsAuditColumns() throws Exception {
        exec("INSERT INTO plan_template (template_key, template_name, version, structure,"
            + " created_by, updated_by, updated_at) VALUES ('audit_key', '审计', 1,"
            + " '{\"tasks\":[],\"members\":[{\"userId\":1,\"role\":\"OWNER\"}]}'::jsonb,"
            + " 9, 77, '2026-12-20T00:00:00Z')");

        assertThat(run()).isEqualTo(1);

        assertThat(text("SELECT updated_by FROM plan_template"
            + " WHERE template_key = 'audit_key'")).isEqualTo("77");
        assertThat(text("SELECT to_char(updated_at AT TIME ZONE 'UTC',"
            + " 'YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"') FROM plan_template"
            + " WHERE template_key = 'audit_key'")).isEqualTo("2026-12-20T00:00:00Z");
    }

    // ------------------------------------------------------------------ 夹具

    /** 执行迁移脚本本身，返回 UPDATE 影响行数。 */
    private static int run() throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
            Statement st = c.createStatement()) {
            return st.executeUpdate(sql);
        }
    }

    private static void exec(String s) throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
            Statement st = c.createStatement()) {
            st.execute(s);
        }
    }

    private static String text(String q) throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
            Statement st = c.createStatement();
            ResultSet rs = st.executeQuery(q)) {
            assertThat(rs.next()).as("查询无行：" + q).isTrue();
            return rs.getString(1);
        }
    }
}
