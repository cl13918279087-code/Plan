# -*- coding: utf-8 -*-
"""回填 T-S4-04 的任务清单与项目记忆。"""
import io

TASK = '/Users/clzxr/Cework/MyWorkspace/投产分时计划/07-实施计划/投产分时计划系统_实施任务清单_V1.0.md'
MEM = '/Users/clzxr/Cework/MyWorkspace/投产分时计划/PROJECT_MEMORY.md'

old_task = "- [ ] **T-S4-04** 导入解析（表头归一、类型转换、错误行收集 ≤200 条）｜交付：ImportService.parse｜4 人日｜依赖：T-S4-01｜验收：缺列整体拒绝，错行不中断"

new_task = (
    "- [x] **T-S4-04** 导入解析（表头归一、类型转换、错误行收集 ≤200 条）｜交付：ImportService.parse｜4 人日｜依赖：T-S4-01｜验收：缺列整体拒绝，错行不中断"
    "（完成 2026-12-14，`（本次提交）`。领域：`ImportJob`（参数拆 Request/State/Created 三段）+ `ImportStatus`（PENDING/PARSING/PREVIEW/APPLIED/FAILED）、"
    "`ImportStrategy`（SKIP/UPDATE/REPLACE）、`ImportHeaders`（**表头归一：去空白 → 去括号（含全角）→ 英文小写**，所以「计划开始（工作日）」与「计划开始(工作日)」认成同一个表头；"
    "业务方改个括号就得重配映射是不能接受的）、`ImportValueConverter`（按字段类型转，**转不动就报错不静默兜底**——把「2.5 天」悄悄当成 2 分钟写进库比导入失败严重得多）、"
    "`ImportRow`/`ImportRowError`/`ImportParseResult`、端口 `ImportFileReader`/`ImportJobRepository`。"
    "应用层 `ImportService`：解析**刻意不加事务**——解析失败要把任务置 FAILED，而抛异常会回滚同事务里的状态更新，正好把最该留下的失败原因抹掉；"
    "三条规矩全落地：① **缺必填列整体拒绝**（E30601，不逐行报错：缺了关键列，逐行报错会让业务方以为「只有几行有问题」，实际整份文件都用不了）；"
    "② **错行不中断**（一行类型转不过去只记这一行，其余照常解析）；③ **错误最多收 200 条**（坏文件动辄上千行错误，全收会把响应体撑爆）。"
    "解析结果放 Redis 预览令牌（5 分钟过期）而不是任务表 jsonb——几千行行数据塞进任务表会让那一行很重，查任务列表时全被拖出来。"
    "基础设施：`ImportJobMapper`（errors 显式 `CAST(... AS jsonb)`、读取 `::text`）+ `MyBatisImportJobRepository`、`PoiImportFileReader`（**空行保留占位不跳**——错误提示里的行号必须是 Excel 里看到的那一行，第 12 行不能报成第 7 行）、"
    "`LocalObjectStorage` 复用（导入键 `imports/{planId}/…`）。接口 A-17 `POST /api/v1/plans/{planId}/imports`（multipart，**strategy 必填无默认值**：默认「不覆盖」易被当成「覆盖」用错，默认「覆盖」会直接毁掉现有计划）。"
    "新增错误码 E30610（404 导入任务不存在），按规矩先改设计 §10.2 再跑 `scripts/gen_errorcode.py`（现 62 个码）。"
    "测试 36 例：领域 15（表头归一 6 + 类型转换 9）+ 应用层 12（**错误行号按 Excel 行号报**、表头不在第一行也能认出、错误 200 条截断、缺列置 FAILED）+ 基础设施单测 3（日期/数字/文本/布尔读出、**编号前导零不丢**、空行不错位）+ 真库 IT 4（**jsonb 往返**）+ 控制器契约 2。后端 562 例全绿）")

s = io.open(TASK, encoding='utf-8').read()
assert old_task in s
s = s.replace(old_task, new_task)
io.open(TASK, 'w', encoding='utf-8').write(s)

old_mem = "- T-S4-04 导入解析 —— 未开始"
new_mem = (
    "- T-S4-04 导入解析 —— ✅ `（本次提交）`（领域 `ImportJob`+`ImportHeaders`（表头归一）+`ImportValueConverter`（类型转换不兜底）；"
    "应用 `ImportService`（**刻意不加事务**：失败置 FAILED 不能被回滚抹掉）；缺必填列整体拒绝 E30601、错行不中断、错误 ≤200 条；"
    "解析结果存 Redis 预览令牌（5 分钟）不落 jsonb；基础设施 `ImportJobMapper`（jsonb 往返）+ `PoiImportFileReader`（空行不错位）；接口 A-17。新增 E30610。36 例，后端 562 例）")
s = io.open(MEM, encoding='utf-8').read()
assert old_mem in s
s = s.replace(old_mem, new_mem)

old_chain = "S4：`8fcc527` T-S4-03 →"
new_chain = "S4：`（本次提交）` T-S4-04 → `8fcc527` T-S4-03 →"
assert old_chain in s
s = s.replace(old_chain, new_chain)

old_next = ("T-S4-01/02/03/06/07/09 已完成；接着按 "
            "**T-S4-04/05（导入）→ T-S4-08（巡检）→ T-S4-10（M5 验收）** 推进。")
new_next = ("T-S4-01/02/03/04/06/07/09 已完成；接着按 "
            "**T-S4-05（导入应用）→ T-S4-08（巡检）→ T-S4-10（M5 验收）** 推进。")
assert old_next in s
s = s.replace(old_next, new_next)
io.open(MEM, 'w', encoding='utf-8').write(s)
print("ok")
