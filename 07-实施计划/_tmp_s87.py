# -*- coding: utf-8 -*-
p = '投产分时计划系统_遗留问题台账_V1.0.md'
s = open(p, encoding='utf-8').read()
row = '| V1.260 | 2026-12-31 17:15 | **需求 V2.0 实施 · 切片 S-87（用户名录取名/列表补身份门槛，后端缺陷修复）**：队列无 TODO，续查不在计划级授权范围内的共享数据接口。`GET /api/v1/users/names?ids=`（各面板取名）与 `GET /api/v1/users?page=&size=`（维护页分页）都不读 `X-User-Id`、服务层不校验调用人 → 匿名即可按编号猜姓名或翻页枚举整张 `app_user`（改名 PUT 早在 S-39a2 就有 operatorId<=0 → E10002，两读口是漏网）。修：`UserNameService.names(ids, operatorId)` / `list(page, size, operatorId)` 开头 `operatorId<=0 → E10002`（与 S-83/S-84 同口径：只要求已认证，不引入全局角色），门槛置于参数校验与触库之前（匿名带非法 ids / 越界 page 仍只得 E10002）；控制器读 `X-User-Id` 交 `parseUser`（缺失/非数字退 0）。前端 `client.ts` 本就统一带该头，零改动；不改契约与响应结构。用例 +2：`UserNameServiceTest` 6→7（0/-1、匿名带非法 ids、`list(0,0,-5)` 先判身份且不触库）、`UserControllerTest` 3→4（缺头/非数字退 0、E10002 透 401）。全量 `mvn -o verify -DskipITs=false`：七模块 **2110** 例（2108→2110）0 失败 0 跳过 / 行覆盖 **97.47%**（9794/10048）；前端零改动沿用 654 例 / 74 文件；无 DDL。余 G-50-1（S-82 WAIT-Q）/ G-83-1 / G-84-2（S-85 WAIT-Q） | 2110(后端)/654(前端) | 97.47% |\n'
assert 'V1.260' not in s
s = s.rstrip('\n') + '\n' + row
open(p, 'w', encoding='utf-8').write(s)

p2 = '二期质量_推进队列.md'
q = open(p2, encoding='utf-8').read()
anchor = '| S-86 | DONE | 安全加固 |'
i = q.index(anchor)
j = q.index('\n', i) + 1
new = '| S-87 | DONE | 安全加固 | **用户名录两读口补身份门槛**：`GET /api/v1/users/names` 与 `GET /api/v1/users` 不读 `X-User-Id`、不校验调用人 → 匿名可猜姓名/翻页枚举整表；`UserNameService.names/list` 增 `operatorId` 开头 `<=0 → E10002`（先于参数校验与触库），控制器读头交 `parseUser`；前端零改动；+2 例 | 16k / 16 | 完成 2026-12-31 17:15：后端 2108→**2110** 例 0 失败 0 跳过 / 行覆盖 97.47%（9794/10048）；无 DDL；含残留恢复（`/tmp/resume-20261231-1640.patch`）；余 G-50-1（S-82 WAIT-Q）/ G-83-1 / G-84-2（S-85 WAIT-Q） | 无决策依赖 |\n'
q = q[:j] + new + q[j:]
q = q.replace('- 最近提交：`S-86` 批量锁状态补计划级授权（关闭 G-86-1；后端 2104→2108 例 / 97.47%，前端零改动 654 例 / 74 文件，2026-12-31 已推送 origin/develop）；前一条为 `S-84` 模板实例化补身份门槛',
              '- 最近提交：`S-87` 用户名录取名/列表补身份门槛（后端 2108→2110 例 / 97.47%，前端零改动 654 例 / 74 文件，2026-12-31 已推送 origin/develop）；前一条为 `S-86` 批量锁状态补计划级授权')
q = q.replace('- 用例：前端 **654**（最近代码切片 S-80，74 文件，`vue-tsc` 通过）；后端 **2108** 全量 0 失败 0 跳过（S-86 `mvn -o verify -DskipITs=false`，七模块 813+511+245+225+285+15+14）',
              '- 用例：前端 **654**（最近代码切片 S-80，74 文件，`vue-tsc` 通过）；后端 **2110** 全量 0 失败 0 跳过（S-87 `mvn -o verify -DskipITs=false`，七模块 813+512+245+225+286+15+14）')
q = q.replace('- 覆盖率：全项目 **97.47%**（9796/10050，六模块 jacoco LINE 汇总；S-86 全量 verify 实测）',
              '- 覆盖率：全项目 **97.47%**（9794/10048，六模块 jacoco LINE 汇总；S-87 全量 verify 实测）')
q = q.replace('## 四、执行日志\n', '## 四、执行日志\n- 2026-12-31 17:15 **S-87 DONE**（用户名录取名/列表补身份门槛 · 后端缺陷修复）：`GET /users/names` 与 `GET /users` 不校验调用人，匿名可猜姓名/翻页枚举整表；`UserNameService.names/list` 开头 `operatorId<=0 → E10002`（先于参数校验与触库），控制器读 `X-User-Id` 交 `parseUser`；+2 例；全量七模块 2110 例 / 97.47%（9794/10048）；含残留恢复 /tmp/resume-20261231-1640.patch。\n', 1)
open(p2, 'w', encoding='utf-8').write(q)
print('ok')