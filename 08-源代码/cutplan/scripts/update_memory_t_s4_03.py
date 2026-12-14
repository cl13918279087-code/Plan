# -*- coding: utf-8 -*-
"""回填 PROJECT_MEMORY.md 的 T-S4-03 条目与下一步。"""
import io

P = '/Users/clzxr/Cework/MyWorkspace/投产分时计划/PROJECT_MEMORY.md'
s = io.open(P, encoding='utf-8').read()

old2 = "- T-S4-03 异步导出任务（10 万行 ≤60s）—— 未开始"
new2 = ("- T-S4-03 异步导出任务 —— ✅ `（本次提交）`（迁移 `V2026121403` export_job 表；领域 `ExportJob`+状态机+`PlanExporter`/`ObjectStorage` 端口；"
        "应用 `ExportService`（start 同事务建任务+写出箱消息，渲染不放事务里）；基础设施 `ExportJobMapper`（状态推进条件更新）+ `LocalObjectStorage` + `DefaultPlanExporter`；"
        "`adapter-job` `ExportJobWorker`；接口 A-15/A-16。**MinIO 适配器留到 S5-01**（真实凭据才有）。新增 23 例，后端 526 例）")
assert old2 in s
s = s.replace(old2, new2)

old3 = "S4：`edfaaff` T-S4-02 →"
new3 = "S4：`（本次提交）` T-S4-03 → `edfaaff` T-S4-02 →"
assert old3 in s
s = s.replace(old3, new3)

old4 = ("T-S4-06、T-S4-07、T-S4-09 已完成；接着按 **T-S4-01/02/03（导出）→ "
        "T-S4-04/05（导入）→ T-S4-08（巡检）→ T-S4-10（M5 验收）** 推进。")
new4 = ("T-S4-01/02/03/06/07/09 已完成；接着按 "
        "**T-S4-04/05（导入）→ T-S4-08（巡检）→ T-S4-10（M5 验收）** 推进。")
assert old4 in s, "next-step line not matched"
s = s.replace(old4, new4)

io.open(P, 'w', encoding='utf-8').write(s)
print("ok")
