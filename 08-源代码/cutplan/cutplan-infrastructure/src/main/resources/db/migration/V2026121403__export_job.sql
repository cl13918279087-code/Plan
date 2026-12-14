-- T-S4-03：异步导出任务。
--
-- 导出是重活（10 万行 Excel），放在请求里做会把连接池占满、
-- 网关超时，所以拆成「建任务 → 后台渲染 → 回写状态与文件令牌」三步。
--
-- 状态机：PENDING → RENDERING → SUCCEEDED / FAILED。
-- 失败只记 error_message，不重试：导出失败通常是模板或数据的问题，
-- 重试一万次也是同样的错。

CREATE TABLE export_job (
    id            bigserial PRIMARY KEY,
    plan_id       bigint NOT NULL,
    template_id   bigint,
    status        varchar(20) NOT NULL DEFAULT 'PENDING',
    file_token    varchar(100),
    total_rows    integer,
    error_message varchar(500),
    created_at    timestamptz NOT NULL DEFAULT now(),
    created_by    bigint NOT NULL,
    finished_at   timestamptz
);

CREATE INDEX idx_export_job_plan ON export_job(plan_id, id DESC);
