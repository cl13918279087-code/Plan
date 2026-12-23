package com.bank.cutplan.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.infrastructure.io.persistence.MappingConfigMapper;
import com.bank.cutplan.infrastructure.schedule.persistence.BaselineMapper;
import com.bank.cutplan.io.domain.model.CellType;
import com.bank.cutplan.io.domain.model.MappingConfig;
import com.bank.cutplan.schedule.domain.model.Baseline;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 行载体的空值处理（T-S1-08 / T-S4-01）。
 *
 * <p>行载体是领域与库之间的最后一层：它把 {@code null} 列翻成领域能接受的值。
 * 这一层写错的后果是**静默错**——对象造出来了，字段却是 0 或 null，
 * 于是「基线没撤销」变成「撤销人是 0」，页面上一片空白却没人报错。
 */
@DisplayName("持久化行载体空值处理")
class PersistenceRowCarrierTest {

    // ---------- Baseline ----------

    @Test
    @DisplayName("基线未撤销：撤销人为 null 时不造出「空撤销」，读回仍是生效中")
    void baselineWithoutRevocation() {
        Baseline active = Baseline.publish(1L, 1, "{\"tasks\":[]}", 3, 1001L,
            Instant.parse("2026-12-20T00:00:00Z"));

        BaselineMapper.BaselineRow row = BaselineMapper.BaselineRow.of(active);
        assertThat(row.revokedAt).isNull();
        assertThat(row.revokeReason).isNull();

        Baseline loaded = row.toDomain();
        assertThat(loaded.revokedBy()).isNull();
        assertThat(loaded.revokedAt()).isNull();
        assertThat(loaded.isActive()).isTrue();
        assertThat(loaded.publishedAt()).isEqualTo(Instant.parse("2026-12-20T00:00:00Z"));
    }

    @Test
    @DisplayName("基线已撤销：撤销人、时间、理由原样读回（撤销是管理动作，必须留痕）")
    void baselineWithRevocation() {
        Baseline active = Baseline.publish(1L, 2, "{\"tasks\":[]}", 5, 1001L,
            Instant.parse("2026-12-20T00:00:00Z"));
        Baseline revoked = active.revoke(2002L, Instant.parse("2026-12-21T03:00:00Z"),
            "重排后基线失效");

        Baseline loaded = BaselineMapper.BaselineRow.of(revoked).toDomain();

        assertThat(loaded.revokedBy()).isEqualTo(2002L);
        assertThat(loaded.revokedAt()).isEqualTo(Instant.parse("2026-12-21T03:00:00Z"));
        assertThat(loaded.revokeReason()).isEqualTo("重排后基线失效");
        assertThat(loaded.isActive()).isFalse();
    }

    @Test
    @DisplayName("基线发布后的瞬时点往返不漂移：timestamptz 带时区，存的是同一时刻")
    void baselineTimestampRoundTrip() {
        Instant at = Instant.parse("2026-12-20T16:30:00Z");
        Baseline baseline = Baseline.publish(1L, 1, "{\"tasks\":[]}", 1, 1001L, at);

        assertThat(BaselineMapper.BaselineRow.of(baseline).toDomain().publishedAt())
            .isEqualTo(at);
    }

    @Test
    @DisplayName("撤销时间为空（历史脏数据）：撤销记录仍在，时间读成 null 而不是 1970")
    void revocationWithNullTime() {
        BaselineMapper.BaselineRow row = new BaselineMapper.BaselineRow();
        row.planId = 1L;
        row.baselineNo = 1;
        row.snapshot = "{}";
        row.taskCount = 1;
        row.status = "REVOKED";
        row.publishedBy = 1001L;
        row.revokedBy = 2002L;
        row.revokedAt = null;
        row.revokeReason = "历史数据";

        Baseline loaded = row.toDomain();

        assertThat(loaded.revokedBy()).isEqualTo(2002L);
        assertThat(loaded.revokedAt()).isNull();
    }

    // ---------- 字段映射 ----------

    @Test
    @DisplayName("映射 JSON 为 null 或空白：读成空列表（不是 null，上层直接 for 会 NPE）")
    void mappingJsonBlank() {
        assertThat(MappingConfigMapper.MappingConfigRow.cellsFromJson(null)).isEmpty();
        assertThat(MappingConfigMapper.MappingConfigRow.cellsFromJson("   ")).isEmpty();
    }

    @Test
    @DisplayName("映射 JSON 坏掉：抛反序列化失败并带上原文，不能静默返回空（空映射等于导入全错位）")
    void mappingJsonMalformed() {
        assertThatThrownBy(() -> MappingConfigMapper.MappingConfigRow.cellsFromJson("{oops"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("反序列化");
    }

    @Test
    @DisplayName("映射写 JSON：顺序与类型保真（顺序即导出时的列顺序）")
    void mappingJsonWrittenInOrder() {
        List<MappingConfig.CellMapping> cells = List.of(
            new MappingConfig.CellMapping("C5", "task_id", CellType.TEXT),
            new MappingConfig.CellMapping("D5", "plan_start", CellType.DATETIME));

        String json = MappingConfigMapper.MappingConfigRow.cellsToJson(cells);

        assertThat(MappingConfigMapper.MappingConfigRow.cellsFromJson(json)).isEqualTo(cells);
    }
}