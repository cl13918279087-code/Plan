-- =============================================================
-- 我的视图（需求 4.17.4 / 切片 S-30c）
-- 数据库：PostgreSQL 15+
--
-- 设计口径（Q30-1 方案 A，2026-12-28 陈黎拍板）：
--   1) 视图**每人一份、只读**：owner_id 是唯一可见性边界，查询一律带 owner_id，
--      不存在「共享视图」的行，也不复用 plan_member 做可见性判断。
--      「只读」指别人存的视图你看不到也改不了；本人对自己那份可保存覆盖/删除。
--   2) criteria 存 jsonb 对象：内容是前端筛选条件的原样快照（S-30b 的序列化），
--      服务端只校验「是对象」，不解析字段——解析会让前端的条件形状变成后端的兼容负担，
--      以后前端加条件还要改后端。视图只是「条件的一坨」，取出来原样回给前端。
--   3) 唯一性：同一人在同一计划下视图名不重复（部分唯一索引只约束未删行，
--      删掉同名视图后可以重建，不必换名）。
-- =============================================================

CREATE TABLE plan_view (
    id          bigserial PRIMARY KEY,
    plan_id     bigint       NOT NULL,
    owner_id    bigint       NOT NULL,
    view_name   varchar(100) NOT NULL,
    criteria    jsonb        NOT NULL,
    created_at  timestamptz  NOT NULL DEFAULT now(),
    created_by  bigint       NOT NULL,
    updated_at  timestamptz  NOT NULL DEFAULT now(),
    updated_by  bigint       NOT NULL,
    deleted_at  timestamptz,
    CONSTRAINT ck_plan_view_name CHECK (length(btrim(view_name)) BETWEEN 1 AND 100),
    CONSTRAINT ck_plan_view_criteria CHECK (jsonb_typeof(criteria) = 'object')
);

-- 未删行同名唯一：软删后同名可重建（版本化不需要，视图是用户随手存的）
CREATE UNIQUE INDEX uk_plan_view_owner_name
    ON plan_view (plan_id, owner_id, view_name) WHERE deleted_at IS NULL;

-- 列视图只有一条 SQL：按计划 + 本人取未删行，按名字稳定排序
CREATE INDEX idx_plan_view_owner
    ON plan_view (plan_id, owner_id, view_name) WHERE deleted_at IS NULL;