-- T-S4-07：审计表分区维护。
--
-- audit_log 按 created_at 做范围分区，且**没有默认分区**：跨月后若没有对应分区，
-- 审计写入会整体失败（no partition of relation "audit_log" found for row），
-- 而审计写入与业务同事务，一失败整笔业务跟着回滚。
--
-- 所以分区必须提前建好，而不是等报错再补。这里把建分区的动作做成函数：
-- 迁移脚本只跑一次，而分区是每月都要补的，函数能被定时任务反复调用（幂等）。

CREATE OR REPLACE FUNCTION ensure_audit_partition(p_month date) RETURNS boolean AS $$
DECLARE
    v_start date := date_trunc('month', p_month)::date;
    v_end   date := (date_trunc('month', p_month) + interval '1 month')::date;
    v_name  text := 'audit_log_' || to_char(v_start, 'YYYYMM');
BEGIN
    -- 已存在就跳过：函数会被定时任务反复调用，必须幂等
    IF EXISTS (SELECT 1 FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
               WHERE c.relname = v_name AND n.nspname = current_schema()) THEN
        RETURN false;
    END IF;
    EXECUTE format('CREATE TABLE %I PARTITION OF audit_log FOR VALUES FROM (%L) TO (%L)',
                   v_name, v_start, v_end);
    RETURN true;
END;
$$ LANGUAGE plpgsql;

-- 预建当前月起往后 4 个月的分区：够覆盖到定时任务接手
SELECT ensure_audit_partition((date_trunc('month', current_date) + interval '0 month')::date);
SELECT ensure_audit_partition((date_trunc('month', current_date) + interval '1 month')::date);
SELECT ensure_audit_partition((date_trunc('month', current_date) + interval '2 month')::date);
SELECT ensure_audit_partition((date_trunc('month', current_date) + interval '3 month')::date);
