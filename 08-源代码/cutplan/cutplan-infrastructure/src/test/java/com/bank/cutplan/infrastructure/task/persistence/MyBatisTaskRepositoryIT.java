package com.bank.cutplan.infrastructure.task.persistence;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.ConstraintType;
import com.bank.cutplan.task.domain.model.Duration;
import com.bank.cutplan.task.domain.model.DurationUnit;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.repository.ScheduleUpdate;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TaskStatus;
import com.bank.cutplan.task.domain.model.TimeSource;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.WbsUpdate;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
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
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 仓储实现集成测试（T-S1-08），跑真实 PostgreSQL。
 *
 * <p>为什么不用 Testcontainers：本机 Docker daemon 未运行，而「不落真实库的仓储测试」
 * 等于没测 —— 类型映射（timestamptz / bigint[] / 自增回填）和 version 条件更新
 * 只有在真库上才验证得出来。所以直接连本地 {@code cutplan_test}，测试前清表。
 */
class MyBatisTaskRepositoryIT {

    private static final String URL = com.bank.cutplan.infrastructure.support.PostgresTestSupport.url();
    private static final String USER = com.bank.cutplan.infrastructure.support.PostgresTestSupport.username();
    private static final String PASSWORD = com.bank.cutplan.infrastructure.support.PostgresTestSupport.password();

    private static SqlSessionFactory factory;

    private SqlSession session;
    private MyBatisTaskRepository repo;
    private long planId;

    @BeforeAll
    static void initSchema() {
        Flyway.configure()
            .dataSource(URL, USER, PASSWORD)
            .locations("classpath:db/migration")
            .baselineOnMigrate(true)
            .load()
            .migrate();

        org.apache.ibatis.datasource.unpooled.UnpooledDataSource ds =
            new UnpooledDataSource("org.postgresql.Driver", URL, USER, PASSWORD);
        Environment env = new Environment("test", new JdbcTransactionFactory(), ds);
        Configuration cfg = new Configuration(env);
        try (InputStream in = MyBatisTaskRepositoryIT.class.getClassLoader()
            .getResourceAsStream("mapper/TaskMapper.xml")) {
            new XMLMapperBuilder(in, cfg, "mapper/TaskMapper.xml", cfg.getSqlFragments()).parse();
        } catch (Exception e) {
            throw new IllegalStateException("TaskMapper.xml 加载失败", e);
        }
        factory = new SqlSessionFactoryBuilder().build(cfg);
    }

