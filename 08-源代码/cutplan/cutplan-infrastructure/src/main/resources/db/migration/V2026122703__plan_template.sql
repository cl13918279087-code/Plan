-- =============================================================
-- 计划模板（需求 4.22 / 切片 S-20a）
-- 数据库：PostgreSQL 15+
--
-- 设计口径：
--   1) 模板是「版本化快照」：同一 template_key 允许多个 version 并存，行写下后不再改
--      （改模板 = 追加新版本）。实例化读取某一版本的结构快照写入 plan/task，
--      此后不与该行保持引用，因此「改模板不影响已实例化计划」。
--   2) uk_plan_template_key_version 覆盖软删行：版本号永不复用，避免按 (key, version)
--      追溯历史时指向另一份内容。
--   3) structure 存 jsonb 对象：任务树骨架 + 默认成员/角色 + 默认日历 + 公式列定义，
--      见领域模型 PlanTemplateStructure（S-20b 落地）。
-- =============================================================

CREATE TABLE plan_template (
    id            bigserial PRIMARY KEY,
    template_key  varchar(64)  NOT NULL,
    template_name varchar(200) NOT NULL,
    version       integer      NOT NULL,
    structure     jsonb        NOT NULL,
    remark        varchar(1000),
    created_at timestamptz NOT NULL DEFAULT now(),
    created_by bigint NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT now(),
    updated_by bigint NOT NULL,
    deleted_at timestamptz,
    CONSTRAINT uk_plan_template_key_version UNIQUE (template_key, version),
    CONSTRAINT ck_plan_template_version CHECK (version >= 1),
    CONSTRAINT ck_plan_template_key CHECK (template_key ~ '^[A-Za-z0-9_-]{1,64}$'),
    CONSTRAINT ck_plan_template_structure CHECK (jsonb_typeof(structure) = 'object')
);

CREATE INDEX idx_plan_template_key ON plan_template(template_key) WHERE deleted_at IS NULL;
