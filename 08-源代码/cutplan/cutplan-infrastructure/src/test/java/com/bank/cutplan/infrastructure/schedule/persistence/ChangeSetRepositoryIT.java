package com.bank.cutplan.infrastructure.schedule.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.schedule.domain.model.ChangeField;
import com.bank.cutplan.schedule.domain.model.ChangeItem;
import com.bank.cutplan.schedule.domain.model.ChangeSet;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.ChangeCause;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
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
 * 变更集仓储集成测试（T-S2-08），跑真实 PostgreSQL。
 *
 * <p>要验的是三件只有真库才能确认的事：
 * 主表插入后主键能回填到明细、{@code uk_change_undone} 拦得住重复撤销、
 * 撤销栈查询真的跳过已撤销与撤销自身。
 */
class ChangeSetRepositoryIT {

    private static final String URL = com.bank.cutplan.infrastructure.support.PostgresTestSupport.url();
    private static final String USER = com.bank.cutplan.infrastructure.support.PostgresTestSupport.username();
    private static final String PASSWORD = com.bank.cutplan.infrastructure.support.PostgresTestSupport.password();

    private static SqlSessionFactory factory;

    private SqlSession session;
    private MyBatisChangeSetRepository repo;
    private long t1;
    private long t2;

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
        try (InputStream in = ChangeSetRepositoryIT.class.getClassLoader()
            .getResourceAsStream("mapper/TaskMapper.xml")) {
            new XMLMapperBuilder(in, cfg, "mapper/TaskMapper.xml", cfg.getSqlFragments()).parse();
        } catch (Exception e) {
            throw new IllegalStateException("TaskMapper.xml 加载失败", e);
        }
        cfg.addMapper(ChangeSetMapper.class);
        factory = new SqlSessionFactoryBuilder().build(cfg);
    }

    @BeforeEach
    void setUp() throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("TRUNCATE task CASCADE");
            st.execute("DELETE FROM sch_change_item");
            st.execute("DELETE FROM sch_change_set");
            st.execute("DELETE FROM plan_calendar");
            st.execute("DELETE FROM plan_member");
            st.execute("DELETE FROM plan");
            st.execute("INSERT INTO plan (id, plan_code, plan_name, batch_no,"
                + " cutover_start, cutover_finish, calendar_id, status, created_by, updated_by)"
                + " VALUES (1, 'P-CHG', '变更集测试计划', 'B-1',"
                + " '2026-12-13T00:00:00Z', '2026-12-14T00:00:00Z', 1, 'DRAFT', 0, 0)");
            st.execute("INSERT INTO task (task_id, plan_id, wbs_code, sort_no, level, name,"
                + " duration_minutes, created_by, updated_by) VALUES"
                + " ('000001', 1, '1', 1, 1, '任务1', 60, 0, 0),"
                + " ('000002', 1, '2', 2, 1, '任务2', 60, 0, 0)");
            try (java.sql.ResultSet rs = st.executeQuery(
                "SELECT id FROM task ORDER BY wbs_code")) {
                rs.next();
                t1 = rs.getLong(1);
                rs.next();
                t2 = rs.getLong(1);
            }
        }
        session = factory.openSession(true);
        repo = new MyBatisChangeSetRepository(session.getMapper(ChangeSetMapper.class));
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.close();
        }
    }

    private ChangeSet sampleSet(ChangeCause cause) {
        return ChangeSet.record(1L, cause, null, 9L, List.of(
            ChangeItem.ofTime(t1, ChangeField.PLAN_START,
                Instant.parse("2026-12-13T01:00:00Z"), Instant.parse("2026-12-13T02:00:00Z"), 2),
            ChangeItem.ofTime(t1, ChangeField.PLAN_FINISH,
                Instant.parse("2026-12-13T02:00:00Z"), Instant.parse("2026-12-13T03:00:00Z"), 2),
            ChangeItem.ofDuration(t2, Duration.ofMinutes(60), Duration.ofMinutes(120), 1)));
    }

    @Test
    @DisplayName("保存：主键回填到主表与明细，itemCount 与明细条数一致")
    void saveBackfillsIdentity() {
        ChangeSet set = sampleSet(ChangeCause.MANUAL);

        repo.save(set);

        assertThat(set.id()).isNotNull();
        ChangeSet loaded = repo.findById(set.id()).orElseThrow();
        assertThat(loaded.itemCount()).isEqualTo(3);
        assertThat(loaded.items()).hasSize(3);
        assertThat(loaded.items()).extracting(ChangeItem::changeSetId).containsOnly(set.id());
        assertThat(loaded.cause()).isEqualTo(ChangeCause.MANUAL);
        assertThat(loaded.operatorId()).isEqualTo(9L);
        assertThat(loaded.createdAt()).isNotNull();
    }

    @Test
    @DisplayName("读回：字段枚举、新旧值与版本保真，明细按写入顺序")
    void roundTripKeepsDetails() {
        ChangeSet set = sampleSet(ChangeCause.CASCADE);
        repo.save(set);

        ChangeSet loaded = repo.findById(set.id()).orElseThrow();

        assertThat(loaded.items()).extracting(ChangeItem::field).containsExactly(
            ChangeField.PLAN_START, ChangeField.PLAN_FINISH, ChangeField.DURATION_MINUTES);
        assertThat(loaded.items().get(2).beforeValue()).isEqualTo("60");
        assertThat(loaded.items().get(2).afterValue()).isEqualTo("120");
        assertThat(loaded.items().get(0).afterVersion()).isEqualTo(2);
        assertThat(loaded.summary()).isEqualTo("CASCADE：2 个任务、3 项变更");
    }

    @Test
    @DisplayName("撤销栈：已撤销的与撤销自身都不算栈顶")
    void undoableTopSkipsUndoneAndUndo() {
        ChangeSet first = sampleSet(ChangeCause.MANUAL);
        repo.save(first);
        ChangeSet undo = ChangeSet.reversal(first, 9L, Map.of(t1, 3, t2, 2));
        repo.save(undo);
        repo.markUndone(first.id(), undo.id());

        // 撤销自身（cause=UNDO）不入栈，first 已撤销 → 无栈顶
        assertThat(repo.findUndoableTop(1L)).isEmpty();

        ChangeSet later = sampleSet(ChangeCause.CONSTRAINT);
        repo.save(later);
        assertThat(repo.findUndoableTop(1L).orElseThrow().id()).isEqualTo(later.id());
    }

    @Test
    @DisplayName("重复撤销被 uk_change_undone 拦截并翻译为 E30401")
    void doubleUndoIsRejected() {
        ChangeSet first = sampleSet(ChangeCause.MANUAL);
        repo.save(first);
        ChangeSet undo1 = ChangeSet.reversal(first, 9L, Map.of(t1, 3, t2, 2));
        repo.save(undo1);
        repo.markUndone(first.id(), undo1.id());

        ChangeSet undo2 = ChangeSet.reversal(first, 9L, Map.of(t1, 4, t2, 3));
        repo.save(undo2);

        assertThatThrownBy(() -> repo.markUndone(first.id(), undo2.id()))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30401);
    }

    @Test
    @DisplayName("撤销令牌被复用到另一个变更集：真库 23505 也被翻译为 E30401，不是冒泡成 500")
    void undoTokenReusedOnAnotherChangeIsTranslated() {
        // 前面的 doubleUndo 走的是「更新 0 行」那条路（WHERE undone_by IS NULL 拦住了）；
        // 这里绕过它：另一个变更集的 undone_by 还是 NULL，会真的去写库，
        // 撞上 uk_change_undone 的唯一冲突。翻译漏了这一路，用户看到的就是 500 而不是「已撤销」。
        ChangeSet first = sampleSet(ChangeCause.MANUAL);
        repo.save(first);
        ChangeSet second = sampleSet(ChangeCause.CASCADE);
        repo.save(second);

        ChangeSet undo = ChangeSet.reversal(first, 9L, Map.of(t1, 3, t2, 2));
        repo.save(undo);
        repo.markUndone(first.id(), undo.id());

        assertThatThrownBy(() -> repo.markUndone(second.id(), undo.id()))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30401));

        // 冲突失败后 second 不能被写成「已撤销」
        assertThat(repo.findById(second.id()).orElseThrow().isUndone()).isFalse();
    }

    @Test
    @DisplayName("撤销一个不存在的变更集：报 E10001「不存在」，不能笼统说「已撤销」")
    void markUndoneUnknownId() {
        // 这两种情况在 SQL 层都是「更新 0 行」，必须靠再查一次区分：
        // 撤销令牌可以重放，用户看到的提示若反过来，会以为自己的操作被撤销过了
        assertThatThrownBy(() -> repo.markUndone(999_999L, 1L))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> {
                BusinessException be = (BusinessException) e;
                assertThat(be.code()).isEqualTo(ErrorCode.E10001);
                assertThat(be.renderMessage()).contains("不存在");
            });
    }

    @Test
    @DisplayName("撤销栈上限 <=0：直接返回空，不查库（深度判定传 0 时不能退化成全表）")
    void recentOriginalsWithNonPositiveLimit() {
        repo.save(sampleSet(ChangeCause.MANUAL));

        assertThat(repo.findRecentOriginals(1L, 0)).isEmpty();
        assertThat(repo.findRecentOriginals(1L, -1)).isEmpty();
    }

    @Test
    @DisplayName("按主键/栈顶查不到：返回空 Optional 而不是 null")
    void missingLookups() {
        assertThat(repo.findById(999_999L)).isEmpty();
        assertThat(repo.findUndoableTop(999_999L)).isEmpty();
    }

    @Test
    @DisplayName("变更条数：可按变更集统计「之后还有几次改动」")
    void countAfterWorks() {
        ChangeSet a = sampleSet(ChangeCause.MANUAL);
        repo.save(a);
        repo.save(sampleSet(ChangeCause.CASCADE));
        repo.save(sampleSet(ChangeCause.CONSTRAINT));

        assertThat(repo.countAfter(1L, a.id())).isEqualTo(2);
        assertThat(repo.countAfter(1L, a.id() + 2)).isZero();
    }

    @Test
    @DisplayName("最近变更集：按时间倒序返回，供审计列表使用")
    void findRecentOrdersDesc() {
        repo.save(sampleSet(ChangeCause.MANUAL));
        ChangeSet latest = sampleSet(ChangeCause.CONSTRAINT);
        repo.save(latest);

        List<ChangeSet> recent = repo.findRecent(1L, 10);

        assertThat(recent).hasSize(2);
        assertThat(recent.get(0).id()).isEqualTo(latest.id());
        assertThat(recent.get(0).items()).isEmpty();
    }

    @Test
    @DisplayName("原始变更集：排除撤销自身，按时间升序（撤销栈的深度判定要用）")
    void recentOriginalsAreAscendingAndExcludeUndo() {
        ChangeSet first = sampleSet(ChangeCause.MANUAL);
        repo.save(first);
        ChangeSet second = sampleSet(ChangeCause.CASCADE);
        repo.save(second);
        ChangeSet undo = ChangeSet.reversal(first, 9L, Map.of(t1, 3, t2, 2));
        repo.save(undo);

        List<ChangeSet> originals = repo.findRecentOriginals(1L, 10);

        assertThat(originals).hasSize(2);
        assertThat(originals.get(0).id()).isEqualTo(first.id());
        assertThat(originals.get(1).id()).isEqualTo(second.id());
        assertThat(originals).noneMatch(ChangeSet::isUndo);
    }

    @Test
    @DisplayName("原始变更集：条数超出上限时只保留最近的几个")
    void recentOriginalsRespectLimit() {
        repo.save(sampleSet(ChangeCause.MANUAL));
        repo.save(sampleSet(ChangeCause.CASCADE));
        ChangeSet third = sampleSet(ChangeCause.CONSTRAINT);
        repo.save(third);

        List<ChangeSet> originals = repo.findRecentOriginals(1L, 2);

        assertThat(originals).hasSize(2);
        assertThat(originals.get(1).id()).isEqualTo(third.id());
    }
}
