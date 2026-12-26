-- S-01（需求 V2.0）：任务排程派生字段 + 实际时间 + 截止 + 非活动 + 时间来源
--
-- 背景见《需求说明书 V2.0》4.13 / 4.14.2 / 4.23 / 4.24 / 4.26 与《需求 V2.0 实施计划 V1.0》S-01。
--
-- 为什么这些字段一起加（而不是各切片各加一次）：
--   它们都属于「任务上多出来的状态」，共用同一张表、同一次 DDL，拆成五次迁移会让
--   每次都要重写 MyBatis 映射并各跑一轮 10 万行 IT；而且这些字段之间没有依赖顺序。
--
-- 默认值必须「不改变现有行为」：
--   is_critical=false / total_float_minutes=NULL / active=true / time_source='SCHEDULED'
--   存量 10 万行因此无需回填，迁移可在毫秒级完成（PG 11+ 常量默认值只改元数据）。
--
-- 刻意不加 progress_source：进度汇总的来源（自身 vs 子任务聚合）可由 is_summary 推导，
-- 落库会多一个可能与 is_summary 打架的冗余状态——这类冗余正是静默不一致的来源。

ALTER TABLE task
    ADD COLUMN is_critical         boolean     NOT NULL DEFAULT false,
    ADD COLUMN total_float_minutes integer,
    ADD COLUMN actual_start        timestamptz,
    ADD COLUMN actual_finish       timestamptz,
    ADD COLUMN deadline            timestamptz,
    ADD COLUMN active              boolean     NOT NULL DEFAULT true,
    ADD COLUMN time_source         varchar(10) NOT NULL DEFAULT 'SCHEDULED',
    ADD COLUMN time_source_by      bigint,
    ADD COLUMN time_source_at      timestamptz;

ALTER TABLE task
    ADD CONSTRAINT ck_time_source   CHECK (time_source IN ('SCHEDULED', 'MANUAL')),
    -- 实际完成不能早于实际开始：写反了会让「实际工期」算出负数，且不报错
    ADD CONSTRAINT ck_actual_order  CHECK (actual_finish IS NULL OR actual_start IS NULL
                                           OR actual_finish >= actual_start);

COMMENT ON COLUMN task.is_critical         IS 'S-01/4.13 是否在关键路径上（TF=0）；负时差记 total_float_minutes<0 但不置 true';
COMMENT ON COLUMN task.total_float_minutes IS 'S-01/4.13 总时差（分钟，按工作日计）；NULL=尚未计算';
COMMENT ON COLUMN task.actual_start        IS 'S-01/4.14.2 实际开始（人工修正需审计）';
COMMENT ON COLUMN task.actual_finish       IS 'S-01/4.14.2 实际完成';
COMMENT ON COLUMN task.deadline            IS 'S-01/4.24 截止日期：只做校验与预警，不参与排程';
COMMENT ON COLUMN task.active              IS 'S-01/4.23 非活动任务（false）不参与正推/关键路径/汇总';
COMMENT ON COLUMN task.time_source         IS 'S-01/4.26 SCHEDULED=系统推算 / MANUAL=人工指定（按 MSO 约束建模）';
COMMENT ON COLUMN task.time_source_by      IS 'S-01/4.26 人工指定时间的操作人';
COMMENT ON COLUMN task.time_source_at      IS 'S-01/4.26 人工指定时间的时间点';

-- 关键路径筛选（S-06 的筛选入口会按 is_critical 过滤，且只查未删行）
CREATE INDEX idx_task_critical ON task(plan_id, is_critical)
    WHERE deleted_at IS NULL;

-- 截止日期预警（S-14 用；部分索引，避免把没有截止日期的 10 万行也索引进来）
CREATE INDEX idx_task_deadline ON task(plan_id, deadline)
    WHERE deleted_at IS NULL AND deadline IS NOT NULL;
