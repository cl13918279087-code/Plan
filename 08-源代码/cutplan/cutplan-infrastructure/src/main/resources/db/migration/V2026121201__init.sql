-- =============================================================
-- 投产分时计划系统 · 数据库基线脚本
-- 版本：V2026121201
-- 对应设计：DES-CUT-PLAN-001 V1.3 §6
-- 数据库：PostgreSQL 15+
-- 说明：本脚本为全量基线，禁止修改；后续变更一律新增版本。
-- =============================================================

-- ---------- 6.2 计划与日历 ----------

CREATE TABLE plan (
    id              bigserial PRIMARY KEY,
    plan_code       varchar(32)  NOT NULL,
    plan_name       varchar(200) NOT NULL,
    batch_no        varchar(32)  NOT NULL,
    cutover_start   timestamptz  NOT NULL,
    cutover_finish  timestamptz  NOT NULL,
    calendar_id     bigint       NOT NULL,
    status          varchar(20)  NOT NULL DEFAULT 'DRAFT',
    numbering_scope varchar(16)  NOT NULL DEFAULT 'GLOBAL',
    plan_version    bigint       NOT NULL DEFAULT 0,
    remark          varchar(1000),
    created_at timestamptz NOT NULL DEFAULT now(),
    created_by bigint NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT now(),
    updated_by bigint NOT NULL,
    deleted_at timestamptz,
    CONSTRAINT uk_plan_code UNIQUE (plan_code),
    CONSTRAINT ck_plan_numbering CHECK (numbering_scope = 'GLOBAL'),
    CONSTRAINT ck_plan_status CHECK (status IN ('DRAFT','REVIEW','APPROVED','ARCHIVED')),
    CONSTRAINT ck_plan_time CHECK (cutover_finish >= cutover_start)
);
CREATE INDEX idx_plan_status ON plan(status) WHERE deleted_at IS NULL;

CREATE TABLE plan_calendar (
    id           bigserial PRIMARY KEY,
    plan_id      bigint      NOT NULL REFERENCES plan(id),
    cal_name     varchar(100) NOT NULL,
    day_minutes  integer     NOT NULL DEFAULT 1440,
    work_week    smallint[]  NOT NULL DEFAULT '{1,2,3,4,5,6,7}',
    work_periods jsonb       NOT NULL DEFAULT '[]',
    holidays     date[]      NOT NULL DEFAULT '{}',
    created_at timestamptz NOT NULL DEFAULT now(),
    created_by bigint NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT now(),
    updated_by bigint NOT NULL,
    CONSTRAINT ck_cal_day_minutes CHECK (day_minutes BETWEEN 60 AND 1440)
);
CREATE INDEX idx_calendar_plan ON plan_calendar(plan_id);

CREATE TABLE plan_member (
    id         bigserial PRIMARY KEY,
    plan_id    bigint NOT NULL REFERENCES plan(id),
    user_id    bigint NOT NULL,
    role       varchar(20) NOT NULL,
    data_scope varchar(32),
    created_at timestamptz NOT NULL DEFAULT now(),
    created_by bigint NOT NULL,
    CONSTRAINT uk_plan_member UNIQUE (plan_id, user_id),
    CONSTRAINT ck_member_role CHECK (role IN ('OWNER','EDITOR','VIEWER','AUDITOR'))
);

-- ---------- 6.3 任务主表 ----------

