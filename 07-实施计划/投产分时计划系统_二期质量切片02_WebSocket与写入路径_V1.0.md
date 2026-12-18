# 投产分时计划系统 · 二期质量切片 02：WebSocket 端点与任务写入路径（T-S7-01）

- 文档版本：**V1.0**
- 编制/执行：Cework（受陈黎委托）
- 日期：2026-12-18
- 代码基线：切片 01 收口 `28816eb`
- 结论摘要：**补测过程中查出 2 个真实缺陷（新建任务接口 100% 不可用、顶级任务批量排序必 500），已修复**

---

## 一、切片范围

| 类 | 补测前未覆盖行数 | 补测后 |
|---|---|---|
| `PlanEventWebSocketHandler`（协同事件端点） | 58 | 57/58 覆盖（余 1 行不可达分支） |
| `TaskController` 写入路径（A-02/03/04/05/06） | 41 | 已覆盖主要分支 |
| 合计模块 | `adapter-web` 59.7%（切片 01 后 68.6%） | **81.6%（643/788）** |

## 二、发现的缺陷（本轮补测的真实产出）

### D-34（P1）：`POST /api/v1/plans/{planId}/tasks` 自 `2897751` 起完全不可用

- **现象**：任何新建任务请求都返回 `400 E10001 参数校验失败：milestone Failed to convert value of type 'null' to required type 'boolean'`。
- **根因**：E-15 为消 spotbugs 告警把 `parentPk(req)` 抽成私有静态方法时，`@PostMapping("/plans/{planId}/tasks")` 被留在了新方法上，`create()` 变成**没有任何映射注解**的普通方法。Spring 把请求路由到 `parentPkOf(CreateTaskRequest)`，按 `@ModelAttribute` 绑参（请求体里的 JSON 完全没参与绑定），`boolean milestone` 拿不到值 → 校验失败。
- **证据**：MockMvc 调试输出 `Handler Method = TaskController#parentPkOf(CreateTaskRequest)`；补测用例 `createReturns201AndBroadcasts` 断言 201，实际 400。
- **影响**：前端新建任务、批量建任务、任何脚本建任务全部失效。此前的 e2e 脚本走的是导入/其它入口，所以没暴露。
- **修复**：把 `@PostMapping` 移回 `create()`，`parentPkOf` 保持纯工具方法。
- **回归**：`TaskControllerWriteTest.createReturns201AndBroadcasts` / `createWithoutHeaderSendsBlankOperator` / `createRejectsBlankName` 三例覆盖「201 + 事件广播」「无身份头 operatorId 为空串」「名称为空 400 且不发服务调用」。

### D-35（P1）：顶级任务批量排序（不传 `parentPk`）必 500

- **现象**：`POST /api/v1/plans/{id}/tasks/reorder` 请求体 `{"orderedTaskPks":[3,1,2]}`（顶级任务排序）→ 500。
- **根因**：控制器把 `req.parentPk()`（此时为 `null`）直接放进事件载荷 `PlanEvent.payload("parentPk", null, ...)`；`PlanEvent` 紧凑构造做 `Map.copyOf`，而 `Map.copyOf` **不接受 null 值** → NPE。
- **证据**：堆栈 `Map.copyOf → PlanEvent.<init>:35 → TaskController.reorder`。
- **影响**：甘特图第一层（顶级任务）拖拽排序必然报错；子层排序正常，所以问题容易被当成「偶发」。
- **修复**：统一约定「空父节点按 0 表示顶级」（与 A-02 一致），控制器侧归一化后再入载荷；`PlanEvent` 的「不写 null」契约保持不变（不静默吞 null，避免掩盖同类错误）。
- **回归**：`reorderPassesOrderAndRejectsEmpty` 断言响应 200、服务层收到 `[3,1,2]`、事件载荷 `parentPk=0`，且空 `orderedTaskPks` 被 400 拦住。

