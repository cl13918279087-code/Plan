package com.bank.cutplan.infrastructure.formula.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.formula.domain.model.AggregationFunction;
import com.bank.cutplan.formula.domain.model.FormulaColumn;
import com.bank.cutplan.formula.domain.model.SummaryRule;
import com.bank.cutplan.infrastructure.support.PostgresTestSupport;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 公式列仓储集成测试（T-S5-02），跑真实 PostgreSQL（Testcontainers）。
 *
 * <p>这里验的是**只有真库才露出来的**三类问题：
 * <ol>
 *   <li>{@code UNIQUE (plan_id, field_key)} 与软删的关系——软删的行仍占着键，
 *       所以「全删再全插」会直接撞唯一约束，实现必须按键原地更新；</li>
 *   <li>原地更新要保住 {@code id}：前端正在展示的列不能因为保存一次就换了身份；</li>
 *   <li>版本只在表达式或精度变化时才 +1——只改标题就 +1 会让全部公式缓存失效。</li>
 * </ol>
 */
class FormulaColumnRepositoryIT {

    private static final long PLAN_ID = 1L;
    private static final long OPERATOR = 1001L;

    private static SqlSessionFactory factory;

    private SqlSession session;
    private MyBatisFormulaColumnRepository repo;

    @BeforeAll
    static void initSchema() {
        PostgresTestSupport.migrate();
        UnpooledDataSource ds = new UnpooledDataSource("org.postgresql.Driver",
            PostgresTestSupport.url(), PostgresTestSupport.username(),
            PostgresTestSupport.password());
        Configuration cfg = new Configuration(
            new Environment("it", new JdbcTransactionFactory(), ds));
        cfg.addMapper(FormulaColumnMapper.class);
        factory = new SqlSessionFactoryBuilder().build(cfg);
    }