CREATE TABLE task (
    id                bigserial PRIMARY KEY,
    task_id           char(6)      NOT NULL,
    plan_id           bigint       NOT NULL REFERENCES plan(id),
    parent_id         bigint       REFERENCES task(id),
    wbs_code          varchar(100) NOT NULL,
    sort_no           integer      NOT NULL,
    level             smallint     NOT NULL,
    is_summary        boolean      NOT NULL DEFAULT false,
    name              varchar(500) NOT NULL,
    stage_id          bigint,
    system_id         bigint,
    plan_start        timestamptz,
    plan_finish       timestamptz,
    duration_minutes  integer      NOT NULL DEFAULT 0,
    duration_unit     varchar(10),
    calendar_id       bigint,
    is_milestone      boolean      NOT NULL DEFAULT false,
    time_locked       boolean      NOT NULL DEFAULT false,
    constraint_type   varchar(10)  NOT NULL DEFAULT 'ASAP',
    constraint_date   timestamptz,
    status            varchar(20)  NOT NULL DEFAULT 'NOT_STARTED',
    progress          smallint     NOT NULL DEFAULT 0,
    owner_id          bigint,
    executor_ids      bigint[]     NOT NULL DEFAULT '{}',
    remark            varchar(2000),
    version           integer      NOT NULL DEFAULT 0,
    created_at timestamptz NOT NULL DEFAULT now(),
    created_by bigint NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT now(),
    updated_by bigint NOT NULL,
    deleted_at timestamptz,

    CONSTRAINT ck_task_id_fmt   CHECK (task_id ~ '^[0-9]{6}$'),
    CONSTRAINT ck_duration      CHECK (duration_minutes >= 0),
    CONSTRAINT ck_progress      CHECK (progress BETWEEN 0 AND 100),
    CONSTRAINT ck_milestone_dur CHECK (NOT is_milestone OR duration_minutes = 0),
    CONSTRAINT ck_time_order    CHECK (plan_finish IS NULL OR plan_start IS NULL
                                       OR plan_finish >= plan_start),
    CONSTRAINT ck_level         CHECK (level BETWEEN 1 AND 8),
    CONSTRAINT ck_wbs_fmt       CHECK (wbs_code ~ '^[0-9]+(\.[0-9]+)*$'),
    CONSTRAINT ck_status        CHECK (status IN ('NOT_STARTED','IN_PROGRESS','DONE','BLOCKED','CANCELLED'))
);

-- 唯一性：按计划 + 编号（GLOBAL 模式下由生成器保证全表不重号）
CREATE UNIQUE INDEX uk_task_plan_taskid ON task(plan_id, task_id) WHERE deleted_at IS NULL;
CREATE INDEX idx_task_parent   ON task(plan_id, parent_id, sort_no) WHERE deleted_at IS NULL;
CREATE INDEX idx_task_wbs      ON task(plan_id, wbs_code varchar_pattern_ops) WHERE deleted_at IS NULL;
CREATE INDEX idx_task_time     ON task(plan_id, plan_start, plan_finish) WHERE deleted_at IS NULL;
CREATE INDEX idx_task_owner    ON task(owner_id) WHERE deleted_at IS NULL;
CREATE INDEX idx_task_executor ON task USING gin(executor_ids);
-- 全系统编号唯一（DD-1）：任何未删除任务编号不得重复，跨计划亦然
CREATE UNIQUE INDEX uk_task_taskid_global ON task(task_id) WHERE deleted_at IS NULL;

-- ---------- 6.4 依赖表 ----------

CREATE TABLE dependency (
    id              bigserial PRIMARY KEY,
    plan_id         bigint  NOT NULL REFERENCES plan(id),
    predecessor_id  bigint  NOT NULL REFERENCES task(id),
    successor_id    bigint  NOT NULL REFERENCES task(id),
    dep_type        char(2) NOT NULL DEFAULT 'FS',
    lag_minutes     integer NOT NULL DEFAULT 0,
    created_at timestamptz NOT NULL DEFAULT now(),
    created_by bigint NOT NULL,

    CONSTRAINT ck_dep_type  CHECK (dep_type = 'FS'),
    CONSTRAINT ck_dep_self  CHECK (predecessor_id <> successor_id),
    CONSTRAINT uk_dep       UNIQUE (predecessor_id, successor_id)
);
CREATE INDEX idx_dep_plan ON dependency(plan_id);
CREATE INDEX idx_dep_pred ON dependency(predecessor_id);
CREATE INDEX idx_dep_succ ON dependency(successor_id);

-- ---------- 6.5 编号与结构日志 ----------

CREATE TABLE task_id_void (
    id          bigserial PRIMARY KEY,
    scope_key   varchar(64) NOT NULL,
    task_id     char(6)     NOT NULL,
    reason      varchar(50) NOT NULL,
    operator_id bigint      NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT uk_void UNIQUE (scope_key, task_id),
    CONSTRAINT ck_void_reason CHECK (reason IN ('MANUAL_SKIP','DELETED','MIGRATED'))
);