    @BeforeEach
    void setUp() throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("TRUNCATE task CASCADE");
            st.execute("DELETE FROM plan_calendar");
            st.execute("DELETE FROM plan_member");
            st.execute("DELETE FROM plan");
            st.execute("INSERT INTO plan (id, plan_code, plan_name, batch_no,"
                + " cutover_start, cutover_finish, calendar_id, status, created_by, updated_by)"
                + " VALUES (1, 'P-TEST', '集成测试计划', 'B-1',"
                + " '2026-12-13T00:00:00Z', '2026-12-14T00:00:00Z', 1, 'DRAFT', 0, 0)");
        }
        planId = 1L;
        session = factory.openSession();
        repo = new MyBatisTaskRepository(session.getMapper(TaskMapper.class));
    }

    @AfterEach
    void tearDown() {
        // 必须关闭：测试里的 findById 会开一个只读事务，不关就握着 ACCESS SHARE 锁，
        // 下一个用例的 TRUNCATE 会一直等锁，表现为整个构建挂死。
        if (session != null) {
            session.close();
        }
    }

    private Task newTask(String taskNo, Long parentPk, String wbs, int sortNo) {
        return Task.create(planId, TaskId.ofSequence(Long.parseLong(taskNo)),
            "任务" + wbs, parentPk, WbsCode.of(wbs), sortNo);
    }

    @Nested
    @DisplayName("截止日期（需求 4.24，S-14）")
    class Deadline {

        @Test
        @DisplayName("真库往返：新增写入、改期覆盖、清空写 NULL")
        void deadlineRoundTrip() {
            Task t = newTask("41", null, "41", 1);
            Instant d1 = Instant.parse("2026-12-13T20:00:00Z");
            t.changeDeadline(d1);
            Long pk = repo.save(t);
            session.commit();
            assertThat(repo.findById(pk).orElseThrow().deadline()).isEqualTo(d1);

            Task loaded = repo.findById(pk).orElseThrow();
            Instant d2 = Instant.parse("2026-12-13T22:00:00Z");
            loaded.changeDeadline(d2);
            repo.save(loaded);
            session.commit();
            Task again = repo.findById(pk).orElseThrow();
            assertThat(again.deadline()).isEqualTo(d2);
            assertThat(again.constraintType()).as("截止日期不得改写排程约束")
                .isEqualTo(com.bank.cutplan.task.domain.model.ConstraintType.ASAP);

            again.changeDeadline(null);
            repo.save(again);
            session.commit();
            assertThat(repo.findById(pk).orElseThrow().deadline()).isNull();
        }
    }

    @Nested
    @DisplayName("实际时间（需求 4.14.2，S-15a）")
    class ActualTime {

        @Test
        @DisplayName("真库往返：打点写入、修正覆盖、清空写 NULL")
        void actualTimeRoundTrip() {
            Task t = newTask("42", null, "42", 1);
            Instant s1 = Instant.parse("2026-12-26T01:00:00Z");
            Instant f1 = Instant.parse("2026-12-26T03:00:00Z");
            t.recordActualStart(s1);
            Long pk = repo.save(t);
            session.commit();
            Task loaded = repo.findById(pk).orElseThrow();
            assertThat(loaded.actualStart()).isEqualTo(s1);
            assertThat(loaded.actualFinish()).isNull();

            loaded.recordActualFinish(f1);
            repo.save(loaded);
            session.commit();
            Task done = repo.findById(pk).orElseThrow();
            assertThat(done.actualFinish()).isEqualTo(f1);
            assertThat(done.status()).isEqualTo(com.bank.cutplan.task.domain.model.TaskStatus.DONE);

            done.correctActual(null, null, "打点是误触，两处都清掉");
            repo.save(done);
            session.commit();
            Task cleared = repo.findById(pk).orElseThrow();
            assertThat(cleared.actualStart()).isNull();
            assertThat(cleared.actualFinish()).isNull();
        }
    }

    @Nested
    @DisplayName("非活动任务（需求 4.23，S-16a）")
    class ActiveFlag {

        @Test
        @DisplayName("真库往返：停用写 false、激活写回 true")
        void activeRoundTrip() {
            Task t = newTask("43", null, "43", 1);
            t.deactivate();
            Long pk = repo.save(t);
            session.commit();
            assertThat(repo.findById(pk).orElseThrow().active())
                .as("active=false 必须落库，否则停用被静默丢弃").isFalse();

            Task loaded = repo.findById(pk).orElseThrow();
            loaded.activate();
            repo.save(loaded);
            session.commit();
            assertThat(repo.findById(pk).orElseThrow().active()).isTrue();
        }
    }

    @Nested
    @DisplayName("清空计划时间（撤销首次排程，L-81）")
    class ClearSchedule {

        @Test
        @DisplayName("真库写 NULL：时间没了、版本 +1、工期保留")
        void clearsTimeKeepingDuration() {
            Task t = newTask("31", null, "31", 1);
            t.changeDuration(Duration.ofMinutes(45), DurationUnit.MINUTE);
            t.changeTime(TimeRange.of(Instant.parse("2026-12-13T00:00:00Z"),
                Instant.parse("2026-12-13T00:45:00Z")),
                com.bank.cutplan.task.domain.model.ChangeCause.MANUAL, true);
            Long pk = repo.save(t);
            session.commit();
            int version = repo.findById(pk).orElseThrow().version();

            int affected = repo.updateScheduleBatch(
                java.util.List.of(ScheduleUpdate.clearing(pk, version)), 9L);
            session.commit();

            assertThat(affected).isEqualTo(1);
            Task cleared = repo.findById(pk).orElseThrow();
            assertThat(cleared.planTime()).isNull();
            assertThat(cleared.version()).isEqualTo(version + 1);
            // 工期不清：它是用户输入的工作量，不是排程产物
            assertThat(cleared.duration().minutes()).isEqualTo(45);
        }

        @Test
        @DisplayName("版本漂移时一行都不改：返回 0，时间还在")
        void versionDriftWritesNothing() {
            Task t = newTask("32", null, "32", 1);
            t.changeTime(TimeRange.of(Instant.parse("2026-12-13T00:00:00Z"),
                Instant.parse("2026-12-13T00:30:00Z")),
                com.bank.cutplan.task.domain.model.ChangeCause.MANUAL, true);
            Long pk = repo.save(t);
            session.commit();

            int affected = repo.updateScheduleBatch(
                java.util.List.of(ScheduleUpdate.clearing(pk, 99)), 9L);
            session.commit();

            assertThat(affected).isZero();
            assertThat(repo.findById(pk).orElseThrow().planTime()).isNotNull();
        }

        @Test
        @DisplayName("同一批里混着「清空」与「写时间」：两组都落库，行数合计正确")
        void mixedBatchAppliesBoth() {
            Task a = newTask("33", null, "33", 1);
            a.changeTime(TimeRange.of(Instant.parse("2026-12-13T00:00:00Z"),
                Instant.parse("2026-12-13T00:30:00Z")),
                com.bank.cutplan.task.domain.model.ChangeCause.MANUAL, true);
            Task b = newTask("34", null, "34", 2);
            b.changeTime(TimeRange.of(Instant.parse("2026-12-13T01:00:00Z"),
                Instant.parse("2026-12-13T01:30:00Z")),
                com.bank.cutplan.task.domain.model.ChangeCause.MANUAL, true);
            Long pkA = repo.save(a);
            Long pkB = repo.save(b);
            session.commit();

            int affected = repo.updateScheduleBatch(java.util.List.of(
                ScheduleUpdate.clearing(pkA, 0),
                new ScheduleUpdate(pkB, Instant.parse("2026-12-13T02:00:00Z"),
                    Instant.parse("2026-12-13T02:30:00Z"), null, 0)), 9L);
            session.commit();

            assertThat(affected).isEqualTo(2);
            assertThat(repo.findById(pkA).orElseThrow().planTime()).isNull();
            assertThat(repo.findById(pkB).orElseThrow().planTime().start())
                .isEqualTo(Instant.parse("2026-12-13T02:00:00Z"));
        }
    }

    @Nested
    @DisplayName("基本读写")
    class Crud {

        @Test
        void 新增回填主键与全字段往返() {
            Task t = newTask("1", null, "1", 1);
            t.changeDuration(Duration.ofMinutes(90), DurationUnit.MINUTE);
            t.changeTime(TimeRange.of(Instant.parse("2026-12-13T00:00:00Z"),
                Instant.parse("2026-12-13T01:30:00Z")),
                com.bank.cutplan.task.domain.model.ChangeCause.MANUAL, true);
            t.setExecutors(List.of(11L, 22L));
            t.changeStatus(TaskStatus.IN_PROGRESS, 30);
            t.changeConstraint(ConstraintType.MSO, Instant.parse("2026-12-13T00:00:00Z"));

            Long pk = repo.save(t);
            session.commit();

            assertThat(pk).isNotNull();
            Task loaded = repo.findById(pk).orElseThrow();
            assertThat(loaded.taskId().value()).isEqualTo("000001");
            assertThat(loaded.wbsCode().value()).isEqualTo("1");
            assertThat(loaded.duration().minutes()).isEqualTo(90);
            assertThat(loaded.durationUnit()).isEqualTo(DurationUnit.MINUTE);
            assertThat(loaded.planTime().start()).isEqualTo(Instant.parse("2026-12-13T00:00:00Z"));
            assertThat(loaded.executorIds()).containsExactly(11L, 22L);
            assertThat(loaded.status()).isEqualTo(TaskStatus.IN_PROGRESS);
            assertThat(loaded.progress()).isEqualTo(30);
            assertThat(loaded.constraintType()).isEqualTo(ConstraintType.MSO);
            assertThat(loaded.version()).isZero();
        }

        @Test
        void 时间来源标记往返_人工带操作人与时间戳_默认为推算() {
            Task scheduled = newTask("3", null, "2", 2);
            Long scheduledPk = repo.save(scheduled);

            Task manual = newTask("4", null, "3", 3);
            manual.markManualTime(99L);
            Long manualPk = repo.save(manual);
            session.commit();

            Task loadedScheduled = repo.findById(scheduledPk).orElseThrow();
            assertThat(loadedScheduled.timeSource())
                .as("默认 SCHEDULED，留痕为空").isEqualTo(TimeSource.SCHEDULED);
            assertThat(loadedScheduled.timeSourceBy()).isNull();
            assertThat(loadedScheduled.timeSourceAt()).isNull();

            Task loadedManual = repo.findById(manualPk).orElseThrow();
            assertThat(loadedManual.timeSource()).isEqualTo(TimeSource.MANUAL);
            assertThat(loadedManual.timeSourceBy()).isEqualTo(99L);
            assertThat(loadedManual.timeSourceAt())
                .as("时间戳必须落库，否则「什么时候定的」答不上来").isNotNull();

            loadedManual.markScheduledTime();
            repo.save(loadedManual);
            session.commit();
            Task back = repo.findById(manualPk).orElseThrow();
            assertThat(back.timeSource()).isEqualTo(TimeSource.SCHEDULED);
            assertThat(back.timeSourceBy()).as("退回推算后不留过期留痕").isNull();
        }

        @Test
        void 按编号查询与存在性判断() {
            repo.save(newTask("1", null, "1", 1));
            session.commit();

            assertThat(repo.existsByTaskId("000001")).isTrue();
            assertThat(repo.existsByTaskId("000002")).isFalse();
            assertThat(repo.findByTaskId("000001")).isPresent();
        }

        @Test
        void 按父查询按序号升序() {
            Task parent = newTask("1", null, "1", 1);
            Long parentPk = repo.save(parent);
            repo.save(newTask("2", parentPk, "1.1", 5));
            repo.save(newTask("3", parentPk, "1.2", 2));
            session.commit();

            assertThat(repo.findByParent(planId, parentPk))
                .extracting(t -> t.wbsCode().value())
                .containsExactly("1.2", "1.1");
            assertThat(repo.findByParent(planId, null)).hasSize(1);
        }

        @Test
        @DisplayName("countChildren 对顶层（parent_id IS NULL）也要数对")
        void 顶层节点子数不为零() {
            // D-02 就是这条：SQL 写成 parent_id = #{parentId}，NULL 时恒假，计数恒为 0，
            // 于是所有顶层任务的移动都被判「超出同级范围」。
            // 内存实现用 findByParent 天然正确，所以只有真库能守住。
            repo.save(newTask("1", null, "1", 1));
            repo.save(newTask("2", null, "2", 2));
            repo.save(newTask("3", null, "3", 3));
            Long parentPk = repo.save(newTask("4", null, "4", 4));
            repo.save(newTask("5", parentPk, "4.1", 1));
            session.commit();

            assertThat(repo.countChildren(planId, null)).isEqualTo(4);
            assertThat(repo.countChildren(planId, parentPk)).isEqualTo(1);
        }

        @Test
        void 子树查询只返回前缀命中() {
            Task a = newTask("1", null, "1", 1);
            Long aPk = repo.save(a);
            Long bPk = repo.save(newTask("2", aPk, "1.1", 1));
            repo.save(newTask("3", bPk, "1.1.1", 1));
            repo.save(newTask("4", null, "1.10", 2));
            repo.save(newTask("5", null, "2", 3));
            session.commit();

            // 前缀必须带结尾点：1.1. 只命中 1.1 的子孙，不会把 1.10 一起捞进来
            assertThat(repo.findSubtree(planId, "1.1."))
                .extracting(t -> t.wbsCode().value())
                .containsExactly("1.1.1");
            // 出参按 level 升序（父先于子，便于上层直接建树），同层再按 sort_no
            assertThat(repo.findSubtree(planId, "1."))
                .extracting(t -> t.wbsCode().value())
                .containsExactly("1.1", "1.10", "1.1.1");
            // 仓储不做前缀归一化，调用方必须传 WbsCode.prefix()（带结尾点）；
            // 传裸 "1" 会连 1.x 一起命中，这是契约而非缺陷
            assertThat(repo.findSubtree(planId, "1")).hasSize(4);
        }

        @Test
        void 软删后不可见() {
            Task t = newTask("1", null, "1", 1);
            Long pk = repo.save(t);
            session.commit();

            t.markDeleted();
            repo.save(t);
            session.commit();

            assertThat(repo.findById(pk)).isEmpty();
            assertThat(repo.findByPlan(planId)).isEmpty();
        }
    }

    @Nested
    @DisplayName("乐观锁")
    class OptimisticLock {

        @Test
        void 版本不一致时抛E30220() {
            Task t = newTask("1", null, "1", 1);
            Long pk = repo.save(t);
            session.commit();

            // 另一个会话先改一次，版本 +1
            Task other = repo.findById(pk).orElseThrow();
            other.rename("被别人改了");
            repo.save(other);
            session.commit();

            // 手上对象仍是 version=0，写回必须失败
            Task stale2 = repo.findById(pk).orElseThrow();
            stale2.restoreIdentity(stale2.id(), 0); // 人为把版本退回去模拟过期对象
            stale2.rename("我以为是 0 版");

            assertThatThrownBy(() -> repo.save(stale2))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).code())
                    .isEqualTo(ErrorCode.E30220));
        }

        @Test
        void 成功更新后内存版本同步递增() {
            Task t = newTask("1", null, "1", 1);
            Long pk = repo.save(t);
            session.commit();

            Task loaded = repo.findById(pk).orElseThrow();
            loaded.rename("改名");
            repo.save(loaded);
            session.commit();

            assertThat(loaded.version()).isEqualTo(1);
            assertThat(repo.findById(pk).orElseThrow().version()).isEqualTo(1);
        }
    }

    @Nested
    @DisplayName("WBS 批量与结构操作")
    class WbsOps {

        @Test
        void 批量改WBS不递增版本() {
            Task t = newTask("1", null, "1", 1);
            Long pk = repo.save(t);
            session.commit();

            repo.updateWbsBatch(List.of(new WbsUpdate(pk, WbsCode.of("3"), 3)));
            session.commit();

            Task loaded = repo.findById(pk).orElseThrow();
            assertThat(loaded.wbsCode().value()).isEqualTo("3");
            assertThat(loaded.sortNo()).isEqualTo(3);
            assertThat(loaded.version()).isZero();
        }

        @Test
        void 子树前缀重写连同层级一起改() {
            Task root = newTask("1", null, "13", 1);
            Long rootPk = repo.save(root);
            Task child = newTask("2", rootPk, "13.1", 1);
            repo.save(child);
            Task grand = newTask("3", child.id(), "13.1.2", 1);
            repo.save(grand);
            session.commit();

            repo.rewriteSubtreePrefix(planId, "13.", "1.", null);
            session.commit();

            assertThat(repo.findById(child.id()).orElseThrow().wbsCode().value()).isEqualTo("1.1");
            Task g = repo.findById(grand.id()).orElseThrow();
            assertThat(g.wbsCode().value()).isEqualTo("1.1.2");
            assertThat(g.wbsCode().level()).isEqualTo(3);
            assertThat(repo.findWbsCode(grand.id()).orElseThrow().value()).isEqualTo("1.1.2");
        }

        @Test
        void 前缀重写可排除指定节点() {
            Task root = newTask("1", null, "1", 1);
            Long rootPk = repo.save(root);
            repo.save(newTask("2", rootPk, "1.1", 1));
            session.commit();

            repo.rewriteSubtreePrefix(planId, "1.", "2.", rootPk);
            session.commit();

            assertThat(repo.findById(rootPk).orElseThrow().wbsCode().value()).isEqualTo("1");
            assertThat(repo.findSubtree(planId, "2.")).hasSize(1);
        }

        @Test
        void 顶层子节点计数要算上parent_id为NULL的任务() {
            // T-S5-06 实跑发现：countChildren 写成 parent_id = #{parentId}，
            // 传 NULL 时恒假 —— 顶层永远 0 个兄弟，移动/排序校验全拒。
            repo.save(newTask("1", null, "1", 1));
            repo.save(newTask("2", null, "2", 2));
            session.commit();

            assertThat(repo.countChildren(planId, null)).isEqualTo(2);
        }

        @Test
        void 汇总标记与子节点计数() {
            Task root = newTask("1", null, "1", 1);
            Long rootPk = repo.save(root);
            repo.save(newTask("2", rootPk, "1.1", 1));
            repo.save(newTask("3", rootPk, "1.2", 2));
            session.commit();

            assertThat(repo.countChildren(planId, rootPk)).isEqualTo(2);

            repo.markSummary(rootPk, true);
            session.commit();

            assertThat(repo.findById(rootPk).orElseThrow().isSummary()).isTrue();
        }

        @Test
        void 批量保存在分片边界上不丢数据() {
            List<Task> tasks = new java.util.ArrayList<>();
            for (int i = 1; i <= 1201; i++) {
                tasks.add(Task.create(planId, TaskId.ofSequence(i), "任务" + i,
                    null, WbsCode.root(i), i));
            }
            repo.saveAll(tasks);
            session.commit();

            assertThat(repo.findByPlan(planId)).hasSize(1201);
        }

        @Test
        void 软删子树只命中自身与真子孙() {
            Long rootPk = repo.save(newTask("1", null, "1", 1));
            repo.save(newTask("2", rootPk, "1.1", 1));
            repo.save(newTask("3", rootPk, "1.2", 2));
            // 关键边界：1.2 与 1.20 不是同一棵子树
            repo.save(newTask("4", null, "1.20", 3));
            repo.save(newTask("5", null, "2", 4));
            session.commit();

            int affected = repo.markDeletedSubtree(planId, "1.2");
            session.commit();

            assertThat(affected).isEqualTo(1);
            assertThat(repo.findByPlan(planId)).extracting(t -> t.wbsCode().value())
                .containsExactlyInAnyOrder("1", "1.1", "1.20", "2");
        }

        @Test
        void 整棵树软删后列表为空() {
            Long rootPk = repo.save(newTask("1", null, "1", 1));
            repo.save(newTask("2", rootPk, "1.1", 1));
            session.commit();

            assertThat(repo.markDeletedSubtree(planId, "1")).isEqualTo(2);
            session.commit();

            assertThat(repo.findByPlan(planId)).isEmpty();
            // findById 只认未删行：软删后对业务不可见，但物理行仍在（审计要靠它）
            assertThat(repo.findById(rootPk)).isEmpty();
        }
    }

    // ---------- 空入参与越界参数（切片 35） ----------
    //
    // 这一组不是「为覆盖率而写」：这些早退分支挡的是**调用方传 null/空集合**的路径，
    // 而调用方大多是排程器与批量作业——参数为空时若往下走 SQL，会得到
    // 「in ()」语法错误或全表更新，比直接返回空危险得多。

    @Test
    @DisplayName("按主键/业务编号查 null：返回空而不查库（null 拼进 SQL 会变成 IS NULL 的全表扫）")
    void nullLookups() {
        assertThat(repo.findById(null)).isEmpty();
        assertThat(repo.findByTaskId(null)).isEmpty();
        assertThat(repo.existsByTaskId(null)).isFalse();
    }

    @Test
    @DisplayName("取不到 WBS 时返回空 Optional：调用方不该拿到 null 再 NPE")
    void findWbsCodeMissing() {
        assertThat(repo.findWbsCode(999_999L)).isEmpty();
    }

    @Test
    @DisplayName("批量查空集合：返回空列表，不发 SQL（否则拼出 in () 直接语法错误）")
    void emptyIdCollection() {
        assertThat(repo.findByIds(null)).isEmpty();
        assertThat(repo.findByIds(List.of())).isEmpty();
    }

    @Test
    @DisplayName("窗口查询 limit<=0：返回空（分页参数算错时不能退化成全表）")
    void windowWithNonPositiveLimit() {
        assertThat(repo.findByPlanWindow(planId, Instant.now().minusSeconds(3600),
            Instant.now(), 0, 0)).isEmpty();
        assertThat(repo.findByPlanWindow(planId, Instant.now().minusSeconds(3600),
            Instant.now(), -5, 0)).isEmpty();
    }

    @Test
    @DisplayName("排程批量更新空集合：返回 0，不触发任何 SQL")
    void emptyScheduleBatch() {
        assertThat(repo.updateScheduleBatch(null, 1L)).isZero();
        assertThat(repo.updateScheduleBatch(List.of(), 1L)).isZero();
    }

    @Test
    @DisplayName("保存集合/子树前缀/WBS 批量为空：静默无操作，不抛（批量作业的常态）")
    void emptyBulkOperations() {
        repo.saveAll(null);
        repo.saveAll(List.of());
        repo.updateWbsBatch(null);
        repo.updateWbsBatch(List.of());

        // 前缀为空或新旧相同：不做无谓的全表更新
        assertThat(repo.findSubtree(planId, null)).isEmpty();
        assertThat(repo.findSubtree(planId, "")).isEmpty();
        assertThat(repo.rewriteSubtreePrefix(planId, "", "1", null)).isZero();
        assertThat(repo.rewriteSubtreePrefix(planId, "1", "1", null)).isZero();
        assertThat(repo.rewriteSubtreePrefix(planId, null, "1", null)).isZero();
    }

    @Test
    @DisplayName("全局编号撞号译成 E30103：序列落后时暴露被占的号而非 500（S-102 / G-98-1(d)）")
    void duplicateTaskIdTranslatesToBusinessError() {
        Long first = repo.save(newTask("7", null, "1", 1));
        session.commit();
        assertThat(first).isNotNull();

        // 同号再存（模拟序列回退/落后）：库抛 23505，仓储须译成 E30103 并点名被占号
        Task dup = newTask("7", null, "2", 2);
        assertThatThrownBy(() -> repo.save(dup))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> {
                BusinessException be = (BusinessException) e;
                assertThat(be.code()).isEqualTo(ErrorCode.E30103);
                assertThat(be.renderMessage()).contains("000007");
            });
        session.rollback();

        // 其他失败不被误译：E30220 仍是版本冲突
        Task loaded = repo.findByTaskId("000007").orElseThrow();
        loaded.restoreIdentity(loaded.id(), 99);
        assertThatThrownBy(() -> repo.save(loaded))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30220));
        session.rollback();
    }
}
