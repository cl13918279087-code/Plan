package com.bank.cutplan.task.domain.query;

import java.util.Locale;

/**
 * 任务列表的分组小计（需求 V2.0 · 4.17.3，切片 S-06d）。
 *
 * <p>口径（与 {@code countPage} 同基数）：统计基数是**筛选后的全部任务**，
 * 不是当前分页的可见行；摘要行与子任务都计入（与列表条数一致）。
 * 若将来改成「只统计叶子任务」，这里与 countPage 必须一起改，否则页面上
 * 「N 条」与小计条数会对不上。
 *
 * @param groupBy             分组维度
 * @param key                 分组键（阶段/负责人是主键文本，状态是枚举名）；未填为 null（未分组桶）
 * @param count               组内任务条数
 * @param durationSumMinutes  组内工期合计（分钟）
 * @param progressWeightedPct 组内进度按工期加权后的百分比（0~100）
 */
public record TaskGroup(GroupBy groupBy, String key, int count,
                        long durationSumMinutes, int progressWeightedPct) {

    /**
     * 由原始求和值构造：进度加权 = Σ(工期×进度) / Σ工期。
     *
     * <p>Σ工期为 0（全是里程碑、或都未估工期）时百分比没有意义，定为 0：
     * 若在这里抛出，一个里程碑分组就会让整页报错；若回落到「算术平均进度」，
     * 又会在页面上显示一个看似正常的数字——那才是静默错误。
     *
     * @param groupBy      分组维度
     * @param key          分组键
     * @param count        条数
     * @param durationSum  工期合计（分钟）
     * @param weightedSum  Σ(工期×进度)
     * @return 分组小计
     */
    public static TaskGroup of(GroupBy groupBy, String key, int count,
                               long durationSum, long weightedSum) {
        int pct = 0;
        if (durationSum > 0) {
            pct = (int) Math.round((double) weightedSum / (double) durationSum);
            pct = Math.max(0, Math.min(100, pct));
        }
        return new TaskGroup(groupBy, key, count, durationSum, pct);
    }

    /**
     * 分组维度白名单：枚举名对外（Web 参数），列名对内（SQL 拼接）。
     *
     * <p>{@code CUSTOM_FIELD}（切片 S-40，需求 4.17.3 第 4 维度）没有固定列：分组键是
     * 自定义字段列键，必须由调用方另行传入（{@link TaskQueryPort#groupByCustom}）。
     * 这里不给它列名，是为了让「拿 column() 直接拼 SQL」的路径在自定义字段上失效——
     * 拼进用户传来的列键才是真事故。
     */
    public enum GroupBy {
        STAGE("stage_id"),
        OWNER("owner_id"),
        STATUS("status"),
        CUSTOM_FIELD(null);

        private final String column;

        GroupBy(String column) {
            this.column = column;
        }

        /**
         * 列名（仅白名单值，可直接进 SQL GROUP BY）。
         *
         * @return 列名；{@link #CUSTOM_FIELD} 返回 null（须走 {@code groupByCustom}）
         */
        public String column() {
            return column;
        }

        /**
         * 解析 Web 参数：大小写不敏感；拼错报 {@link IllegalArgumentException}
         * 由调用方翻成 E10001——静默按「不分组」处理会让用户以为分组没生效。
         *
         * @param raw 原文
         * @return 分组维度
         */
        public static GroupBy parse(String raw) {
            return GroupBy.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        }
    }
}
