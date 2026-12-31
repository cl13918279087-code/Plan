package com.bank.cutplan.infrastructure.plan.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.infrastructure.support.PostgresTestSupport;
import com.bank.cutplan.plan.domain.PlanTemplate;
import com.bank.cutplan.plan.domain.repository.PlanTemplateRepository;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.exceptions.PersistenceException;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 计划模板仓储集成测试（S-20a），跑真实 PostgreSQL。
 *
 * <p>只有真库才验得出的四件事：jsonb 写读往返（中文/嵌套/空对象）、
 * nextVersion 含软删行取 max（过滤掉已删版本会撞 uk_plan_template_key_version）、
 * 软删后同 (key, version) 仍被唯一约束拦住（版本号不复用）、
 * ck_plan_template_structure 真能拦非对象快照。
 */
class PlanTemplateRepositoryIT {

    private static final String URL = PostgresTestSupport.url();
    private static final String USER = PostgresTestSupport.username();
    private static final String PASSWORD = PostgresTestSupport.password();

    private static SqlSessionFactory factory;

    private SqlSession session;
    private PlanTemplateRepository repo;

    @BeforeAll
    static void initSchema() {
        Flyway.configure()
            .dataSource(URL, USER, PASSWORD)
            .locations("classpath:db/migration")
            .baselineOnMigrate(true)
            .load()
            .migrate();

        UnpooledDataSource ds = new UnpooledDataSource("org.postgresql.Driver", URL, USER, PASSWORD);
        Configuration cfg = new Configuration(
            new Environment("test", new JdbcTransactionFactory(), ds));
        cfg.addMapper(PlanTemplateMapper.class);
        factory = new SqlSessionFactoryBuilder().build(cfg);
    }

