package com.bank.cutplan.infrastructure.meta.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.infrastructure.support.PostgresTestSupport;
import com.bank.cutplan.meta.domain.model.CustomField;
import com.bank.cutplan.meta.domain.model.CustomFieldType;
import com.bank.cutplan.meta.domain.model.CustomFieldValidation;
import com.bank.cutplan.meta.domain.repository.CustomFieldRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.math.BigDecimal;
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
 * 自定义字段仓储集成测试（S-18b），跑真实 PostgreSQL。
 *
 * <p>要验的只有真库才能确认：迁移后 ENUM 真能落进去、ck_field_type 仍拦脏类型、
 * validation jsonb 与 is_required 列的口径一致、软删后同键可重建（部分唯一索引）。
 */
class CustomFieldRepositoryIT {

    private static final String URL = PostgresTestSupport.url();
    private static final String USER = PostgresTestSupport.username();
    private static final String PASSWORD = PostgresTestSupport.password();
    private static final long PLAN_ID = 1024L;

    private static SqlSessionFactory factory;

    private SqlSession session;
    private CustomFieldRepository repo;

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
        cfg.addMapper(CustomFieldMapper.class);
        factory = new SqlSessionFactoryBuilder().build(cfg);
    }

    @BeforeEach
    void setUp() throws Exception {
        exec("DELETE FROM meta_custom_field");
        session = factory.openSession(true);
        repo = new MyBatisCustomFieldRepository(session.getMapper(CustomFieldMapper.class));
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

    private static void rawInsert(String fieldKey, String fieldType, String isRequired,
                                  String validation) throws Exception {
        exec("INSERT INTO meta_custom_field (field_key, field_name, field_type, field_scope,"
            + " plan_id, is_required, validation, sort_no, created_by, updated_by) VALUES ('"
            + fieldKey + "', '手工字段', '" + fieldType + "', 'PLAN', " + PLAN_ID + ", "
            + isRequired + ", " + validation + ", 0, 1, 1)");
    }

    @Test
    @DisplayName("ENUM 字段插入成功（迁移放开约束），主键回填且选项/必填原样取回")
    void insertEnumRoundTrip() {
        CustomFieldValidation validation = new CustomFieldValidation(true, null, null, null,
            null, null, List.of("在建", "投产", "回退"));
        CustomField inserted = repo.insert(
            new CustomField(null, PLAN_ID, "stage_kind", "阶段类型", CustomFieldType.ENUM,
                validation, 3), 77L);

        assertThat(inserted.id()).isNotNull();
        CustomField read = repo.findById(inserted.id()).orElseThrow();
        assertThat(read.fieldType()).isEqualTo(CustomFieldType.ENUM);
        assertThat(read.sortNo()).isEqualTo(3);
        assertThat(read.validation().required()).isTrue();
        assertThat(read.validation().options()).containsExactly("在建", "投产", "回退");
        assertThat(read.fieldName()).isEqualTo("阶段类型");
    }

    @Test
    @DisplayName("交叉校验全部约束往返：长度/范围/正则/必填都不丢")
    void insertFullConstraintsRoundTrip() {
        CustomFieldValidation validation = new CustomFieldValidation(true, 2, 30, "^[A-Z]+",
            new BigDecimal("1.50"), new BigDecimal("99.25"), List.of());
        CustomField read = repo.findById(
            repo.insert(new CustomField(null, PLAN_ID, "batch_no", "批次号",
                CustomFieldType.TEXT, validation, 0), 1L).id()).orElseThrow();

        assertThat(read.validation().minLength()).isEqualTo(2);
        assertThat(read.validation().maxLength()).isEqualTo(30);
        assertThat(read.validation().pattern()).isEqualTo("^[A-Z]+");
        assertThat(read.validation().minimum()).isEqualByComparingTo("1.50");
        assertThat(read.validation().maximum()).isEqualByComparingTo("99.25");
        assertThat(read.validation().options()).isEmpty();
    }

    @Test
    @DisplayName("ck_field_type 仍拦脏类型：不是把约束删掉了事")
    void dirtyFieldTypeRejected() {
        assertThatThrownBy(() -> rawInsert("bad_type", "BOGUS", "false", "NULL"))
            .isInstanceOf(java.sql.SQLException.class)
            .hasMessageContaining("ck_field_type");
    }

    @Test
    @DisplayName("jsonb 未知关键字被忽略；required 以 is_required 列为准")
    void unknownKeywordIgnoredAndRequiredFromColumn() throws Exception {
        rawInsert("email_like", "TEXT", "true",
            "'{\"minLength\":5,\"format\":\"email\",\"required\":false}'::jsonb");

        CustomField read = repo.findByPlanAndKey(PLAN_ID, "email_like").orElseThrow();
        assertThat(read.validation().required()).isTrue();
        assertThat(read.validation().minLength()).isEqualTo(5);
        assertThat(read.validation().maxLength()).isNull();
    }

    @Test
    @DisplayName("validation 为 NULL 时退化为「无约束」，必填仍取列值")
    void nullValidationFallsBackToNone() throws Exception {
        rawInsert("plain", "DATE", "false", "NULL");

        CustomField read = repo.findByPlanAndKey(PLAN_ID, "plain").orElseThrow();
        assertThat(read.validation()).isEqualTo(CustomFieldValidation.NONE);
    }

    @Test
    @DisplayName("validation 不是 JSON 对象立即报 E30505，不静默放行")
    void invalidValidationJsonRejected() throws Exception {
        rawInsert("broken", "TEXT", "false", "'\"oops\"'::jsonb");

        assertThatThrownBy(() -> repo.findByPlanAndKey(PLAN_ID, "broken"))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30505));
    }

    @Test
    @DisplayName("软删后不可见、同键可重建（部分唯一索引）；重复软删返回 0")
    void softDeleteThenRecreateSameKey() {
        CustomField first = repo.insert(new CustomField(null, PLAN_ID, "stage_kind", "阶段类型",
            CustomFieldType.TEXT, CustomFieldValidation.NONE, 0), 1L);

        assertThat(repo.softDelete(first.id(), 9L)).isEqualTo(1);
        assertThat(repo.softDelete(first.id(), 9L)).isEqualTo(0);
        assertThat(repo.findById(first.id())).isEmpty();
        assertThat(repo.listByPlan(PLAN_ID)).isEmpty();
        assertThat(repo.findByPlanAndKey(PLAN_ID, "stage_kind")).isEmpty();

        CustomField second = repo.insert(new CustomField(null, PLAN_ID, "stage_kind", "阶段类型",
            CustomFieldType.TEXT, CustomFieldValidation.NONE, 0), 1L);
        assertThat(second.id()).isNotEqualTo(first.id());
        assertThat(repo.listByPlan(PLAN_ID)).hasSize(1);
    }

    @Test
    @DisplayName("未软删的重复键仍被唯一索引拦住（约束没被整体删掉）")
    void duplicateAliveKeyRejected() {
        repo.insert(new CustomField(null, PLAN_ID, "dup_key", "重复键", CustomFieldType.TEXT,
            CustomFieldValidation.NONE, 0), 1L);

        assertThatThrownBy(() -> repo.insert(new CustomField(null, PLAN_ID, "dup_key", "重复键",
            CustomFieldType.TEXT, CustomFieldValidation.NONE, 0), 1L))
            .isInstanceOf(PersistenceException.class);
    }

    @Test
    @DisplayName("列表按 sort_no 升序，FORMULA 行不出现也不抛 E30505")
    void listFiltersFormulaAndOrdersBySortNo() throws Exception {
        rawInsert("formula_col", "FORMULA", "false", "NULL");
        repo.insert(new CustomField(null, PLAN_ID, "b_key", "B", CustomFieldType.TEXT,
            CustomFieldValidation.NONE, 2), 1L);
        repo.insert(new CustomField(null, PLAN_ID, "a_key", "A", CustomFieldType.NUMBER,
            CustomFieldValidation.NONE, 1), 1L);

        List<CustomField> fields = repo.listByPlan(PLAN_ID);
        assertThat(fields).extracting(CustomField::fieldKey).containsExactly("a_key", "b_key");
        assertThat(repo.findByPlanAndKey(PLAN_ID, "formula_col")).isEmpty();
    }

    @Test
    @DisplayName("planId 为空拒绝落库（本阶段只落计划级定义）")
    void nullPlanIdRejected() {
        assertThatThrownBy(() -> repo.insert(new CustomField(null, null, "global_key", "全局列",
            CustomFieldType.TEXT, CustomFieldValidation.NONE, 0), 1L))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30505));
    }
}