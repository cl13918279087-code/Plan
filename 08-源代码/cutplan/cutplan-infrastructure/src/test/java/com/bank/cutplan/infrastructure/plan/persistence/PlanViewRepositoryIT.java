package com.bank.cutplan.infrastructure.plan.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.infrastructure.support.PostgresTestSupport;
import com.bank.cutplan.plan.domain.PlanView;
import com.bank.cutplan.plan.domain.repository.PlanViewRepository;
import com.bank.cutplan.shared.BusinessException;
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
 * 我的视图仓储集成测试（S-30c），跑真实 PostgreSQL。
 *
 * <p>只有真库才验得出的四件事：jsonb 写读往返（中文/嵌套/空对象）、
 * 未删行同名唯一但软删后可重建、update/delete 的 owner_id 限定真能挡住越权、
 * ck_plan_view_criteria 真能拦非对象条件。
 */
class PlanViewRepositoryIT {

    private static final String URL = PostgresTestSupport.url();
    private static final String USER = PostgresTestSupport.username();
    private static final String PASSWORD = PostgresTestSupport.password();

    private static SqlSessionFactory factory;

    private SqlSession session;
    private PlanViewRepository repo;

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
        cfg.addMapper(PlanViewMapper.class);
        factory = new SqlSessionFactoryBuilder().build(cfg);
    }

    @BeforeEach
    void setUp() throws Exception {
        exec("DELETE FROM plan_view");
        session = factory.openSession(true);
        repo = new MyBatisPlanViewRepository(session.getMapper(PlanViewMapper.class));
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

    @Test
    @DisplayName("jsonb 往返：中文名、嵌套条件、空对象原样取回")
    void jsonbRoundTrip() {
        repo.insert(PlanView.create(1L, 7L, "本周必须完成的", "{\"status\":\"DOING\"}"), 7L);
        repo.insert(PlanView.create(1L, 7L, "空条件", "{}"), 7L);
        repo.insert(PlanView.create(1L, 7L, "嵌套",
            "{\"filter\":{\"keyword\":\"支付\",\"timeRange\":\"dueThisWeek\"},\"v\":1}"), 7L);

        List<PlanView> views = repo.listByOwner(1L, 7L);
        assertThat(views).extracting(PlanView::name)
            .containsExactly("嵌套", "本周必须完成的", "空条件");
        // PG 会把 jsonb 键重排（按长度再字典序），断言必须按解析后比较而不是比字符串
        assertThat(views.get(0).criteria()).contains("\"keyword\": \"支付\"").contains("\"v\": 1");
        assertThat(views.get(2).criteria()).isEqualTo("{}");
    }

    @Test
    @DisplayName("可见性：只返回本人的视图，别人的一条都看不到")
    void listIsScopedToOwner() {
        repo.insert(PlanView.create(1L, 7L, "我的", "{}"), 7L);
        repo.insert(PlanView.create(1L, 8L, "他的", "{}"), 8L);

        assertThat(repo.listByOwner(1L, 7L)).extracting(PlanView::name).containsExactly("我的");
        assertThat(repo.listByOwner(1L, 8L)).extracting(PlanView::name).containsExactly("他的");
        // 同一个人在不同计划下的同名视图互不影响
        assertThat(repo.listByOwner(2L, 7L)).isEmpty();
    }

    @Test
    @DisplayName("同名唯一：未删行撞名抛唯一约束，软删后可同名重建")
    void nameUniqueButReusableAfterDelete() throws Exception {
        PlanView v = repo.insert(PlanView.create(1L, 7L, "常用", "{}"), 7L);
        assertThatThrownBy(() -> repo.insert(PlanView.create(1L, 7L, "常用", "{}"), 7L))
            .isInstanceOf(PersistenceException.class);

        assertThat(repo.softDelete(v.id(), 7L, 7L)).isEqualTo(1);
        PlanView again = repo.insert(PlanView.create(1L, 7L, "常用", "{\"lockedOnly\":true}"), 7L);
        assertThat(again.id()).isNotEqualTo(v.id());
        assertThat(repo.listByOwner(1L, 7L)).hasSize(1);
    }

    @Test
    @DisplayName("owner_id 限定：别人改不了也删不掉我的视图（影响 0 行、内容不变）")
    void updateAndDeleteAreOwnerScoped() {
        PlanView mine = repo.insert(PlanView.create(1L, 7L, "我的", "{\"a\":1}"), 7L);

        assertThat(repo.updateCriteria(mine.id(), 8L, "{\"a\":2}", 8L)).isZero();
        assertThat(repo.softDelete(mine.id(), 8L, 8L)).isZero();
        assertThat(repo.listByOwner(1L, 7L)).singleElement()
            .extracting(PlanView::criteria).asString().contains("\"a\": 1");

        assertThat(repo.updateCriteria(mine.id(), 7L, "{\"a\":3}", 7L)).isEqualTo(1);
        assertThat(repo.listByOwner(1L, 7L)).singleElement()
            .extracting(PlanView::criteria).asString().contains("\"a\": 3");
    }

    @Test
    @DisplayName("覆盖保存按同名查到原行（再用 id 更新，不会插出第二条）")
    void findByOwnerAndName() {
        PlanView v = repo.insert(PlanView.create(1L, 7L, "常用", "{}"), 7L);
        assertThat(repo.findByOwnerAndName(1L, 7L, "常用")).get()
            .extracting(PlanView::id).isEqualTo(v.id());
        assertThat(repo.findByOwnerAndName(1L, 8L, "常用")).isEmpty();
        assertThat(repo.findByOwnerAndName(1L, 7L, "不存在")).isEmpty();
    }

    @Test
    @DisplayName("ck_plan_view_criteria 真能拦非对象：领域层放过的坏 JSON 到库上也进不去")
    void criteriaMustBeJsonObject() {
        // 领域层只做首尾花括号粗筛，这里绕过它直接写库，验约束确实存在
        PlanViewMapper mapper = session.getMapper(PlanViewMapper.class);
        PlanViewMapper.PlanViewRow row = new PlanViewMapper.PlanViewRow();
        row.planId = 1L;
        row.ownerId = 7L;
        row.viewName = "坏的";
        row.criteria = "[]";
        assertThatThrownBy(() -> mapper.insert(row, 7L)).isInstanceOf(PersistenceException.class);
        // 字段为 NULL 同样被 NOT NULL 拦住
        PlanViewMapper.PlanViewRow nullRow = new PlanViewMapper.PlanViewRow();
        nullRow.planId = 1L;
        nullRow.ownerId = 7L;
        nullRow.viewName = "缺条件";
        assertThatThrownBy(() -> mapper.insert(nullRow, 7L))
            .isInstanceOf(PersistenceException.class);
    }

    @Test
    @DisplayName("领域层拒绝：空名/超长名/非对象条件一律 E10001，不落库")
    void domainRejectsBadInput() {
        assertThatThrownBy(() -> PlanView.create(1L, 7L, "  ", "{}"))
            .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> PlanView.create(1L, 7L, "x".repeat(101), "{}"))
            .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> PlanView.create(1L, 7L, "名", null))
            .isInstanceOf(BusinessException.class);
        assertThat(repo.listByOwner(1L, 7L)).isEmpty();
    }
}