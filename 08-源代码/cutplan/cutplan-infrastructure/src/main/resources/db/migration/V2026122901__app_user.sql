-- =============================================================
-- 用户姓名（需求 4.15.1 操作人可读化 / 切片 S-39，陈黎 2026-12-29 定 A+C）
-- 数据库：PostgreSQL 15+
--
-- 设计口径：
--   1) 只做「编号 → 姓名」的映射，不是权限系统：不存角色、部门、状态，
--      也不与 plan_member 建外键（plan_member 存的是 user_id，可能来自旧数据里
--      并未在本表出现过的编号，建外键会让历史成员的姓名永远补不上）。
--   2) source 只认两个值：GATEWAY（请求头透传自动 upsert）/ MANUAL（维护页改名）。
--      姓名来源一旦混不清，改名之后会被下一次请求头静默覆写而看不出是谁改的。
--   3) 姓名长度 1..64 由库约束兜底：空姓名写进来会让检查器显示空白而不是回落编号。
-- =============================================================

CREATE TABLE app_user (
    user_id    bigint       PRIMARY KEY,
    user_name  varchar(64)  NOT NULL,
    source     varchar(16)  NOT NULL DEFAULT 'GATEWAY',
    updated_at timestamptz  NOT NULL DEFAULT now(),
    CONSTRAINT ck_app_user_name CHECK (length(btrim(user_name)) BETWEEN 1 AND 64),
    CONSTRAINT ck_app_user_source CHECK (source IN ('GATEWAY', 'MANUAL'))
);

-- 按姓名反查（维护页搜索用）：仅姓名，不建函数索引，模糊查询走不上但数据量小
CREATE INDEX idx_app_user_name ON app_user (user_name);