CREATE TABLE wbs_change_log (
    id          bigserial PRIMARY KEY,
    plan_id     bigint NOT NULL,
    task_pk     bigint NOT NULL,
    action      varchar(20) NOT NULL,
    old_parent  bigint,
    new_parent  bigint,
    old_wbs     varchar(100),
    new_wbs     varchar(100),
    operator_id bigint NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT ck_wbslog_action CHECK (action IN ('CREATE','MOVE','PROMOTE','DEMOTE','REORDER','DELETE'))
);
CREATE INDEX idx_wbslog_plan_time ON wbs_change_log(plan_id, created_at DESC);

-- ---------- 6.6 变更集与基线 ----------

CREATE TABLE sch_change_set (
    id            bigserial PRIMARY KEY,
    plan_id       bigint NOT NULL,
    cause         varchar(20) NOT NULL,
    summary       varchar(500) NOT NULL,
    item_count    integer NOT NULL,
    reversed_from bigint,
    undone_by     bigint,
    operator_id   bigint NOT NULL,
    created_at    timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT uk_change_undone UNIQUE (undone_by),
    CONSTRAINT ck_change_cause CHECK (cause IN ('MANUAL','CASCADE','CONSTRAINT','IMPORT','UNDO'))
);
CREATE INDEX idx_change_plan_time ON sch_change_set(plan_id, created_at DESC, id DESC);

CREATE TABLE sch_change_item (
    id            bigserial PRIMARY KEY,
    change_set_id bigint NOT NULL REFERENCES sch_change_set(id),
    task_pk       bigint NOT NULL,
    field         varchar(40) NOT NULL,
    before_value  text,
    after_value   text,
    after_version integer NOT NULL,
    CONSTRAINT ck_change_field CHECK (field IN ('plan_start','plan_finish','duration_minutes'))
);
CREATE INDEX idx_change_item_cs   ON sch_change_item(change_set_id);
CREATE INDEX idx_change_item_task ON sch_change_item(task_pk);

CREATE TABLE sch_baseline (
    id            bigserial PRIMARY KEY,
    plan_id       bigint NOT NULL,
    baseline_no   integer NOT NULL,
    snapshot      jsonb NOT NULL,
    task_count    integer NOT NULL,
    status        varchar(10) NOT NULL DEFAULT 'ACTIVE',
    published_by  bigint NOT NULL,
    published_at  timestamptz NOT NULL DEFAULT now(),
    revoked_by    bigint,
    revoked_at    timestamptz,
    revoke_reason varchar(500),
    CONSTRAINT uk_baseline_no UNIQUE (plan_id, baseline_no),
    CONSTRAINT ck_baseline_status CHECK (status IN ('ACTIVE','REVOKED')),
    CONSTRAINT ck_baseline_revoke CHECK (
        (status = 'ACTIVE'  AND revoked_by IS NULL AND revoked_at IS NULL AND revoke_reason IS NULL)
     OR (status = 'REVOKED' AND revoked_by IS NOT NULL AND revoked_at IS NOT NULL
         AND revoke_reason IS NOT NULL AND length(btrim(revoke_reason)) > 0))
);
CREATE UNIQUE INDEX uk_baseline_active ON sch_baseline(plan_id) WHERE status = 'ACTIVE';

-- ---------- 6.7 自定义列 ----------

CREATE TABLE meta_custom_field (
    id            bigserial PRIMARY KEY,
    field_key     varchar(50) NOT NULL,
    field_name    varchar(100) NOT NULL,
    field_type    varchar(20) NOT NULL,
    field_scope   varchar(20) NOT NULL,
    plan_id       bigint,
    is_required   boolean NOT NULL DEFAULT false,
    default_value varchar(500),
    validation    jsonb,
    formula_expr  text,
    decimals      smallint NOT NULL DEFAULT 0,
    sort_no       integer NOT NULL DEFAULT 0,
    formula_version integer NOT NULL DEFAULT 1,
    created_at timestamptz NOT NULL DEFAULT now(),
    created_by bigint NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT now(),
    updated_by bigint NOT NULL,
    deleted_at timestamptz,
    CONSTRAINT uk_field_key UNIQUE (plan_id, field_key),
    CONSTRAINT ck_field_type CHECK (field_type IN ('NUMBER','TEXT','DATE','DURATION','FORMULA','SELECT')),
    CONSTRAINT ck_field_scope CHECK (field_scope IN ('PLAN','TASK','TEMPLATE')),
    CONSTRAINT ck_field_plan CHECK (field_scope <> 'PLAN' OR plan_id IS NOT NULL),
    CONSTRAINT ck_decimals CHECK (decimals BETWEEN 0 AND 2)
);

