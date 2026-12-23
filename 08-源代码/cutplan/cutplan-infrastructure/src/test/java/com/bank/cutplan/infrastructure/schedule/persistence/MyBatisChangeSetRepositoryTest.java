package com.bank.cutplan.infrastructure.schedule.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.sql.SQLException;
import java.util.List;
import org.apache.ibatis.exceptions.PersistenceException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 变更集仓储的异常翻译（切片 42）。
 *
 * <p>这里只验一件事：{@code markUndone} 的 catch 块把哪些库异常翻译成「该变更已撤销」。
 * 翻译错了会静默掩盖故障——把连接中断、死锁重试、外键错误都报成「这单已经撤销过了」，
 * 用户会以为是自己多按了一次，实际上这一单根本没被撤销、数据也没落上。
 *
 * <p>唯一冲突（23505）的真实触发路径在 {@link ChangeSetRepositoryIT} 里用真库验，
 * 本类只锁「其他异常必须原样抛出」这条负向断言，因此用抛异常的 mapper 替身，不碰数据库。
 */
class MyBatisChangeSetRepositoryTest {

    private static MyBatisChangeSetRepository repoFailingWith(PersistenceException failure) {
        return new MyBatisChangeSetRepository(new FailingMarkUndoneMapper(failure));
    }

    private static PersistenceException wrapped(SQLException cause) {
        return new PersistenceException("markUndone 失败", cause);
    }

    @Test
    @DisplayName("唯一冲突（23505）翻译为 E30401：并发撤销抢跑时用户看到的仍是「已撤销」")
    void uniqueViolationIsTranslated() {
        PersistenceException failure = wrapped(new SQLException(
            "duplicate key value violates unique constraint \"uk_change_undone\"", "23505"));

        assertThatThrownBy(() -> repoFailingWith(failure).markUndone(1L, 2L))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> {
                BusinessException be = (BusinessException) e;
                assertThat(be.code()).isEqualTo(ErrorCode.E30401);
                assertThat(be.renderMessage()).contains("已撤销");
            });
    }

    @Test
    @DisplayName("连接中断（08006）不被翻译成「已撤销」，原样抛出")
    void connectionFailureIsNotTranslated() {
        PersistenceException failure = wrapped(new SQLException("connection reset", "08006"));

        assertThatThrownBy(() -> repoFailingWith(failure).markUndone(1L, 2L))
            .isSameAs(failure);
    }

    @Test
    @DisplayName("死锁/序列化冲突（40001）原样抛出，重试层才认得出该重试")
    void retryableConflictIsNotTranslated() {
        PersistenceException failure = wrapped(new SQLException("deadlock detected", "40001"));

        assertThatThrownBy(() -> repoFailingWith(failure).markUndone(1L, 2L))
            .isSameAs(failure);
    }

    @Test
    @DisplayName("SQLState 为空的驱动异常不翻译、也不 NPE")
    void missingSqlStateIsNotTranslated() {
        PersistenceException failure = wrapped(new SQLException("no state", (String) null));

        assertThatThrownBy(() -> repoFailingWith(failure).markUndone(1L, 2L))
            .isSameAs(failure);
    }

    @Test
    @DisplayName("不是 SQLException 的持久层异常（如映射装配错误）原样抛出")
    void nonSqlCauseIsNotTranslated() {
        PersistenceException failure =
            new PersistenceException("映射装配错误", new IllegalStateException("bad mapping"));

        assertThatThrownBy(() -> repoFailingWith(failure).markUndone(1L, 2L))
            .isSameAs(failure);
    }

    /** 只在 {@code markUndone} 上失败的 mapper 替身：其余方法本轮用不到，调用即失败。 */
    private static final class FailingMarkUndoneMapper implements ChangeSetMapper {

        private final PersistenceException failure;

        FailingMarkUndoneMapper(PersistenceException failure) {
            this.failure = failure;
        }

        @Override
        public int markUndone(Long id, Long undoChangeSetId) {
            throw failure;
        }

        @Override
        public int insertSet(ChangeSetRow row) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int insertItems(List<ChangeItemRow> items) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ChangeSetRow findSetById(Long id) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<ChangeItemRow> findItems(Long changeSetId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<ChangeSetRow> findRecent(Long planId, int limit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ChangeSetRow findUndoableTop(Long planId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<ChangeSetRow> findRecentOriginals(Long planId, int limit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int countAfter(Long planId, Long id) {
            throw new UnsupportedOperationException();
        }
    }
}
