package com.bank.cutplan.io.domain.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 导入差异预览（T-S4-05）。
 *
 * <p>预览回答的是「这份文件落到库里会改什么」：每一条都是
 * 「文件里的这一行」与「库里对应的任务」的对照结果，
 * 用户在点「应用」之前必须能逐条看清楚。
 *
 * <p>差异条目按动作分组而不是按文件行序：业务方关心的是
 * 「要新增多少、要改多少、要删多少」，逐行清单是细节。
 *
 * <p>不记录「预览时的计划版本」：{@code plan.plan_version} 是依赖图缓存键，
 * 业务写入不会推进它；拿它当并发护栏只会给出假的「版本不匹配」。
 * 真正的并发保护落在逐任务的 {@code expectedVersion} 上——那才是会被别人改动的状态。
 *
 * @param planId   计划
 * @param strategy 覆盖策略
 * @param creates  新增项
 * @param updates  更新项
 * @param ignores  忽略项
 * @param deletes  删除项（只在 REPLACE 策略下非空）
 * @param errors   无法生成差异的行（如父任务不存在、时间越界）
 */
public record ImportDiff(Long planId, ImportStrategy strategy,
                         List<DiffItem> creates, List<DiffItem> updates,
                         List<DiffItem> ignores, List<DiffItem> deletes,
                         List<ImportRowError> errors) {

    public ImportDiff {
        creates = creates == null ? List.of() : List.copyOf(creates);
        updates = updates == null ? List.of() : List.copyOf(updates);
        ignores = ignores == null ? List.of() : List.copyOf(ignores);
        deletes = deletes == null ? List.of() : List.copyOf(deletes);
        errors = errors == null ? List.of() : List.copyOf(errors);
    }

    /** 总变更条数（新增 + 更新 + 删除；忽略的不算变更）。 */
    public int changeCount() {
        return creates.size() + updates.size() + deletes.size();
    }

    /**
     * 差异条目。
     *
     * @param taskId          任务编号
     * @param taskPk          任务主键；新增项为 null
     * @param name            任务名称
     * @param changes         要写入的字段（字段名 → 新值）
     * @param before          变更前的字段值（字段名 → 旧值）
     * @param expectedVersion 预览时看到的任务版本；应用时版本对不上就报冲突
     */
    public record DiffItem(String taskId, Long taskPk, String name, Map<String, String> changes,
                           Map<String, String> before, Integer expectedVersion) {

        public DiffItem {
            if (taskId == null || taskId.isBlank()) {
                throw new IllegalArgumentException("差异条目的任务编号不能为空");
            }
            changes = changes == null ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(changes));
            before = before == null ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(before));
        }
    }
}