CREATE TABLE task_custom_value (
    task_pk    bigint NOT NULL PRIMARY KEY REFERENCES task(id),
    plan_id    bigint NOT NULL,
    values     jsonb  NOT NULL DEFAULT '{}',
    updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX idx_custom_values_gin ON task_custom_value USING gin(values jsonb_path_ops);

-- ---------- 6.8 审计与集成 ----------

CREATE TABLE audit_log (
    id          bigserial,
    plan_id     bigint,
    module      varchar(30) NOT NULL,
    action      varchar(50) NOT NULL,
    target_type varchar(30),
    target_id   varchar(64),
    before_data jsonb,
    after_data  jsonb,
    operator_id bigint NOT NULL,
    operator_ip inet,
    trace_id    varchar(64),
    result      varchar(10) NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (id, created_at),
    CONSTRAINT ck_audit_result CHECK (result IN ('SUCCESS','FAIL'))
) PARTITION BY RANGE (created_at);

CREATE TABLE audit_log_202612 PARTITION OF audit_log
    FOR VALUES FROM ('2026-12-01') TO ('2027-01-01');
CREATE TABLE audit_log_202701 PARTITION OF audit_log
    FOR VALUES FROM ('2027-01-01') TO ('2027-02-01');
CREATE INDEX idx_audit_plan_time ON audit_log(plan_id, created_at DESC);

CREATE OR REPLACE FUNCTION deny_mutation() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'audit_log is append-only';
END; $$ LANGUAGE plpgsql;

CREATE TRIGGER trg_audit_no_update BEFORE UPDATE OR DELETE ON audit_log
    FOR EACH ROW EXECUTE FUNCTION deny_mutation();

CREATE TABLE io_export_template (
    id           bigserial PRIMARY KEY,
    template_name varchar(100) NOT NULL,
    plan_id      bigint,
    file_token   varchar(100) NOT NULL,
    anchor_cell  varchar(10) NOT NULL DEFAULT 'A5',
    header_row   integer NOT NULL DEFAULT 4,
    fingerprint  varchar(64) NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    created_by bigint NOT NULL
);

CREATE TABLE io_mapping_config (
    id            bigserial PRIMARY KEY,
    template_id   bigint NOT NULL REFERENCES io_export_template(id),
    mapping_json  jsonb  NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    created_by bigint NOT NULL
);

CREATE TABLE io_import_job (
    id           bigserial PRIMARY KEY,
    plan_id      bigint NOT NULL,
    file_token   varchar(100) NOT NULL,
    status       varchar(20) NOT NULL,
    strategy     varchar(10) NOT NULL,
    total_rows   integer,
    error_rows   integer,
    errors       jsonb,
    preview_token varchar(64),
    created_at timestamptz NOT NULL DEFAULT now(),
    created_by bigint NOT NULL,
    CONSTRAINT ck_import_status CHECK (status IN ('PENDING','PARSING','PREVIEW','APPLIED','FAILED')),
    CONSTRAINT ck_import_strategy CHECK (strategy IN ('SKIP','UPDATE','REPLACE'))
);
CREATE INDEX idx_import_plan_time ON io_import_job(plan_id, created_at DESC);

-- ---------- 8.5 本地消息表 ----------

CREATE TABLE msg_outbox (
    id            bigserial PRIMARY KEY,
    topic         varchar(64) NOT NULL,
    payload       jsonb       NOT NULL,
    status        varchar(16) NOT NULL DEFAULT 'PENDING',
    retry_count   integer     NOT NULL DEFAULT 0,
    next_retry_at timestamptz NOT NULL DEFAULT now(),
    created_at    timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT ck_outbox_status CHECK (status IN ('PENDING','SENT','FAILED'))
);
CREATE INDEX idx_outbox_pending ON msg_outbox(next_retry_at) WHERE status = 'PENDING';

-- ---------- 6.9 序列 ----------

CREATE SEQUENCE task_id_seq_global START 1 INCREMENT 1 MAXVALUE 999999 CACHE 1;