    @BeforeEach
    void setUp() throws Exception {
        exec("DELETE FROM plan_template");
        session = factory.openSession(true);
        repo = new MyBatisPlanTemplateRepository(session.getMapper(PlanTemplateMapper.class));
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.close();
        }
    }

    private static void exec(String sql) throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }

    private static PlanTemplate tpl(String key, String name, String structure) {
        return PlanTemplate.create(key, name, structure, null);
    }

    /** 造第 {@code version} 版（领域只提供 create=1 与 nextVersion 递增，测试按同一路径造）。 */
    private static PlanTemplate tplAt(String key, String name, int version, String structure) {
        PlanTemplate t = PlanTemplate.create(key, name, structure, null);
        for (int v = 1; v < version; v++) {
            t = t.nextVersion(name, structure, null);
        }
        return t;
    }

    /** jsonb 会重排键序并加空格：结构快照只能按 JSON 树语义比，不能按文本比。 */
    private static com.fasterxml.jackson.databind.JsonNode json(String text) {
        try {
            return com.bank.cutplan.infrastructure.support.InfrastructureJson.mapper()
                .readTree(text);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("jsonb 往返：中文/嵌套/数组原样取回，主键由库回填")
    void insertRoundTrip() {
        String structure = "{\"tasks\":[{\"name\":\"停机\",\"durationMinutes\":30,"
            + "\"deps\":[{\"predecessor\":\"T-01\",\"lag\":5}]}],\"calendar\":{\"dayMinutes\":1440}}";
        PlanTemplate saved = repo.insert(tpl("std_cutover", "标准割接", structure), 77L);

        assertThat(saved.id()).isNotNull();
        PlanTemplate read = repo.findById(saved.id()).orElseThrow();
        assertThat(read.templateKey()).isEqualTo("std_cutover");
        assertThat(read.templateName()).isEqualTo("标准割接");
        assertThat(read.version()).isEqualTo(1);
        // jsonb 会重排键序并加空格（真库行为）：按语义比，不按文本比
        assertThat(json(read.structure())).isEqualTo(json(structure));
        assertThat(read.remark()).isNull();
    }

    @Test
    @DisplayName("空对象快照合法、备注为空可写（jdbcType 未造成 null 报错）")
    void emptyObjectAndNullRemark() {
        PlanTemplate saved = repo.insert(tpl("empty_tpl", "空模板", "{}"), 1L);

        assertThat(repo.findById(saved.id()).orElseThrow().structure()).isEqualTo("{}");
    }

    @Test
    @DisplayName("按 key+version 取版本、取最新版本、同名同 key 多版本并存互不覆盖")
    void versionLookup() {
        repo.insert(tplAt("std", "标准 V1", 1, "{\"v\":1}"), 1L);
        repo.insert(tplAt("std", "标准 V2", 2, "{\"v\":2}"), 1L);
        repo.insert(tplAt("other", "另一模板", 1, "{\"v\":9}"), 1L);

        assertThat(json(repo.findByKeyAndVersion("std", 1).orElseThrow().structure()))
            .isEqualTo(json("{\"v\":1}"));
        assertThat(repo.findLatest("std").orElseThrow().version()).isEqualTo(2);
        assertThat(repo.findLatest("std").orElseThrow().templateName()).isEqualTo("标准 V2");
        assertThat(repo.findByKeyAndVersion("std", 3)).isEmpty();
        assertThat(repo.findLatest("missing")).isEmpty();
    }

    @Test
    @DisplayName("nextVersion 含软删行取 max：删掉 v2 后下一版是 v3（不会是已被占用的 v2）")
    void nextVersionCountsSoftDeleted() {
        repo.insert(tplAt("std", "V1", 1, "{\"v\":1}"), 1L);
        PlanTemplate v2 = repo.insert(tplAt("std", "V2", 2, "{\"v\":2}"), 1L);
        assertThat(repo.nextVersion("std")).isEqualTo(3);

        assertThat(repo.softDelete(v2.id(), 2L)).isEqualTo(1);
        // 软删后仍数到 2 —— 否则下一版会拿到 2，撞 uk_plan_template_key_version
        assertThat(repo.nextVersion("std")).isEqualTo(3);
        assertThat(repo.findLatest("std").orElseThrow().version()).isEqualTo(1);
        // 未存在的 key 从 1 起
        assertThat(repo.nextVersion("brand_new")).isEqualTo(1);
    }

    @Test
    @DisplayName("软删后同 (key, version) 仍被唯一约束拦住：版本号永不复用")
    void versionNeverReusedAfterSoftDelete() {
        PlanTemplate v1 = repo.insert(tplAt("std", "V1", 1, "{\"v\":1}"), 1L);
        repo.softDelete(v1.id(), 1L);

        assertThatThrownBy(() -> repo.insert(tplAt("std", "又一份 V1", 1, "{\"v\":1}"), 1L))
            .isInstanceOf(PersistenceException.class)
            .hasMessageContaining("uk_plan_template_key_version");
    }

    @Test
    @DisplayName("软删幂等：第二次返回 0，行仍可被 findByKeyAndVersion 之外的方式追溯到（此处只验不再改）")
    void softDeleteIdempotent() {
        PlanTemplate v1 = repo.insert(tpl("std", "V1", "{\"v\":1}"), 1L);

        assertThat(repo.softDelete(v1.id(), 1L)).isEqualTo(1);
        assertThat(repo.softDelete(v1.id(), 1L)).isEqualTo(0);
        assertThat(repo.findById(v1.id())).isEmpty();
    }

    @Test
    @DisplayName("listLatest 每个 key 只回最新未删版本，按 key 升序")
    void listLatestOneRowPerKey() {
        repo.insert(tplAt("b_tpl", "B V1", 1, "{\"v\":1}"), 1L);
        repo.insert(tplAt("b_tpl", "B V2", 2, "{\"v\":2}"), 1L);
        repo.insert(tpl("a_tpl", "A V1", "{\"v\":1}"), 1L);
        PlanTemplate c = repo.insert(tpl("c_tpl", "C V1", "{\"v\":1}"), 1L);
        repo.softDelete(c.id(), 1L);

        List<PlanTemplate> latest = repo.listLatest();
        assertThat(latest).extracting(PlanTemplate::templateKey)
            .containsExactly("a_tpl", "b_tpl");
        assertThat(latest.get(1).version()).isEqualTo(2);
    }

    @Test
    @DisplayName("listByKey 同 key 全部未删版本按新→旧，不混别的 key，软删版不列出（S-79）")
    void listByKeyVersionsDesc() {
        PlanTemplate v1 = repo.insert(tplAt("a_tpl", "A V1", 1, "{\"v\":1}"), 1L);
        PlanTemplate v2 = repo.insert(tplAt("a_tpl", "A V2", 2, "{\"v\":2}"), 1L);
        PlanTemplate v3 = repo.insert(tplAt("a_tpl", "A V3", 3, "{\"v\":3}"), 1L);
        repo.insert(tplAt("b_tpl", "B V1", 1, "{\"v\":1}"), 1L);
        repo.softDelete(v2.id(), 1L);

        List<PlanTemplate> versions = repo.listByKey("a_tpl");

        assertThat(versions).extracting(PlanTemplate::version).containsExactly(3, 1);
        assertThat(versions).extracting(PlanTemplate::id).containsExactly(v3.id(), v1.id());
        assertThat(repo.listByKey("none_tpl")).isEmpty();
    }

    @Test
    @DisplayName("ck_plan_template_structure 真能拦非对象快照（绕过领域层直写库）")
    void checkConstraintRejectsNonObject() throws Exception {
        assertThatThrownBy(() -> exec("INSERT INTO plan_template (template_key, template_name,"
            + " version, structure, created_by, updated_by) VALUES ('raw', '直写', 1,"
            + " CAST('[]' AS jsonb), 1, 1)"))
            .isInstanceOf(java.sql.SQLException.class)
            .hasMessageContaining("ck_plan_template_structure");
    }

    @Test
    @DisplayName("ck_plan_template_key 真能拦非法标识（绕过领域层直写库）")
    void checkConstraintRejectsBadKey() throws Exception {
        assertThatThrownBy(() -> exec("INSERT INTO plan_template (template_key, template_name,"
            + " version, structure, created_by, updated_by) VALUES ('含中文', '直写', 1,"
            + " CAST('{}' AS jsonb), 1, 1)"))
            .isInstanceOf(java.sql.SQLException.class)
            .hasMessageContaining("ck_plan_template_key");
    }
}
