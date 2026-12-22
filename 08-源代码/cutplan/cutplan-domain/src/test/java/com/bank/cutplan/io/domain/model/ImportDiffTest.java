package com.bank.cutplan.io.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 导入差异预览（T-S4-05）。
 *
 * <p>预览是「点应用之前」用户唯一的判断依据，所以两个语义必须准：
 * <ul>
 *   <li>{@code changeCount()} 只算新增+更新+删除，**忽略项不算变更**——
 *       把忽略算进去，用户会以为要动 500 条，实际只动 3 条；</li>
 *   <li>五个分组为空时归一成空列表而不是 null：前端直接遍历，null 就是白屏。</li>
 * </ul>
 *
 * <p>{@code DiffItem} 的字段映射用 {@code LinkedHashMap} 保序：预览界面的字段行序
 * 若每次刷新都变，用户会以为内容也变了。
 */
@DisplayName("ImportDiff")
class ImportDiffTest {

    private static ImportDiff.DiffItem item(String taskId, Long pk, Map<String, String> changes,
                                            Map<String, String> before, Integer version) {
        return new ImportDiff.DiffItem(taskId, pk, "任务" + taskId, changes, before, version);
    }

    @Test
    @DisplayName("五个分组为 null 时归一成空列表：前端直接遍历，不能给 null")
    void nullGroupsBecomeEmptyLists() {
        ImportDiff diff = new ImportDiff(1024L, ImportStrategy.SKIP, null, null, null, null, null);

        assertThat(diff.creates()).isNotNull().isEmpty();
        assertThat(diff.updates()).isNotNull().isEmpty();
        assertThat(diff.ignores()).isNotNull().isEmpty();
        assertThat(diff.deletes()).isNotNull().isEmpty();
        assertThat(diff.errors()).isNotNull().isEmpty();
        assertThat(diff.changeCount()).isZero();
    }

    @Test
    @DisplayName("变更条数只算新增+更新+删除：忽略项与错误行都不算")
    void changeCountExcludesIgnoresAndErrors() {
        ImportDiff diff = new ImportDiff(1024L, ImportStrategy.UPDATE,
            List.of(item("000001", null, Map.of("name", "A"), Map.of(), null)),
            List.of(item("000002", 22L, Map.of("name", "B"), Map.of("name", "b"), 3),
                item("000003", 23L, Map.of("name", "C"), Map.of("name", "c"), 1)),
            List.of(item("000004", 24L, Map.of(), Map.of(), 1)),
            List.of(item("000005", 25L, Map.of(), Map.of(), 1)),
            List.of(new ImportRowError(12, "工期", "不是数字")));

        // 1 新增 + 2 更新 + 1 删除 = 4；忽略的 1 条与 1 条错误行不计
        assertThat(diff.changeCount()).isEqualTo(4);
        assertThat(diff.ignores()).hasSize(1);
        assertThat(diff.errors()).hasSize(1);
    }

    @Test
    @DisplayName("五个分组都是不可变拷贝：预览生成后调用方再改自己的列表不跟进")
    void groupsAreImmutableCopies() {
        List<ImportDiff.DiffItem> creates = new ArrayList<>();
        creates.add(item("000001", null, Map.of(), Map.of(), null));

        ImportDiff diff = new ImportDiff(1024L, ImportStrategy.SKIP, creates, null, null, null,
            null);
        creates.add(item("000002", null, Map.of(), Map.of(), null));

        assertThat(diff.creates()).hasSize(1);
        assertThatThrownBy(() -> diff.creates().add(item("000003", null, Map.of(), Map.of(), null)))
            .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("差异条目的任务编号必填：没有编号就无法与文件行对应")
    void diffItemRequiresTaskId() {
        assertThatThrownBy(() -> item(null, null, Map.of(), Map.of(), null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("任务编号");
        assertThatThrownBy(() -> item("  ", null, Map.of(), Map.of(), null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("任务编号");
    }

    @Test
    @DisplayName("差异条目的字段映射为 null 时归一成空 Map，且都是不可变拷贝")
    void diffItemMapsAreNormalizedAndImmutable() {
        ImportDiff.DiffItem emptyMaps = item("000001", null, null, null, null);
        Map<String, String> changes = new LinkedHashMap<>();
        changes.put("plan_start", "2026-12-22T08:00");
        ImportDiff.DiffItem copied = item("000002", 22L, changes, null, 3);
        changes.put("plan_start", "改过的值");

        assertThat(emptyMaps.changes()).isNotNull().isEmpty();
        assertThat(emptyMaps.before()).isNotNull().isEmpty();
        // 预览里写的内容必须与用户看到的一致，不能被后续改动带跑
        assertThat(copied.changes()).containsEntry("plan_start", "2026-12-22T08:00");
        assertThatThrownBy(() -> copied.changes().put("x", "y"))
            .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> copied.before().put("x", "y"))
            .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("差异条目的字段映射保持插入顺序：界面字段行序每次刷新都变会被当成内容变了")
    void diffItemKeepsFieldOrder() {
        Map<String, String> changes = new LinkedHashMap<>();
        changes.put("plan_start", "a");
        changes.put("plan_finish", "b");
        changes.put("duration_minutes", "c");

        ImportDiff.DiffItem diffItem = item("000001", null, changes, null, null);

        assertThat(diffItem.changes().keySet())
            .containsExactly("plan_start", "plan_finish", "duration_minutes");
        // 新增项没有主键与版本：应用时据此走 insert 而不是 update
        assertThat(diffItem.taskPk()).isNull();
        assertThat(diffItem.expectedVersion()).isNull();
    }
}
