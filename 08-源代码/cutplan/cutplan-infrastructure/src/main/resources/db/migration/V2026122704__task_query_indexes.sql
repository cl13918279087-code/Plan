-- S-06（需求 V2.0 · 4.17.1~4.17.3）：任务列表服务端筛选/排序/分页的支撑索引
--
-- 现状：GET /plans/{planId}/tasks 全量返回、按 (level, sort_no) 排。
-- 服务端筛选上线后，最热的四种筛选是「状态 / 负责人 / 阶段 / 锁定或里程碑」，
-- 一律带 plan_id + deleted_at IS NULL 前缀，并且默认按 sort_no 顺序翻页。
--
-- 为什么是 (plan_id, <筛选列>, sort_no) 而不是单列索引：
--   没有 sort_no 尾列时，过滤出几万行后仍要 Sort + 落盘才能取前 20 行；
--   把排序列带上，LIMIT 20 就能在索引上停下来。
-- 为什么是部分索引：软删行不参与列表，写进索引只会让索引变大、命中率变差。
-- 低基数列（is_milestone / time_locked）只索引 true 的行：
--   筛选「是里程碑」才需要索引，「不是里程碑」占绝大多数，走顺序扫描更省。
-- 刻意不为 is_critical 再建索引：S-01 已有 idx_task_critical(plan_id, is_critical)。

CREATE INDEX idx_task_filter_status ON task(plan_id, status, sort_no)
    WHERE deleted_at IS NULL;

CREATE INDEX idx_task_filter_owner ON task(plan_id, owner_id, sort_no)
    WHERE deleted_at IS NULL;

CREATE INDEX idx_task_filter_stage ON task(plan_id, stage_id, sort_no)
    WHERE deleted_at IS NULL;

CREATE INDEX idx_task_filter_milestone ON task(plan_id, sort_no)
    WHERE deleted_at IS NULL AND is_milestone = true;

CREATE INDEX idx_task_filter_locked ON task(plan_id, sort_no)
    WHERE deleted_at IS NULL AND time_locked = true;

COMMENT ON INDEX idx_task_filter_status IS 'S-06/4.17.1 按状态筛选 + 默认顺序翻页';
COMMENT ON INDEX idx_task_filter_owner IS 'S-06/4.17.1 按负责人筛选 + 默认顺序翻页';
COMMENT ON INDEX idx_task_filter_stage IS 'S-06/4.17.1 按阶段筛选 + 默认顺序翻页';
COMMENT ON INDEX idx_task_filter_milestone IS 'S-06/4.17.1 只看里程碑';
COMMENT ON INDEX idx_task_filter_locked IS 'S-06/4.17.1 只看锁定任务';

-- Q18（同对任务只允许一条依赖）由 V2026121201 的 uk_dep(predecessor_id, successor_id)
-- 与 ck_dep_type 已经兜住：本切片不新增依赖约束，只在切片文档登记「已存在」。
