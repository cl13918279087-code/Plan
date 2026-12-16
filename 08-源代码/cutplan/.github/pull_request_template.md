## 改了什么

<!-- 一句话概括；标题必须以任务编号开头，例如 `T-S5-11 补齐 M6 验收单签字页` -->

## 为什么改

<!-- 对应哪条任务编号 / 哪个缺陷（D-xx、R-xx）？不改会怎样？
     缺陷请写现象与根因，不要只贴报错。 -->

## 怎么验证

<!-- 不接受「本地跑通了」。写命令 + 关键输出，或贴断言。
     示例：
     - `mvn -o install -DskipITs` → BUILD SUCCESS，Tests run: 575, Failures: 0
     - `mvn -pl cutplan-infrastructure test -DskipITs=false -Dtest=GanttWindowQueryIT`
       → 6/6 通过，新增用例断言执行计划使用 idx_task_gantt_order
     - 手工：`curl -s -o /dev/null -w '%{http_code}' .../tasks/999999/lock` → 404（原为 200 + locked=false）
     未验证的项请明确写「未验证」及原因，不要写成「通过」。 -->

## 影响面

- [ ] 数据库 DDL（新增 Flyway 脚本：`V_________.sql`，**未修改任何历史脚本**）
- [ ] 对外接口（新增/变更的路径与方法：）
- [ ] 依赖方向 / 模块边界（架构规则变化需附 ADR）
- [ ] 配置项 / 环境变量（新增：）
- [ ] 无（纯内部重构或文档）

## 自测清单

- [ ] `mvn -T 1C clean install -DskipITs` 通过
- [ ] `mvn checkstyle:check` 通过
- [ ] `python3 scripts/tools/check_errorcode_args.py` 通过
- [ ] 涉及真库逻辑的，跑了对应 `*IT`（空库 + `-DskipITs=false`）
- [ ] 涉及 SQL 的，贴了 `EXPLAIN (ANALYZE, BUFFERS)`
- [ ] 新增行为有失败路径用例（不只是正常路径）
- [ ] 提交信息以任务编号开头，一个提交只做一件事
