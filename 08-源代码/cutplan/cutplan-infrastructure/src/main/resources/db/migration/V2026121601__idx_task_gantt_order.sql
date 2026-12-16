-- R-07 甘特视窗取数的排序索引
--
-- 问题是「排序」而不是「过滤」：idx_task_time 是 (plan_id, plan_start, plan_finish)，
-- 能过滤但供不出 ORDER BY plan_start, wbs_code 的完整顺序，10 万行时 PG 只能
-- 全计划取出再排。实测（100001 行 / 视窗覆盖全时段）：
--   LIMIT 200 OFFSET 0     : 36.5ms  → 0.12ms（Gather Merge + top-N heapsort → Index Scan）
--   LIMIT 200 OFFSET 50000 : 456ms   → 18.9ms（external merge 落盘 3328kB → 索引直读）
-- 深翻页那一条才是真痛点：用户把时间轴拉宽后滚到中段，旧路径每次都要排 10 万行并写盘。
--
-- 为什么是 wbs_code 而不是 sort_no：实际 SQL（TaskMapper.findByPlanWindow）按
-- plan_start, wbs_code 排，缺陷清单里记的 sort_no 与代码不符，以代码为准。
-- 为什么不再加 plan_finish：它只用于 WHERE 过滤，查询要取全部展示列，回表不可避免；
-- 把 finish 放进索引只会让索引变大而无法换到 index-only，不划算。
CREATE INDEX idx_task_gantt_order ON task(plan_id, plan_start, wbs_code)
    WHERE deleted_at IS NULL;

COMMENT ON INDEX idx_task_gantt_order IS 'R-07 甘特视窗按 plan_start, wbs_code 排序取数';
