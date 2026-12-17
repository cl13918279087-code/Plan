# WebSocket 断线补发 / RESUME 真实链路验证记录（E-04）

- 日期：2026-12-17 16:58
- 脚本：`08-源代码/cutplan/scripts/e2e/ws_resume_probe.cjs`（Node 24 内置 WebSocket + fetch，不进浏览器）
- 后端：18080（HEAD 新包，16:56 构建后重启）
- 结果：**9/9 通过**，退出码 0

## 一、为什么做这一片

T-S3-11 的协同事件此前只有 `PlanEventBusTest`（7 例，全部直接调 bus）。**真实 WebSocket 握手、断开、重连带 `lastSeq` 补发、RESUME 帧入口**从未在真链路上跑过。这条链路断了的后果不是报错，而是「别人的改动不出现」——最容易被当成「他没保存」。

## 二、断言明细（9 项）

| # | 断言 | 结果 | 证据 |
| --- | --- | --- | --- |
| 1 | 连接后收到实时事件 | PASS | 建任务 → `TASK_STRUCTURE_CHANGED` seq=1 |
| 2 | 断开成功 | PASS | closed=true |
| 3 | 断线期间 REST 写成功 | PASS | PATCH 200 / code=0 |
| 4 | 重连带 `lastSeq` 补发漏掉的事件 | PASS | 补发 2 条：`TASK_STRUCTURE_CHANGED`,`TASK_UPDATED` |
| 5 | 补发 seq 连续无空洞 | PASS | seqs=2,3 |
| 6 | 不重推已确认事件 | PASS | break=1，补发从 2 起 |
| 7 | 连接态发 `RESUME{lastSeq}` 也能补 | PASS | count=2 first=2 |
| 8 | 未知帧被忽略且连接不断 | PASS | 发 `PING` 后仍收到 seq=4 |
| 9 | 事件 seq 严格递增 | PASS | seqs=2,3,4 |

**RESYNC（断档整页重拉）未在本片实测**：要触发「缓冲区最小 seq > lastSeq+1」，得先在一个计划上产出 500+ 事件，会把一次性计划灌满垃圾数据。该分支由 `PlanEventBusTest` 覆盖，已在本记录标注，不假装验过。

## 三、暴露并修复的缺陷

### L-39｜新建 / 移动 / 删除任务不广播，协作方必须手动刷新

首轮 5/9：建任务后对端**什么都没收到**，只有 PATCH 产生了 1 条事件。

根因：`TASK_STRUCTURE_CHANGED` 只有 `reorder` 在发；`create` / `move` / `delete` 三个最常用的结构变更一个都没发。`PlanEvent` 常量早就定义好了，接线漏了。

后果：A 建了个任务，B 开着同一计划看不到；A 删了任务，B 还在对着已删的行操作，保存时才发现。这类「静默不一致」比报错难查得多。

修复：三处补广播（`TaskController`），并在应用层补 `TaskQueryService.planIdOf(taskPk)`——删除/移动的返回值里没有 planId，而广播必须在控制器发生（沿用原有注释的分层理由）。删除时先取 planId 再删。

### L-40｜改了子模块重打包，fat jar 不更新（部署级陷阱）

为让 L-39 生效重新 `mvn package`，Maven 报 **BUILD SUCCESS**、每个模块 0.08s，但 `cutplan-bootstrap/target/*.jar` 时间戳纹丝不动（仍 16:48，而 `TaskController.class` 已 16:54）。重启后行为仍是旧的。

根因：`cutplan-bootstrap` 自身源码没变，maven-jar-plugin 判定模块「无需重建」，于是**不会把新的 adapter-web jar 重新打进 fat jar**。`mvn package` 的成功输出完全没有提示这点。

危害：谁改完子模块直接 `package` + 重启，都会以为上线了新代码，实际跑的是旧的。本项目已经有 L-36「旧包」教训，这次是它的**成因**。

规避：改子模块后必须 `mvn clean package`，或先删 fat jar 再 package（本次采用后者，jar 16:56:59 重建，行为立即变新）。已记入台账，需写进发布脚本（E-10）。

## 四、环境动作

- 16:56 删除 fat jar + 重新 package + 重启 18080；health=UP 后复跑 9/9。

## 五、复现方式

```sh
cd 08-源代码/cutplan
node scripts/e2e/ws_resume_probe.cjs    # 退出码 = 失败条数
```

每次运行自动建一个一次性计划（`E2E-WS-HHMMSS`），不碰 plan 1/2。

## 六、遗留

- 一次性计划当前累积 3 个（id=7 失败轮、8 失败轮、9 通过轮），收尾时统一软删。
- RESYNC 分支缺真链路证据；若后续做压测计划可顺手补（500 事件的计划本来就是压测产物）。
- 前端断线重连策略（退避间隔、重连上限）仍只有代码阅读，无实测——列入 E-08 前的可选项。