> 这两个缺陷都是「整类零覆盖 + 写入路径」的产物：读代码时看不出来，写测试第一次跑就撞上。二期质量切片的价值在此，不在覆盖率数字本身。

## 三、新增用例

### 3.1 `PlanEventWebSocketHandlerTest`（10 例，Mockito 打桩 `WebSocketSession` + 真实 `PlanEventBus` + 固定时钟）

- 握手 `lastSeq=2`：只补 `seq>2` 的事件，且订阅计数 +1；
- `lastSeq=abc`：按 0 处理，全量补发而不是断连；
- `planId` 优先取 `attributes` 里的 `Long`，其次解查询串；
- 断档（缓冲区已淘汰到 `lastSeq+1` 之后，501 条事件）：下发 `RESYNC` 而不是装作补得齐；
- `RESUME` 帧与握手入口等价，按帧内 `lastSeq` 补发；
- 未知帧（`PING`）直接忽略；
- `RESUME` 但会话未注册：不抛异常、不发送；
- 断开后从推送集合摘除，重复断开不报错；
- `URI` 缺失 / 无查询串：按 0 处理，不抛 NPE；
- `replayOf` 静态方法：断档返回空列表，正常按 seq 序列化。

### 3.2 `TaskControllerWriteTest`（8 例，三个应用服务 Mockito 打桩 + 真实 `PlanEventBus`）

- 新建回 **201**（不是 200）并广播 `TASK_STRUCTURE_CHANGED`，载荷含 `taskPk/affectedTaskCount/operatorId`；
- 无身份头时 `operatorId` 是空串而非 `null`（前端少一个判空分支）；
- 名称为空被 DTO 校验拦住，服务层一次都没被调用、总线也没有事件；
- 更新事件推到 `updated.planId()`（路径里并没有计划号，推错频道就没人看得到）；
- 更新缺 `version` 被 400 拦住（并发校验的入口保护）；
- 删除**先查 planId 再删**（删完查不到，广播会推到错误频道），载荷含受影响条数；
- 移动：`taskPk` 与命令体都到位，载荷带新 WBS 与影响条数；
- 批量排序：顺序原样传到服务层、顶级 `parentPk` 归一为 0、空列表被 400 拦住。

## 四、实测数据

| 项 | 切片 01 后 | 切片 02 后 |
|---|---|---|
| 全量单测 | 630 例 | **648 例，0 失败**（+18：WS 10 + 写入 8） |
| `adapter-web` | 68.6%（540/787） | **81.6%（643/788）** |
| 全项目单测口径 | 68.9%（4488/6512） | **70.5%（4591/6513）** |

命令：`mvn -o -B test` → `python3 scripts/tools/coverage_summary.py`（工作目录 `08-源代码/cutplan`）。

## 五、生产代码变更（本片唯一一次改业务代码）

`cutplan-adapter-web/src/main/java/com/bank/cutplan/adapter/web/task/TaskController.java`：

1. `@PostMapping("/plans/{planId}/tasks")` 归位到 `create()`（D-34）；
2. 新增 `parentPkOf(Long)` 重载并让 `reorder` 使用（D-35）；
3. 其余无改动。

## 六、后续

- D-34/D-35 属 P1，需在部署态实例上做一次真实回归（新建一条任务 + 顶级排序一次），确认修复在打包产物里同样生效——**本片只做了 MockMvc 层验证，尚未在 18080 实例上验证**，故台账按「已修复待部署态回归」记录。
- 下一片候选：`GlobalExceptionHandler`（28 行）、`WsConfig.IdentityInterceptor`（22 行）、`WebSecurityConfig`（17 行）——三者都是安全/异常边界，建议合并为一片「安全与异常边界」单独做。

## 七、变更记录

| 版本 | 日期 | 变更 |
|---|---|---|
| V1.0 | 2026-12-18 | 首版：WebSocket 端点 + 任务写入路径补测，查出并修复 D-34/D-35 |
