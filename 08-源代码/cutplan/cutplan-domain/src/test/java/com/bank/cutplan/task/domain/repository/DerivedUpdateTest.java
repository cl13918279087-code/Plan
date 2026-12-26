package com.bank.cutplan.task.domain.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 派生字段写回行的构造守卫（S-03）。 */
class DerivedUpdateTest {

    @Test
    @DisplayName("空主键直接拒绝：写回行没有主键的话，SQL 少写一行却看不出是谁")
    void nullTaskPkIsRejected() {
        assertThatThrownBy(() -> new TaskRepository.DerivedUpdate(null, true, 0))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("合法行原样保留三字段（含 null 时差 = 未排期）")
    void validValueIsKept() {
        TaskRepository.DerivedUpdate u = new TaskRepository.DerivedUpdate(7L, false, null);
        assertThat(u.taskPk()).isEqualTo(7L);
        assertThat(u.critical()).isFalse();
        assertThat(u.totalFloatMinutes()).isNull();
    }
}
