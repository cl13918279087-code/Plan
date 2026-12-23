package com.bank.cutplan.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.infrastructure.plan.persistence.MyBatisPlanCalendarRepository;
import com.bank.cutplan.infrastructure.plan.persistence.MyBatisPlanMemberRepository;
import com.bank.cutplan.infrastructure.plan.persistence.MyBatisPlanRepository;
import com.bank.cutplan.infrastructure.plan.persistence.PlanCalendarMapper;
import com.bank.cutplan.infrastructure.plan.persistence.PlanMapper;
import com.bank.cutplan.infrastructure.plan.persistence.PlanMemberMapper;
import com.bank.cutplan.infrastructure.task.persistence.DependencyMapper;
import com.bank.cutplan.infrastructure.task.persistence.MyBatisDependencyRepository;
import com.bank.cutplan.infrastructure.task.persistence.MyBatisTaskRepository;
import com.bank.cutplan.infrastructure.task.persistence.TaskMapper;
import com.bank.cutplan.infrastructure.task.persistence.TaskPersistenceConfig;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Dependency;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.SQLException;
import java.util.List;
import org.apache.ibatis.exceptions.PersistenceException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 仓储空值守卫与依赖唯一约束翻译的分支测试（切片 57）。
 *
 * <p>这些分支的共同点是「一旦走错就静默出错」：null 计划号若被放进 SQL，
 * 轻则全表扫描、重则把整张表的依赖删空；非唯一键的持久化异常若被误翻成
 * E30303，用户会看到「依赖已存在」而真实原因是库连不上。
 * 所以这里用「一旦调 Mapper 就抛 AssertionError」的探针，证明守卫在触库之前就返回。
 */
class RepositoryGuardBranchTest {

    /** 任何方法被调用即失败：用于证明守卫未触库。 */
    @SuppressWarnings("unchecked")
    private static <T> T forbidden(Class<T> type) {
        InvocationHandler handler = (proxy, method, args) -> {
            throw new AssertionError("守卫失效，已触库：" + type.getSimpleName() + "#" + method.getName());
        };
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler);
    }

    private static <T> T constant(Class<T> type, Object value) {
        InvocationHandler handler = (proxy, method, args) -> value;
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler);
    }

    private static <T> T throwing(Class<T> type, RuntimeException error) {
        InvocationHandler handler = (proxy, method, args) -> {
            throw error;
        };
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler);
    }

    @Test
    @DisplayName("按计划查日历：计划号为 null 直接返回空表，不落到 SQL")
    void findByPlanNullReturnsEmpty() {
        MyBatisPlanCalendarRepository repo = new MyBatisPlanCalendarRepository(forbidden(PlanCalendarMapper.class));

        assertThat(repo.findByPlan(null)).isEmpty();
    }

    @Test
    @DisplayName("推进计划版本：计划号为 null 返回 0 行，不把 null 当 0 号计划推进")
    void bumpVersionNullReturnsZero() {
        MyBatisPlanRepository repo = new MyBatisPlanRepository(forbidden(PlanMapper.class));

        assertThat(repo.bumpVersion(null, 7L)).isZero();
    }

    @Test
    @DisplayName("按任务删依赖：null 与空集合都返回 0，绝不退化成删本计划全部依赖")
    void deleteByTaskIdsEmptyReturnsZero() {
        MyBatisDependencyRepository repo = new MyBatisDependencyRepository(forbidden(DependencyMapper.class));

        assertThat(repo.deleteByTaskIds(1L, null)).isZero();
        assertThat(repo.deleteByTaskIds(1L, List.of())).isZero();
    }

    @Test
    @DisplayName("查计划角色：库里没有该成员时返回空 Optional，不抛 NPE")
    void findRoleMissingReturnsEmpty() {
        MyBatisPlanMemberRepository repo = new MyBatisPlanMemberRepository(constant(PlanMemberMapper.class, null));

        assertThat(repo.findRole(1L, 999L)).isEmpty();
    }

    @Test
    @DisplayName("依赖落库：非 23505 的持久化异常必须原样抛出，不得误报「依赖已存在」")
    void saveRethrowsNonUniqueViolation() {
        PersistenceException dbDown = new PersistenceException("连接已关闭",
            new SQLException("connection closed", "08003"));
        MyBatisDependencyRepository repo = new MyBatisDependencyRepository(
            throwing(DependencyMapper.class, dbDown));

        assertThatThrownBy(() -> repo.save(dependency()))
            .isSameAs(dbDown)
            .isNotInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("依赖落库：异常链里没有 SQLState 时也不能误判为重复依赖")
    void saveRethrowsWhenCauseChainHasNoSqlState() {
        PersistenceException noState = new PersistenceException("mapper 配置错",
            new IllegalStateException("no sqlstate here"));
        MyBatisDependencyRepository repo = new MyBatisDependencyRepository(
            throwing(DependencyMapper.class, noState));

        assertThatThrownBy(() -> repo.save(dependency())).isSameAs(noState);
    }

    @Test
    @DisplayName("依赖落库：SQLState 为 23505 时仍翻译成 E30303（守卫不能把正常翻译也一并关掉）")
    void saveTranslatesUniqueViolation() {
        PersistenceException duplicate = new PersistenceException("duplicate key",
            new SQLException("duplicate key value violates unique constraint", "23505"));
        MyBatisDependencyRepository repo = new MyBatisDependencyRepository(
            throwing(DependencyMapper.class, duplicate));

        assertThatThrownBy(() -> repo.save(dependency()))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30303);
    }

    @Test
    @DisplayName("任务行装配：executor_ids 为 null 时给空表而不是 NPE（整棵树查询才不会整批失败）")
    void taskRowNullExecutorIdsReturnsEmptyList() {
        TaskMapper.TaskRow row = new TaskMapper.TaskRow();
        row.executorIds = null;

        assertThat(row.executorIdList()).isEmpty();
        // 返回的是可改副本：调用方加了人不该回写进行对象
        row.executorIds = List.of(11L, 12L);
        List<Long> copy = row.executorIdList();
        copy.add(13L);
        assertThat(row.executorIdList()).containsExactly(11L, 12L);
    }

    @Test
    @DisplayName("任务持久化装配：@Bean 交出的必须是 MyBatis 实现，装配错会静默走内存实现")
    void taskPersistenceConfigWiresMyBatisRepository() {
        TaskMapper mapper = forbidden(TaskMapper.class);

        Object repo = new TaskPersistenceConfig().taskRepository(mapper);

        assertThat(repo).isInstanceOf(MyBatisTaskRepository.class);
    }

    private static Dependency dependency() {
        return Dependency.create(1L, 2L, 3L, "FS", 0);
    }
}
