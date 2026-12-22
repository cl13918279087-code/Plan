package com.bank.cutplan.schedule.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 撤销预览令牌（T-S2-11）。
 *
 * <p>它不是审批单据，是「预览 → 确认」之间服务端保存的那一份凭据：
 * 用户确认时要写回的，必须是**他当时看到的那一份**旧值，而不是提交时重新读出来的。
 * 所以这里的不可变性与时间戳默认值是业务语义，不是风格问题：
 * 令牌一旦入 Redis，后续任何变更都不该影响它；缺时间就取当前时刻，便于排查"什么时候取的号"。
 */
@DisplayName("UndoTicket")
class UndoTicketTest {

    private static final Instant NOW = Instant.parse("2026-12-22T08:00:00Z");

    private static PreviewItem item(Long taskPk, String before, String after) {
        return new PreviewItem(taskPk, String.format("%06d", taskPk), ChangeField.PLAN_START,
            before, after);
    }

    @Test
    @DisplayName("正常构造：五个字段原样带回")
    void constructs() {
        UndoTicket ticket = new UndoTicket(1024L, 88L,
            List.of(item(1L, "2026-12-22T01:00:00Z", "2026-12-22T02:00:00Z")),
            Map.of(1L, 3), NOW);

        assertThat(ticket.planId()).isEqualTo(1024L);
        assertThat(ticket.changeSetId()).isEqualTo(88L);
        assertThat(ticket.items()).hasSize(1);
        assertThat(ticket.baseVersions()).containsEntry(1L, 3);
        assertThat(ticket.createdAt()).isEqualTo(NOW);
    }

    @Test
    @DisplayName("计划主键与变更集主键必填：缺一个就不知道回退谁")
    void requiresKeys() {
        List<PreviewItem> items = List.of(item(1L, "a", "b"));

        assertThatThrownBy(() -> new UndoTicket(null, 88L, items, Map.of(1L, 1), NOW))
            .isInstanceOf(NullPointerException.class)
            .hasMessageContaining("planId");
        assertThatThrownBy(() -> new UndoTicket(1024L, null, items, Map.of(1L, 1), NOW))
            .isInstanceOf(NullPointerException.class)
            .hasMessageContaining("changeSetId");
    }

    @Test
    @DisplayName("缺时间戳时取当前时刻：令牌总要能回答「什么时候取的号」")
    void defaultsCreatedAtToNow() {
        Instant before = Instant.now();

        UndoTicket ticket = new UndoTicket(1024L, 88L, List.of(item(1L, "a", "b")),
            Map.of(1L, 1), null);

        assertThat(ticket.createdAt()).isNotNull().isAfterOrEqualTo(before);
    }

    @Test
    @DisplayName("items 与 baseVersions 是防御性拷贝：入 Redis 后调用方改自己的集合不跟进")
    void collectionsAreDefensivelyCopied() {
        List<PreviewItem> items = new ArrayList<>(List.of(item(1L, "a", "b")));
        Map<Long, Integer> versions = new HashMap<>();
        versions.put(1L, 3);

        UndoTicket ticket = new UndoTicket(1024L, 88L, items, versions, NOW);
        items.add(item(2L, "c", "d"));
        versions.put(2L, 9);

        assertThat(ticket.items()).hasSize(1);
        assertThat(ticket.baseVersions()).containsOnlyKeys(1L);
        assertThatThrownBy(() -> ticket.items().add(item(3L, "e", "f")))
            .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> ticket.baseVersions().put(3L, 1))
            .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("涉及任务主键去重且保持首次出现顺序：回退按顺序写，顺序变了乐观锁会互相打脸")
    void affectedTaskPksDedupesPreservingOrder() {
        UndoTicket ticket = new UndoTicket(1024L, 88L, List.of(
            item(7L, "a", "b"),
            item(3L, "c", "d"),
            item(7L, "e", "f"),
            item(5L, "g", "h")),
            Map.of(7L, 1, 3L, 1, 5L, 1), NOW);

        assertThat(ticket.affectedTaskPks()).containsExactly(7L, 3L, 5L);
    }

    @Test
    @DisplayName("空变更项的令牌也允许构造（预览可能算出零变更），此时不涉及任何任务")
    void emptyItemsAllowed() {
        UndoTicket ticket = new UndoTicket(1024L, 88L, List.of(), Map.of(), NOW);

        assertThat(ticket.items()).isEmpty();
        assertThat(ticket.affectedTaskPks()).isEmpty();
    }
}
