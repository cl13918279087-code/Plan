package com.bank.cutplan.application.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.task.domain.query.TaskQueryCriteria;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 列表查询条件的纯单测（S-06，需求 4.17.1~4.17.3）。
 *
 * <p>这里只钉两件会静默出错的事：
 * <ol>
 *   <li>ORDER BY 白名单：字段只能来自枚举，用户串一律拼不进来；</li>
 *   <li>分页边界：size=0 必须是不分页（旧调用方行为），size 过大夹到上限而不是报错。</li>
 * </ol>
 * 筛选语义在真库 IT 里钉（{@code TaskPageQueryIT}），这里不重复。
 */
class TaskQueryCriteriaTest {

    @Test
    @DisplayName("默认排序沿用旧口径 level, sort_no，并追加 id 破平")
    void 默认排序稳定() {
        assertThat(TaskQueryCriteria.unpaged().orderBy())
            .as("旧调用方不传排序时必须与改造前同序，否则甘特首屏行序会变")
            .isEqualTo("level ASC, sort_no ASC, id ASC");
    }

    @Test
    @DisplayName("排序只由枚举列名与固定关键字组成，末尾必带 id 破平")
    void 排序拼装只含白名单() {
        TaskQueryCriteria q = new TaskQueryCriteria(null, List.of(
            new TaskQueryCriteria.SortSpec(TaskQueryCriteria.Field.STAGE, false),
            new TaskQueryCriteria.SortSpec(TaskQueryCriteria.Field.START, true)), null);
        assertThat(q.orderBy())
            .isEqualTo("stage_id ASC NULLS LAST, plan_start DESC NULLS LAST, id ASC")
            .as("未排期任务不该排在时间排序的第一页")
            .contains("NULLS LAST");
    }

    @Test
    @DisplayName("空排序字段直接拒绝，不静默退化为默认序")
    void 空字段被拒() {
        assertThatThrownBy(() -> new TaskQueryCriteria.SortSpec(null, false))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("size=0 是不分页，页码非法回落 1，超大 size 夹到上限")
    void 分页边界() {
        assertThat(TaskQueryCriteria.Page.unpaged().paged()).isFalse();
        assertThat(TaskQueryCriteria.unpaged().paged()).isFalse();
        assertThat(TaskQueryCriteria.unpaged().limit()).isZero();
        assertThat(TaskQueryCriteria.unpaged().offset()).isZero();

        assertThat(new TaskQueryCriteria.Page(0, 20).page()).as("页码从 1 起").isEqualTo(1);
        assertThat(new TaskQueryCriteria.Page(3, 20).offset()).isEqualTo(40);
        assertThat(new TaskQueryCriteria.Page(1, 100000).limit())
            .as("夹到上限而不是报错：翻页请求夹住只是少给几行，报错会打空白页")
            .isEqualTo(TaskQueryCriteria.Page.MAX_SIZE);
    }

    @Test
    @DisplayName("筛选条件缺省即不限（包装类型 null 不代表 false）")
    void 筛选缺省不限() {
        TaskQueryCriteria q = new TaskQueryCriteria(null, null, null);
        assertThat(q.filters().statuses()).isEmpty();
        assertThat(q.filters().milestone()).isNull();
        assertThat(q.filters().timeLocked()).isNull();
        assertThat(q.filters().critical()).isNull();
        assertThat(q.filters().planStart().from()).isNull();
        assertThat(q.filters().deadline().to()).isNull();
        assertThat(TaskQueryCriteria.Filters.ofOwner(9L).ownerId()).isEqualTo(9L);
        assertThat(TaskQueryCriteria.Filters.ofStatus(List.of("DONE")).statuses())
            .containsExactly("DONE");
        assertThat(new TaskQueryCriteria.Filters(List.of(), null, null, null, null, null,
            new TaskQueryCriteria.Range(Instant.EPOCH, null), null).planStart().from())
            .isEqualTo(Instant.EPOCH);
    }
}