    @BeforeEach
    void setUp() throws Exception {
        try (Connection c = DriverManager.getConnection(PostgresTestSupport.url(),
            PostgresTestSupport.username(), PostgresTestSupport.password());
             Statement st = c.createStatement()) {
            st.execute("TRUNCATE TABLE meta_custom_field RESTART IDENTITY CASCADE");
            st.execute("TRUNCATE TABLE plan RESTART IDENTITY CASCADE");
            st.execute("INSERT INTO plan (id, plan_code, plan_name, batch_no, cutover_start,"
                + " cutover_finish, calendar_id, status, plan_version, created_by, updated_by)"
                + " VALUES (" + PLAN_ID + ", 'P-1', '第一批', 'B-1', '2026-12-20T00:00:00Z',"
                + " '2026-12-21T00:00:00Z', 1, 'DRAFT', 0, 0, 0) ON CONFLICT DO NOTHING");
        }
        session = factory.openSession(true);
        repo = new MyBatisFormulaColumnRepository(session.getMapper(FormulaColumnMapper.class));
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.close();
        }
    }

    private static FormulaColumn column(String key, String name, String expr, int decimals,
                                        int sortNo) {
        return new FormulaColumn(null, PLAN_ID, key, name, expr, decimals, sortNo, 1, null, null);
    }

    @Test
    @DisplayName("新增：版本从 1 起，按 sort_no 排序返回")
    void insertsWithVersionOne() {
        repo.replaceFormulaColumns(PLAN_ID, List.of(
            column("total_a", "合计A", "a+b", 0, 1),
            column("total_b", "合计B", "a*b", 2, 2)), OPERATOR);

        List<FormulaColumn> saved = repo.findFormulaColumns(PLAN_ID);

        assertThat(saved).extracting(FormulaColumn::fieldKey).containsExactly("total_a", "total_b");
        assertThat(saved).allMatch(c -> c.formulaVersion() == 1);
        assertThat(saved.get(1).decimals()).isEqualTo(2);
    }

    @Test
    @DisplayName("只改标题：id 与版本都不变（版本一变全部公式缓存失效）")
    void renameKeepsIdAndVersion() {
        repo.replaceFormulaColumns(PLAN_ID, List.of(column("total", "原标题", "a+b", 0, 1)), OPERATOR);
        FormulaColumn before = repo.findFormulaColumns(PLAN_ID).get(0);

        repo.replaceFormulaColumns(PLAN_ID, List.of(
            new FormulaColumn(null, PLAN_ID, "total", "新标题", "a+b", 0, 1, 1, null, null)), OPERATOR);
        FormulaColumn after = repo.findFormulaColumns(PLAN_ID).get(0);

        assertThat(after.id()).isEqualTo(before.id());
        assertThat(after.fieldName()).isEqualTo("新标题");
        assertThat(after.formulaVersion()).isEqualTo(before.formulaVersion());
    }

    @Test
    @DisplayName("表达式或精度变化：版本 +1（下游缓存要跟着失效）")
    void expressionChangeBumpsVersion() {
        repo.replaceFormulaColumns(PLAN_ID, List.of(column("total", "合计", "a+b", 0, 1)), OPERATOR);

        repo.replaceFormulaColumns(PLAN_ID, List.of(
            new FormulaColumn(null, PLAN_ID, "total", "合计", "a-b", 0, 1, 1, null, null)), OPERATOR);
        assertThat(repo.findFormulaColumns(PLAN_ID).get(0).formulaVersion()).isEqualTo(2);

        // 只改小数位也算「表达式语义变了」（DDL 限制 decimals 0..2）
        repo.replaceFormulaColumns(PLAN_ID, List.of(
            new FormulaColumn(null, PLAN_ID, "total", "合计", "a-b", 2, 1, 2, null, null)), OPERATOR);
        assertThat(repo.findFormulaColumns(PLAN_ID).get(0).formulaVersion()).isEqualTo(3);
    }

    @Test
    @DisplayName("键被移除：软删而不是物理删；**再次加回同一个键要能成功**（软删行仍占着唯一键）")
    void removedKeyIsSoftDeletedThenRevived() {
        repo.replaceFormulaColumns(PLAN_ID, List.of(
            column("keep", "保留", "a", 0, 1),
            column("drop", "删除", "b", 0, 2)), OPERATOR);

        repo.replaceFormulaColumns(PLAN_ID, List.of(column("keep", "保留", "a", 0, 1)), OPERATOR);
        assertThat(repo.findFormulaColumns(PLAN_ID)).extracting(FormulaColumn::fieldKey)
            .containsExactly("keep");

        // 用户删掉一列又加回来，是很常见的操作：软删的行仍占着 (plan_id, field_key)，
        // 所以这里必须走「复活」而不是「插新行」，否则直接撞唯一约束 —— 曾因此报 500（L-72）
        repo.replaceFormulaColumns(PLAN_ID,
            List.of(column("keep", "保留", "a", 0, 1), column("drop", "又回来", "b", 0, 2)),
            OPERATOR);

        List<FormulaColumn> saved = repo.findFormulaColumns(PLAN_ID);
        assertThat(saved).extracting(FormulaColumn::fieldKey).containsExactly("keep", "drop");
        assertThat(saved.get(1).fieldName()).isEqualTo("又回来");
    }

    @Test
    @DisplayName("清空全部列：全部软删，查询返回空")
    void replacesWithEmptyList() {
        repo.replaceFormulaColumns(PLAN_ID, List.of(column("only", "唯一", "a", 0, 1)), OPERATOR);

        repo.replaceFormulaColumns(PLAN_ID, List.of(), OPERATOR);

        assertThat(repo.findFormulaColumns(PLAN_ID)).isEmpty();
    }

    @Test
    @DisplayName("摘要取值规则往返：AGGREGATE/AVG 落库后读回一致，改规则推版本")
    void roundTripsSummaryRuleAndBumpsVersionOnRuleChange() {
        FormulaColumn aggregate = new FormulaColumn(null, PLAN_ID, "total", "合计", "a+b", 2, 1,
            1, SummaryRule.AGGREGATE, AggregationFunction.AVG);

        repo.replaceFormulaColumns(PLAN_ID, List.of(aggregate), OPERATOR);
        FormulaColumn saved = repo.findFormulaColumns(PLAN_ID).get(0);
        assertThat(saved.summaryRule()).isEqualTo(SummaryRule.AGGREGATE);
        assertThat(saved.summaryAggregation()).isEqualTo(AggregationFunction.AVG);
        assertThat(saved.formulaVersion()).isEqualTo(1);

        // 只把规则改回 SELF：表达式没变，但整列结果口径变了，必须 +1 让缓存失效
        FormulaColumn self = new FormulaColumn(null, PLAN_ID, "total", "合计", "a+b", 2, 1,
            1, SummaryRule.SELF, AggregationFunction.AVG);
        repo.replaceFormulaColumns(PLAN_ID, List.of(self), OPERATOR);

        FormulaColumn after = repo.findFormulaColumns(PLAN_ID).get(0);
        assertThat(after.summaryRule()).isEqualTo(SummaryRule.SELF);
        assertThat(after.formulaVersion()).isEqualTo(2);
    }

    @Test
    @DisplayName("迁移缺省值：旧行未写规则时读成 SELF + SUM")
    void legacyRowDefaultsToSelf() throws Exception {
        try (Connection c = DriverManager.getConnection(PostgresTestSupport.url(),
            PostgresTestSupport.username(), PostgresTestSupport.password());
             Statement st = c.createStatement()) {
            st.execute("INSERT INTO meta_custom_field (plan_id, field_key, field_name,"
                + " field_type, field_scope, formula_expr, decimals, sort_no,"
                + " formula_version, created_by, updated_by)"
                + " VALUES (" + PLAN_ID + ", 'legacy', '存量', 'FORMULA', 'PLAN', 'a+b', 1, 1,"
                + " 3, 0, 0)");
        }

        FormulaColumn legacy = repo.findFormulaColumns(PLAN_ID).get(0);

        assertThat(legacy.summaryRule()).isEqualTo(SummaryRule.SELF);
        assertThat(legacy.summaryAggregation()).isEqualTo(AggregationFunction.SUM);
        assertThat(legacy.formulaVersion()).isEqualTo(3);
    }

    @Test
    @DisplayName("按计划隔离：另一个计划的列不会串进来")
    void isolatesByPlan() {
        long otherPlan = PLAN_ID + 1;
        try (Connection c = DriverManager.getConnection(PostgresTestSupport.url(),
            PostgresTestSupport.username(), PostgresTestSupport.password());
             Statement st = c.createStatement()) {
            st.execute("INSERT INTO plan (id, plan_code, plan_name, batch_no, cutover_start,"
                + " cutover_finish, calendar_id, status, plan_version, created_by, updated_by)"
                + " VALUES (" + otherPlan + ", 'P-2', '第二批', 'B-2', '2026-12-22T00:00:00Z',"
                + " '2026-12-23T00:00:00Z', 1, 'DRAFT', 0, 0, 0) ON CONFLICT DO NOTHING");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }

        repo.replaceFormulaColumns(PLAN_ID, List.of(column("mine", "我的", "a", 0, 1)), OPERATOR);
        repo.replaceFormulaColumns(otherPlan, List.of(column("theirs", "别人的", "b", 0, 1)),
            OPERATOR);

        assertThat(repo.findFormulaColumns(PLAN_ID)).extracting(FormulaColumn::fieldKey)
            .containsExactly("mine");
        assertThat(repo.findFormulaColumns(otherPlan)).extracting(FormulaColumn::fieldKey)
            .containsExactly("theirs");
    }
}