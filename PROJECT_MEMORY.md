# PROJECT_MEMORY.md — 投产分时计划项目持久化记忆

> 用途：新会话/新接手人冷启动的唯一入口。读这一份即可恢复上下文。
> 维护规则：每次会话结束前更新「当前进度」「下一步」「错误档案」三节；不要删除历史结论，只追加或改写状态。
> 最后更新：2026-12-16 16:05（Asia/Shanghai）

---

## 1. 项目是什么

银行「生产割接分时计划」（投产分时计划）系统的完整交付：需求 → 架构 → 详细设计 → 实施 → 上线。

核心业务：把一次生产投产割接拆成有时间依赖的任务树（WBS），按 FS 依赖正推排程，用甘特图拖拽调整，支持变更集预览/应用/多级撤销、基线发布与撤销、模板化导入导出。

- 需求方/使用者：陈黎-优智汇（钉钉 `01490913594068`）
- 交付形态：正式中文文档（Markdown + 自包含 HTML），经钉钉发送附件
- 代码：Java 17 + Spring Boot 3.2.5 多模块 Maven；前端 Vue 3（未开始）
- 规模指标：5000 任务 / 15000 依赖 / 200 在线用户 / 重算 P95 ≤3s

---

## 2. 目录与仓库

```
/Users/clzxr/Cework/MyWorkspace/投产分时计划      ← 项目根（git 仓）
├── README.md                                   ← 项目总览（对外）
├── PROJECT_MEMORY.md                           ← 本文件（对内记忆）
├── 01-需求文档/      投产分时计划系统_需求说明书_V1.3.md/.html
├── 02-会议与评审/    业务确认单_V1.1、剩余待决事项确认单_V1.1
├── 03-原型与设计/
├── 04-数据模板/
├── 05-架构设计/      总体架构设计说明书_V1.3.md/.html
├── 06-详细设计/      详细设计说明书_V1.3.md/.html
├── 07-实施计划/      实施任务清单_V1.0.md/.html、progress_check.py、环境与仓库申请材料_V1.0.md
└── 08-源代码/cutplan/                          ← 代码（monorepo 子目录）
```

- 路径：2026-12-13 起项目根即 `/Users/clzxr/Cework/MyWorkspace/投产分时计划`（真实目录，**软链接已删除**）；旧路径 `/Users/clzxr/研究室/cework/投产分时计划项目` 已废弃，任何文档/脚本都不应再出现
- 远端：`https://github.com/cl13918279087-code/Plan`（**必须 Private**，含银行内部资料）
- 分支：`main`（跟踪 origin/main）、本地 `develop`（未推送）
- 规则：**目录只保留最新单版本文档**；旧版靠 git 历史，用 `git mv` 改名再删旧 HTML

---

## 3. 工具链与本地环境

| 项 | 值 |
| --- | --- |
| JDK | `/opt/homebrew/opt/openjdk@17`（17.0.21.1） |
| Maven | `~/tools/apache-maven-3.9.9/bin/mvn`（**已持久化到 `~/tools`**，旧临时路径 `/tmp/apache-maven-3.9.9` 已失效） |
| Maven 镜像 | `~/.m2/settings.xml` 走华为云 `https://repo.huaweicloud.com/repository/maven/`（**可联网拉取新依赖**，如 `spring-boot-starter-data-redis`） |
| PostgreSQL | 15.20，`/opt/homebrew/opt/postgresql@15/bin`，PGDATA `/opt/homebrew/var/postgresql@15`，日志 `/tmp/pg.log` |
| PG 关键约束 | 启动必须 `LC_ALL=en_US.UTF-8`，否则 `postmaster became multithreaded`；超级用户 `clzxr`，**无 `postgres` 角色**；库 `cutplan_dev` / `cutplan_test` |
| PG 会话时区 | `Asia/Shanghai`，与 JVM 默认时区一致 —— `java.sql.Timestamp` 写入 `timestamptz` 的往返才不失真 |
| Redis | 8.12.2（`brew install redis`，2026-12-13 新增），手动启动：`/opt/homebrew/opt/redis/bin/redis-server --port 6379 --daemonize yes --dir /tmp/redis-cutplan --save '' --appendonly no` |
| Docker | **daemon 未运行**（CI 的 ddl-check 与 Testcontainers 暂以本地 PG 替代） |
| git CLI | `gh` 已认证 `cl13918279087-code` |

构建命令前缀（每次都要带）：

```sh
export JAVA_HOME=/opt/homebrew/opt/openjdk@17
export PATH=$HOME/tools/apache-maven-3.9.9/bin:$PATH
```

> 首次拉取新依赖时**去掉 `-o`（离线）**，华为云镜像可达；依赖入本地仓后再用 `-o` 构建。

---

## 4. 文档版本现状

| 文档 | 编号 | 版本 | 备注 |
| --- | --- | --- | --- |
| 需求说明书 | REQ-CUT-PLAN-001 | **V1.3** | F-4.x.y / NFR / AC / Q1–Q16 / R1–R7 |
| 总体架构设计 | ARCH-CUT-PLAN-001 | **V1.3** | ADR-01~ADR-11 |
| 详细设计 | DES-CUT-PLAN-001 | **V1.3** | §10.2 共 **58 个错误码**；DD 全部结案 |
| 实施任务清单 | PLAN-CUT-PLAN-002 | **V1.0** | 271 人日 / 20 周 / 71 项 |
| 业务确认单 | CONF-CUT-PLAN-001 | **V1.1** | 已结案 |
| 剩余待决事项确认单 | CONF-CUT-PLAN-002 | **V1.1** | DD-2/6/7 全部按推荐 A 结案 |

**文档是唯一事实源**：代码与文档冲突时改代码；文档本身有缺陷时先修文档再生成代码。

关键章节位置（详细设计 V1.3）：§3.1 目录结构 / §3.2 DepType / §3.3 ArchUnit 用例 / §4.2 值对象 / §4.3 Task 签名 / §4.4 不变式 I-1~I-12 / §4.5 领域事件 / §5.3 DurationAggregator / §5.4 正推 / §5.5.4 悬空前置 / §5.6.2 多级撤销 / §8.5 msg_outbox / §10.2 错误码。

---

## 5. 已定死的关键决策（不要重新讨论）

1. 需求编号 `F-4.x.y`；任务编号纯 6 位数字流水（**全局不按批次重置**，DD-1），`TaskId` 是身份证，`wbs_code` 是门牌号。
2. 工期**分钟唯一存储**，展示单位三级可配；一个「天」= 1440 分钟（DD-5）。
3. 依赖**仅 FS 单类型**、多前置**仅 AND**；`DepType.FS` 常量类，DDL `CHECK (dep_type='FS')`。
4. 悬空前置（§5.5.4）：**移除该依赖、不阻断保存**，返回 `warnings` + 写审计；与 E30206 严格区分。
5. 汇总任务工期**不可手工覆盖**：读时派生、UI 只读、直改 E30204（DD-2=A）。
6. 已发布基线**不可直接结构变更**，须先撤销基线：管理员 + 必填理由 + 审计 + `status='REVOKED'`，部分唯一索引 `uk_baseline_active`（DD-6=A，A-13b，E30213）。
7. 导入 REPLACE 策略**仅管理员**可用，业务角色调用 E30604（DD-7=A）。
8. 多级撤销（DD-4）：`undo.max_steps` 默认 20；预览 GET + 提交 POST（`previewToken` + `confirmed`）；Redis TTL 3 分钟；栈按 plan 全局倒序；跨他人变更允许回退但提示；撤销产生的变更集 `undoable=false` 不入栈；**不做部分回退**。
9. 资源冲突检测**一期不做**（Q5）。
10. 架构：模块化单体 6 模块 + `cutplan-web`；独立排程/导出异步 worker；Canvas 虚拟滚动甘特。
11. 事务边界：`[事务外] 校验→内存重算→生成 ChangeSet` → `[事务内] 校验 version→写 task→写 change_set→写审计→提交` → `[提交后] WS 广播→异步副作用`。
12. 事件语义分离：`TaskMovedEvent` **只触发 WBS 重排**；`TaskTimeChangedEvent` / `TaskDurationChangedEvent` 才触发排程重算，**不可合并**。值未变则不产事件（防重算风暴）。
13. 聚合：Plan / Task / Dependency / ChangeSet / CustomField。
14. 乐观锁**不可降级**；编辑锁可降级。批量操作用 `UNNEST`，不允许部分成功。
15. 跨进程副作用走 `msg_outbox` + `SKIP LOCKED`；WS 补发保留最近 500 条环形缓冲。
16. 审计 `audit_log` 按月分区、只增不改（触发器拒绝 UPDATE/DELETE），保留 ≥3 年。
17. `dependency` 用物理 ID 外键而非 6 位 task_id；`wbs_code` 索引必须 `varchar_pattern_ops`；序列 `CACHE 1`。
18. 基线存**全量 jsonb 快照**，不做差异链。
19. 阶段 S0–S6，上线观察期单列 S6（W19–W20）。
20. 旁路 sidecar 复用 AI 知识库组件，但对计划数据**只读、绝不回写**。
21. monorepo：文档与代码同仓；复评阈值 >15 人。

---

## 6. 代码结构（当前真实状态）

基础包 `com.bank.cutplan`，**严格对齐详细设计 §3.1**：

```
cutplan-domain/src/main/java/com/bank/cutplan/
├── shared/                 ErrorCode(58码,生成物) / BusinessException / ClockSupport
├── task/domain/
│   ├── model/              TaskId WbsCode Duration DurationUnit TimeRange DepType
│   │                       ConstraintType TaskStatus ChangeCause Task TaskSnapshot
│   ├── event/              DomainEvent TaskTimeChangedEvent TaskMovedEvent TaskDurationChangedEvent
│   ├── repository/         TaskRepository WbsUpdate TaskIdSequenceRepository TaskIdVoidRepository
│   └── service/            TaskIdGenerator WbsOrchestrator HierarchyValidator DurationAggregator
├── plan/domain/            Plan PlanCalendar PlanMember WorkPeriod PlanStatus PlanRole
│                            repository/PlanRepository repository/PlanCalendarRepository
├── schedule/domain/
│   ├── model/              ChangeSet ChangeItem ChangeField SchedulePreview ScheduleResult
│   ├── service/            Scheduler ConstraintPolicy ConstraintResolver CalendarCalculator
│   │                       WorkingTimeCalculator DependencyGraph TopoSort CycleDetector
│   └── repository/         ChangeSetRepository PreviewStore
├── shared/audit/           AuditAction AuditEntry AuditLogRepository
├── meta/domain/            （空）
└── io/domain/              （空）
```

`cutplan-infrastructure/src/main/java/com/bank/cutplan/infrastructure/task/persistence/`：
`TaskMapper`(+`resources/mapper/TaskMapper.xml`) / `TaskMapper$TaskRow` / `LongListArrayTypeHandler`(bigint[]) /
`MyBatisTaskRepository`(implements TaskRepository) / `TaskPersistenceConfig`(@MapperScan + @Bean)。
集成测试 `MyBatisTaskRepositoryIT`(12 例，`*IT` 后缀 → 默认不随 `mvn install` 跑，需 `-DskipITs=false`)。

其他模块：
- `cutplan-application/application/task/`：`CreateTaskCommand` / `UpdateTaskCommand`（PATCH 语义，null=不改）/ `TaskCommandService` / `TaskQueryService`；单测 `TaskCommandServiceTest`（18 例，复用 domain 的 `InMemoryTaskRepository`）
- `cutplan-adapter-web/adapter/web/`：`common/`（ApiResponse / TraceIdFilter / GlobalExceptionHandler）+ `task/TaskController`（POST `/api/v1/plans/{planId}/tasks`、PATCH/DELETE `/api/v1/tasks/{taskPk}`、GET `.../tasks/tree` 归 T-S1-11；操作人取 `X-User-Id` 头）
- `cutplan-infrastructure`：含 `db/migration/V2026121201__init.sql`、`plan/persistence/`（`PlanMapper` / `MyBatisPlanRepository`）、`task/persistence/TaskIdMapper`（PG 序列 `task_id_seq_global` + `task_id_void`）
- `cutplan-adapter-job`（空）
- `cutplan-bootstrap`：`CutPlanApplication` + `application.yml` + `config/TaskWiring`（组合根，`@MapperScan({task.persistence, plan.persistence})`，显式 new 全部 domain 服务与仓储 bean）+ `ArchitectureTest`

硬性约束：
- **`Task` 无 setter**，全部语义化方法：`moveTo(Long newParentId, Long newParentPlanId, WbsCode, int)` / `changeTime(TimeRange, ChangeCause, boolean confirmFinished)` / `changeDuration(Duration, DurationUnit)` / `lockTime` / `changeConstraint` / `markSummary` / `changeStatus` / `markDeleted` / `ensureEditable(String)`。
- 领域层时间一律 `java.time.Instant`，取 `ClockSupport.instant()`；`ClockSupport.now()` 返回 `OffsetDateTime`，不要在领域层用。时区解释只允许在展示层格式化与导入解析两处。
- `ErrorCode.java` 是**生成物**：`scripts/gen_errorcode.py` 从详细设计 §10.2 重新生成，**禁止手抄**。
- ArchUnit `@AnalyzeClasses(packages="com.bank.cutplan", importOptions={DoNotIncludeTests})` —— **禁止加 `DoNotIncludeJars`**（会排掉本项目其他模块的 jar，导致规则 0 类可校验却报绿，即"空转假绿"）。

---

### 5.1 本轮新增硬约束（2026-12-13）
- **仓储还原聚合根只有一个入口**：`Task.restore(TaskSnapshot)`。还原时不重放校验、不产事件（库里是已校验状态，重放会在历史数据上误炸）；业务代码永远不能 new 出带主键的 Task。
- **`remark` 列暂不映射**：DDL 有 `task.remark`，领域模型无该字段；mapper 不映射，以领域模型为唯一事实。要用时须先改设计与模型，再补 mapper。
- **`findSubtree` 不做前缀归一化**：调用方必须传 `WbsCode.prefix()`（带结尾点）；传裸 `1` 会连 `1.x` 一起命中，这是契约。
- **集成测试用本地真实 PG**（`cutplan_test`），不用 Testcontainers（Docker daemon 未运行）。测试前 `TRUNCATE task CASCADE`，且 **必须 `@AfterEach` 关 session**——只读事务握着 ACCESS SHARE 锁会让下一次 TRUNCATE 永久等锁，表现为构建挂死。
- **Checkstyle 已绑到 `validate` 阶段**：此前只声明插件未绑执行，导致 `HierarchyValidator` 圈复杂度 17 长期漏检；现任何违规在编译前失败。
- **删除按子树一条 SQL 打软删**：`TaskRepository.markDeletedSubtree(planId, wbsPrefix)`，前缀**不带结尾点**；SQL 谓词 `(wbs_code = #{prefix} OR wbs_code LIKE #{prefix} || '.%')`，用 `'.%'` 防 `1.2` 误伤 `1.20`。禁止用「查子树 + 逐个 save」实现删除（N 次乐观锁必炸）。
- **应用层命令服务预校验分两段**：`preValidateAttributes()` 在**取号前**做完纯计算校验（名称长度 `Task.NAME_MAX_LEN`、时间两端同给同缺、里程碑工期必须 0、约束类型与约束时间一致），避免「号已消耗但参数非法」。
- **update 先应用时间再应用工期**：`changeTime` 内部会按时间差重算工期，顺序反了会被后续工期覆盖。
- **domain 导出 test-jar**（`maven-jar-plugin` 的 `test-jar` execution，application 依赖 `type=test-jar scope=test`）：测试替身 `InMemoryTaskRepository` 只此一份，禁止各模块复制假实现。
- **错误码分工**：父任务不存在用 E30222；HierarchyValidator 的 V1「移动目标不存在」用 E30207，两者不要混。

---

## 7. 实施进度

### 阶段口径
| 阶段 | 周 | 人日 | 内容 |
| --- | --- | --- | --- |
| S0 | W1 | 13 | 环境与骨架 |
| S1 | W2–W4 | 39 | 领域模型与数据访问 |
| S2 | W5–W8 | 56 | 依赖与排程（**已关闭 14/14**） |
| S3 | W9–W12 | 51 | 甘特与协同（T-S3-01~11 完成；T-S3-12 性能报告已出，M4 拖拽帧率待真机录制） |
| S4 | W13–W15 | 38 | 导入导出与基线（T-S4-01~10 全部完成；M5 技术门禁达成，待业务方真实模板复核） |
| S5 | W16–W18 | 45 | 联调压测上线 |
| S6 | W19–W20 | 8 | 上线观察 |

里程碑门禁：M1 骨架 W1 / M2 结构可用 W4（1000 节点跨父移动 <2s）/ M3 排程可信 W8 / M4 可视化可用 W12 / M5 可试用 W15 / M6 可上线 W18。

### S0（7 项）
- T-S0-01 环境申请 —— **未开始**，走组织签批（材料已备：`07-实施计划/投产分时计划系统_环境与仓库申请材料_V1.0.md`）
- T-S0-02 仓库与分支策略 —— 部分完成（本地 develop、分支策略文档、CI 配置），远端保护规则待审批
- T-S0-03 Maven 多模块骨架 —— ✅ 完成
- T-S0-04 ArchUnit 分层校验（L1/L2-L4/L6/adapter 隔离/domain 不反向依赖）—— ✅ 完成，测试全绿
- T-S0-05 Flyway 基线脚本 + rebuild.sh —— ✅ 已在真实 PG 验证：**19 表 / 49 索引 / 67 约束 + 3 项抽检 OK**（清单尚未勾选）
- T-S0-06 CI 五门禁 —— ✅ 本地五道全绿，远端待仓库审批
- T-S0-07 统一基础设施 —— ✅ 完成

### S1（12 项）
- T-S1-01 值对象 —— ✅ 完成，单测 43 条
- T-S1-02 Task 聚合根 12 条不变式 —— ✅ 完成（含 I-3 同计划校验 E30201），单测 22+ 条
- T-S1-03 Plan / PlanCalendar / PlanMember —— ✅ 已提交 `f11b6eb`，含 PlanTest / PlanCalendarTest
- T-S1-04 TaskIdGenerator + task_id_void —— ✅ `65641db`，10 例
- T-S1-05 WbsOrchestrator —— ✅ `7d7960a`，13 例（时延待压测复核）
- T-S1-06 HierarchyValidator —— ✅ `8353c50`，18 例
- T-S1-07 DurationAggregator —— ✅ `5d1fe34`，13 例
- T-S1-08 TaskRepository 持久化 —— ✅ `295d4ce`，IT 12 例连真实 PG；DependencyRepository 留到 S2 依赖实体
- T-S1-09 任务 CRUD（A-02 创建 / A-03 修改 / A-04 删除）—— ✅ `be0280b`，application 单测 18 例 + IT 14 例；A-01 树查询按范围切分归 T-S1-11
- T-S1-10 移动与排序（A-05/A-06）—— ✅ `7fce4dd`，`TaskStructureService` + `TaskStructureServiceTest` 14 例 + IT 全绿
- T-S1-11 任务树与列表查询 —— ✅ `1838d0d`，`findParentIdsWithChildren` 消 N+1 + `list()` 扁平视图 + `TaskTreeQueryPerfIT`
- T-S1-12 S1 回归与 M2 验收 —— ✅ S1 测试报告 V1.0（197 用例全绿，M2 门禁 5 项达成）
- **S1 已关闭（12/12）**，可进入 S2「依赖与排程」

### S2（14 项）
- T-S2-01 依赖实体 + uk_dep —— ✅ `516611e`
- T-S2-02 环检测 —— ✅ `b94cbd7`
- T-S2-03 依赖图（CSR + 反向图 + 位图闭包）—— ✅ `b94cbd7`
- T-S2-04 拓扑排序 + 版本缓存 —— ✅ `ad9e078`
- T-S2-05 FS 正推 —— ✅ `1581ad9`（含包结构归位到 `schedule.domain.*`）
- T-S2-06 日历顺延与工时累加 —— ✅ `8c9f851`
- T-S2-07 约束与锁定任务 —— ✅ `976cae6`
- T-S2-08 变更集模型与持久化 —— ✅ `18958bc`
- T-S2-09 重算预览（previewToken + Redis）—— ✅ `f9b3fb0`
- T-S2-10 重算应用（版本校验 + UNNEST + 审计）—— ✅ `de0ca64`
- T-S2-11 多级撤销 —— ✅ `70e5433`
- T-S2-12 四段耗时埋点 —— ✅ `91dc196`
- T-S2-13 黄金用例集 —— ✅ `1d4e2fe`
- T-S2-14 S2 回归与 M3 验收 —— ✅ 见 S2 测试报告 V1.0

**S2 已关闭（14/14）**。M3 **有条件通过**：技术门禁全部达成，硬条件「业务方签字确认排程口径」待外部确认（黄金用例数据已就绪）。

当前测试基线：**后端 application 98 + adapter-web 43 + domain 234 + bootstrap ArchUnit 5 = 380 单测，真库/Redis IT 64 = 444 例**；前端 Vitest **19 文件 / 150 例**。Checkstyle 0 违规。
重算性能（5000 任务 / 14997 依赖，真库）：**P95 = 38ms**（预算 3000ms），内存计算 **≤15ms**（预算 100ms）。

### S3（12 项）
- T-S3-01 前端工程初始化 —— ✅ `168a8ff`
- T-S3-02 任务树组件 —— ✅ `d51ce01`
- T-S3-03 甘特分层 Canvas 与虚拟滚动 —— ✅ `c1e0ee3`
- T-S3-04 五档时间刻度与刻度切换 —— ✅ `b6530a5`
- T-S3-05 任务条渲染 —— ✅ `5b9a10e`
- T-S3-06 依赖线渲染 —— ✅ 四类几何形态 + A-14 甘特视窗接口（详见下方提交记录）
- T-S3-07 拖拽状态机 —— ✅ `ee24f1c`（六态状态机 + 建依赖端点，前端 74 例 / 后端全绿）
- T-S3-08 刻度吸附与 Alt 精确模式 —— ✅ `657b4c4`（snap.ts + 画布集成，前端 89 例）
- T-S3-09 任务编辑抽屉 —— ✅ `c4fe7b8`（TaskDrawer.vue + 甘特接线 + 后端删依赖端点，前端 99 例 / 后端 387 例）
- T-S3-10 冲突处理 UI —— ✅ `570cf8e`（`570cf8e` 后端 `E30220` 带服务端快照 + 编辑锁 A-19/A-20 + `GET /lock` 扩展；前端七类错误映射 + 三列逐字段弹窗 + 编辑锁行提示 + 预览过期自动重算；后端 414 例 / 前端 135 例）
- T-S3-11 WebSocket 客户端与协同刷新 —— ✅ `33df23a`（后端 `/ws/plan/{planId}`：PlanEvent 信封 + PlanEventBus 每计划序号/500 条环形缓冲/会话注册 + RESUME 补发、补不齐下 RESYNC；TaskController 发 TASK_UPDATED/TASK_STRUCTURE_CHANGED，ScheduleController 发 TASKS_BULK_UPDATED；前端 wsStore 重写（lastSeq 拼 URL + RESUME 帧、退避 1/2/5/10/30s、RESYNC 或断连>60s 整页重拉）+ GanttView 接线（单条走同层补丁、结构走 100ms 聚合重拉）。后端 421 例 / 前端 146 例）
- T-S3-12 S3 回归与 M4 验收 —— 进行中（`459cd46`：性能报告 `07-实施计划/投产分时计划系统_前端性能报告_S3_V1.0.md` + `src/__perf__/gantt.perf.spec.ts` 4 例；**拖拽 ≥50fps 需 Chrome 真机录制，本机无浏览器驱动，未宣称通过**）

### S4（10 项）
- T-S4-01 导出模板与映射配置模型 —— ✅ `ce9e333`（领域 `ExportTemplate`（Descriptor/Created 拆参数）+ `MappingConfig`（CellMapping/CellType）+ 两个仓储端口（只增无 update）+ 基础设施两个 Mapper/实现 + 迁移 `V2026121402`（`template_fingerprint` 列）。**指纹绑定**：模板一改映射即失效 → E30607 提示重新映射。新增 17 例，后端 496 例）
- T-S4-02 导出渲染器 —— ✅ `edfaaff`（`infrastructure/excel/PoiTemplateRenderer` + 领域 `ExportColumn`/`ExportRow`；样式克隆（带缓存）、公式重算、编号文本格式三条都落地；**「拿模板转流式」的 `SXSSFWorkbook(XSSFWorkbook)` 不能用**：模板已有行会被标记成「已写到磁盘」，往锚点行写值直接抛异常 → 改成「读模板 → 复制结构与样式 → 新建 SXSSF 写数据」。新增 7 例，后端 503 例）
- T-S4-03 异步导出任务 —— ✅ `8fcc527`（迁移 `V2026121403` export_job 表；领域 `ExportJob`+状态机+`PlanExporter`/`ObjectStorage` 端口；应用 `ExportService`（start 同事务建任务+写出箱消息，渲染不放事务里）；基础设施 `ExportJobMapper`（状态推进条件更新）+ `LocalObjectStorage` + `DefaultPlanExporter`；`adapter-job` `ExportJobWorker`；接口 A-15/A-16。**MinIO 适配器留到 S5-01**（真实凭据才有）。新增 23 例，后端 526 例）
- T-S4-04 导入解析 —— ✅ `c465845`（领域 `ImportJob`+`ImportHeaders`（表头归一）+`ImportValueConverter`（类型转换不兜底）；应用 `ImportService`（**刻意不加事务**：失败置 FAILED 不能被回滚抹掉）；缺必填列整体拒绝 E30601、错行不中断、错误 ≤200 条；解析结果存 Redis 预览令牌（5 分钟）不落 jsonb；基础设施 `ImportJobMapper`（jsonb 往返）+ `PoiImportFileReader`（空行不错位）；接口 A-17。新增 E30610。36 例，后端 562 例）
- T-S4-05 导入差异预览与三策略应用 —— ✅ `6fc8159`（领域 `ImportDiff` 按动作分组、**去掉 `planVersion`**：它是依赖图缓存键，业务写入不推进，拿它当并发护栏只会给出假 409；`ImportService.apply(jobId, token, operator, confirmed)` **整单一个事务**，凭令牌 take 用户看过的那份差异不重算，错行拒应用 `E30612`；REPLACE 三道护栏（OWNER `E30604` / 二次确认 `E30611` / 先备份落对象存储并把 `backupToken` 写审计）；新增**按依赖顺序**建（行序不可信，循环重扫，无进展即成环 `E30222`），编号沿用文件里的并 `advanceTo(maxSeq)`；更新只写非空字段、删除软删。**顺手修两个真实缺陷**：`convertRow` 转换失败只置 null 不记问题（用户看到「没填」，库里的工期就丢了）、`ImportDiff.errors()` 未截断使 200 条上限失效。A-18 定为 `POST /imports/{jobId}/apply`。测试 21 + 4 例，后端 486 例全绿）
- T-S4-06 基线发布与快照 —— ✅ `9202561`（+ docs `147e37b`；领域 `Baseline` + `BaselineService` + `BaselineMapper` + REST 4 端点，23 例，后端 444 例）
- T-S4-07 审计日志（分区表 + 只增触发器 + 失败审计 + 分区维护）—— ✅ `e94b726`（DDL 早已就位；本次补 `AuditContext` 端口 + `HttpAuditContext`（traceId/IP 落库，inet 列非法值转 null）+ `FailureAuditRecorder`（失败也落审计，匿名不记，写失败不掩盖主异常）+ `GlobalExceptionHandler` 接线 + 迁移 `V2026121401`（`ensure_audit_partition` 幂等函数，预建 4 个月分区）+ `AuditPartitionJob`（每天补往后 3 个月）。新增 17 例，后端 479 例）
- T-S4-08 日巡检任务（WBS 一致性、编号唯一性、出箱积压）—— ✅ `5bab302`（领域 `WbsConsistencyChecker` 按父子节点**实际** wbs_code 递推，不从根重算：根上一处偏差会让整树对不上、报上千条，真正坏的那行看不见；`PatrolService` 四项检查互不中断（库被手工改坏正是要它报出来的时刻）；阈值走配置（出箱 1000 条 / 编号 90 万，六位位宽决定）；`PatrolJob` 每天 02:30，业务时段扫全库会跟甘特查询抢连接；取数单开 `PatrolMapper`，不往 `TaskMapper` 上挂。测试 14 例，后端 500 例全绿）
- T-S4-09 本地消息表与出箱投递 —— ✅ `6bdab7e`（领域 `messaging.domain` 6 个类 + 应用 `OutboxDispatcher` + 基础设施 `OutboxMapper`/`MyBatisMessageTable` + `adapter-job` `CompensateJob`；FOR UPDATE SKIP LOCKED + 阶梯退避 1s/5s/30s/5min；真库 IT 证两实例不重复；后端 462 例）
- T-S4-10 S4 回归与 M5 验收 —— ✅ `5a271a3` + docs `be01262`（验收记录 `07-实施计划/投产分时计划系统_S4回归与M5验收记录_V1.0.md`（新增 `ImportExportEndToEndIT`：真库 + 真 xlsx，装配真实 ImportService/ExportService/DefaultPlanExporter，仅预览令牌换内存实现；用例一导入 3 行→WBS 自洽→导出读回 3 行；用例二错行→E30612 整批拒绝且 0 落库。**实测捕获并修复真实缺陷**：`PlanExportData.rows` 直接取 `planTime().start()`，未排期任务让整份导出 NPE——只有端到端会显形，已改为空单元格 + 补 `DefaultPlanExporterTest` 一例。全量 501 例全绿。M5 有条件通过：待业务方真实模板复核 + 五项口径确认）
- T-S5-01 外部系统联调 —— 🚧 开发侧完成 `9234a2b`（真实联调待对端回执 + 测试地址）。三端口 `ChangeTicketGateway` / `OrgDirectoryGateway` / `MessagePushGateway`，值对象 `ChangeTicket`/`TicketWriteBack`/`Person`/`PushMessage`/`PushReceipt`，**接口说本系统语言**，对端报文结构不进用例层。`CircuitBreaker`（连续 5 次失败跳闸 60s、半开放单探针、按 `ExternalSystem` 分维度）+ `ExternalCallGuard`（3 次、200/600ms 退避、翻译 `E10006`、开断期不打对端）；**刻意不引 Resilience4j**，与「不引缓存框架」同一口径。用例：`ExternalTicketService`（判可排期、回写强制幂等键）、`ExternalNotifyService`（查人失败降级为空、推送失败必须上抛）。Mock 适配器带已驳回单与离职人员样例、按幂等键去重；换真地址只改 `IntegrationWiring`。测试 14 例（守卫 5 / 用例 5 / 契约 4），后端累计 543。**2026-12-16 补真实 HTTP 实现 `408365f`**：`JsonHttpClient`（JDK HttpClient + Jackson，零新依赖）+ 三适配器 `Http*Gateway`；网络异常/非 2xx 统一翻 `E10006` 并带状态码与截断响应体，GET 404 视为明确不存在，未知枚举状态映射为「不可排期」而非报错，幂等键走 `Idempotency-Key`。切换 `cutplan.integration.mode=mock|http`（默认 mock），**http 模式地址缺失启动即失败**，不许生产静默回退 Mock。新增契约测试 7 例（本机 `com.sun.net.httpserver` 桩，含幂等去重、非 2xx 翻错、连接失败翻错）+ 装配守卫 3 例（mock/http/fail-fast）；全量 `mvn verify` 7 模块全绿。**仍缺：真实对端地址与《外部接口约定确认单》回执，真实联调（01-e）继续等外部**，但契约测试可原样复用到真地址。
- T-S5-02 自定义列与公式引擎 —— ✅ 领域 `928814b` / 应用 `82f1b29` / 前端 `4fd9357`（`FormulaAst` 五节点 + `FormulaParser` 手写递归下降 + `FormulaEvaluator`（BigDecimal、除法 scale=4、IF 惰性）+ `FormulaColumnGraph`（只保留列间边拓扑、成环报列名、新增 `referencedFields`）。**公式列复用 `meta_custom_field`**，不新建表：该表已有 `field_type='FORMULA'`、`formula_expr`、`decimals`(0–2)、`sort_no`、`formula_version`、`uk_field_key(plan_id,field_key)`，索引前缀已覆盖按计划查询，故不加迁移。`FormulaColumnService.save` 校验顺序固定（结构 E10001 → 解析 E30502 → 字段白名单 E30504 → 成环 E30503），>10 列只 warning 不阻断（设计 §5.8.5，**不加 E30505**，错误码仍 64 个）；整表替换语义。`FormulaEvaluationService` 按拓扑序逐行求值、单格失败只计数；`FormulaValueCache` 照 `TopoOrderCache` 自研 LRU（2 万、60s、键含 taskVersion+列签名），**刻意不引 Caffeine**。`MyBatisFormulaColumnRepository` 按键原地更新 + 缺失键软删（`uk_field_key` 下软删行仍占键，全删再插必撞约束；原地更新保住 id），表达式变化才 bump 版本。接口 A-18 `GET/PUT /plans/{id}/formula-columns`、A-19 `GET .../values`（默认 3 列）。前端 `api/formula.ts` + `utils/formulaView.ts`（只摊平不重算，避免两套语义漂移）。后端 529 例、前端 153 例全绿；10 列 × 5000 行摊平实测 14ms（阈值 300ms）。**ArchUnit 教训**：`@Transactional` 只在 application 层 → 仓储不加注解，事务挂 `save` 上）
- T-S5-05 安全加固 —— ✅ `fca795a`（交付 `07-实施计划/投产分时计划系统_T-S5-05安全扫描与整改报告_V1.0.md`；SQL 注入 / 路径穿越 / PII 日志 / 异常泄露均 0；中危 3 项全整改：全系统无授权拦截器、导出 jobId 可遍历、`downloadUrl` 泄露 `file://` 绝对路径；低危 3 项：上传无体积限制、缺安全响应头、Redis 掉线 500。**这里的误判值得记住**：拦截器「存在」不等于「覆盖」——它当时只挂在 `/plans/**` 上，任务与导入接口裸奔，到 T-S5-06 才被主动越权试探打出来）
- T-S5-06 缺陷修复轮 —— ✅ `56fab55`（交付 `07-实施计划/投产分时计划系统_缺陷清单与趋势分析_V1.0.md`；登记 10 项全修：P1×4、P2×5、测试基础设施×1，**P1 零遗留、P2 5/5**。四项 P1：① 8 个 infrastructure MyBatis 类标 `@Repository` 与组合根 `@Bean` 重复装配，应用根本启不来；② `countChildren` 无条件写 `parent_id = #{parentId}`，NULL 时恒假，**所有顶层任务移动/排序一律 400 E30211**；③ `findParentIdsWithChildren` 拿整计划 task id 当 `IN` 绑定参数，10 万行超 PG 65535 → 列表 500，改单参后 **500 → 200/966ms**；④ 授权只覆盖 `/plans/**`，非成员 `PATCH /tasks/1` 实测 409（说明已穿进业务层）且真改写了库，匿名 `DELETE` 级联软删 507 行子树。**10 项没有一项靠读代码发现**，全是真启动、真连库、真发请求暴露的。回归防护：`TaskListParameterLimitIT`（真库 7 万行，mock 测不到——上限在驱动侧）、`PlanAccessInterceptorTest` 12 例、`check_errorcode_args.py`（29 个带占位符错误码扫出 2 处漏传）。冒烟终态 plan1 39/39、plan2 40/40）
- T-S3-12 S3 回归与 M4 验收 —— ✅ **2026-12-15 闭环**（原 `459cd46` 只做到 JS 侧预算 + Node 性能测试，拖拽帧率一直挂着）。本轮真机实测：`scripts/perf/drag_fps_playwright.py` 驱动本机真实 Chrome 158.0.8127.108（真实窗口、非 headless）打开 plan 1（**5010 任务全展开**），按住首行任务条连续拖动 60 次、每次 16ms，页面内 rAF 采样 **121 帧 / 60.0fps / 平均 16.68ms / p95 18.7ms / 最长 18.8ms / >33ms 长帧 0**，松开后出现重算确认弹窗（`dialogCount=1`）证明真拖不是空拖；静止基线同为 60fps。**测量过程掀出 3 个真实缺陷**：①后端没有任何 Plan 查询控制器，前端甘特页全靠 Mock（已补 `PlanQueryController`，只开详情、越权走拦截器，非成员实测 E10003）；②`fetchPlanTasks` 把 `{total,items}` 当裸数组，`tasks.map is not a function`（已改取 `items`）；③甘特视窗硬编码 `2026-12-12`，2027-01 的计划打开只看得到空时间轴（新增 `ganttStore.focusOn()` 按任务范围校准）。**测量方法教训**：CDP `Input.dispatchMouseEvent` 派发的拖拽命中不了画布交互层（`interactionLayerDirtyPixels=0`），帧率再漂亮也是空拖 → 改用 Playwright 真实输入链路，并在脚本内强制校验「拖拽是否触发业务反应」，未触发直接判 INVALID。另：Chrome 必须 `--no-proxy-server`，否则系统代理（已关闭的 7897）会让本地页面 `ERR_CONNECTION_REFUSED`
- T-S5-08 运维移交材料 —— ✅ `f523723`（交付 `07-实施计划/投产分时计划系统_T-S5-08运维移交手册_V1.0.md`，十节 12.8KB。**先接真实指标再写文档**：`cutplan-bootstrap` 加 actuator + micrometer-registry-prometheus，只暴露 `health/info/metrics/prometheus`，`instance` 标签区分 18080/18081，`start.sh` 注入实例号；双实例 `/actuator/health` 均 UP，实测抓到 `http_server_requests_seconds_*`、`jvm_memory_used_bytes`、`jvm_gc_pause_seconds_*`、`hikaricp_connections_*`、`executor_*`、`process_cpu_usage`、`disk_free_bytes` 等真实值，RED 四项齐全。**业务积压（出箱/导出）不改代码**：交监控系统跑 7 条巡检 SQL，全部实跑通过；落地 `scripts/deploy/ops_check.sh`（POSIX sh + `set -eu`，查 6 项业务指标 + 磁盘），实跑退出码 1 并如实报出「备份分区 93% 已用」。告警 9 条按 P1/P2/P3 分级带 `for`，阈值取压测实测的 5~10 倍；Runbook F-01~F-10。**遗留**：Prometheus 与告警接收人未在本机部署、`cutplan_outbox_*` 伪指标需采集器转换、actuator 未做网段限制）
- T-S5-09 用户培训与操作手册 —— ✅ `155d9cf`（交付 `..._T-S5-09用户操作手册与培训材料_V1.0.md`。**按前端真实界面写、不编按钮**：打开甘特→缩放档位→树折叠→拖拽四类（左边沿改开始/右边沿改工期/条身平移/汇总条带整棵子树）→影响确认→任务抽屉字段（进度 100% 时“确认修改时间”）→冲突三选一→公式列；含 2 人日培训分场（2h/1.5h/1h/0.5h）、三个必做实操、三条纪律、常见问题（E30207/E10005）。**如实标注**：前端无导入/导出入口（只有后端 API，32MB 上限、10 万行约 6 秒），按“待前端补齐、管理员代执行”写；录屏未做，以分步操作清单替代）
- T-S5-03 性能压测 —— ✅ `c684637`（交付 `07-实施计划/投产分时计划系统_T-S5-03性能压测报告_V1.0.md`；六场景 + 长稳全 PASS、错误率一律 0。树 3367.5 rps/P95 15.24ms、甘特（10 万行）119.3 rps/P95 352.63ms、重算 57.5 rps/P95 100.07ms、编辑 3335.6 rps/P95 25.29ms、乐观锁 50 并发 → 1 成功/49 冲突 409、导出 100 并发×10 万行 → 100/100 成功 181.1s、长稳 30 用户×15min → 160095 请求 0 错误且首末 P95 398.71→379.87ms。**压测挑出两个只能靠并发+大数据量暴露的缺陷**：D-11 POI 临时文件写系统临时目录、被回收即 `NoSuchFileException`（42/100 失败）；D-12 `SXSSFWorkbook` 只 `close()` 未 `dispose()`，每份 10 万行残留约 40MB，100 份叠 7.8G 把磁盘写到 96%。两者都已修 + 加回归用例。拖拽 ≥50fps 仍**未验证**，不计通过）
- T-S5-07 部署与灰度方案 —— ✅（交付 `07-实施计划/投产分时计划系统_T-S5-07部署与灰度方案_V1.0.md` + `..._T-S5-07回滚演练记录_V1.0.md`，脚本 `08-源代码/cutplan/scripts/deploy/`。**方案定调**：双实例并行 + 按用户灰度 + 版本目录软链回滚 + 定时逻辑备份；**不引容器编排、不做数据库双写、不做蓝绿**。`releases/<时间戳>/` + `current` 软链，回滚就是改软链；**灰度按用户而非按请求比例**（同一用户前后打到不同版本会让界面行为跳变，被当成系统错乱报上来且极难排查）。**双实例四个前提已验证**：出箱 `FOR UPDATE SKIP LOCKED` 互斥、应用无本地内存状态、定时任务不持主从假设、Flyway 靠 advisory lock 串行。**真机演练三项全过**：双实例探活 200、同一 job 只被一个实例处理（另一实例零次认领）、版本回滚 **9 秒完成**、坏版本**自动退回并自愈**、备份恢复到临时库核对四张表行数一致。**演练挑出并修掉 3 个脚本缺陷**：E-1 `start.sh` 扫整份追加日志导致**坏 jar 也判「0 秒就绪」**（把失败当成功，最危险的一类）、E-2 `switch.sh` 拿 `current` 当旧版本（release 已指到新版，回退目标为空）、E-3 `backup.sh` 只写文件不校验（pg_dump 退出码 0 也可能是截断文件）。**未验证**：systemd/nginx 样板未在 Linux 跑、`--db` 全量回滚未演练（丢数据需签字）、双机（非同机双端口）未验证）
- T-S5-04 性能调优 —— ✅（记录并入 T-S5-03 报告第四节；`scripts/perf/check_explain.py` 对六条核心 SQL 跑 `EXPLAIN (ANALYZE, BUFFERS)`。树根 0.221ms / 展开一层 0.241ms / 顶层计数 0.512ms（Index Only Scan）/ 子树前缀 56.76ms（`idx_task_wbs`）；甘特 27.77ms 走 seq scan（`ORDER BY plan_start, sort_no` 与 `idx_task_time` 不完全匹配）；导出全量 524ms seq + 外部归并落盘 5840kB。**结论：无超门禁慢查询**，甘特索引覆盖不足记 R-07 可选优化。**方法上的决定：不用 `pg_stat_statements`**——本机 PG 还有其它库在用，为一个单机基线重启整个实例不值当，EXPLAIN 对「走没走索引 / 扫多少行 / 是否落盘」足够定论）
- R-07 甘特排序索引 —— ✅ 2026-12-16（迁移 `V2026121601__idx_task_gantt_order.sql`：`(plan_id, plan_start, wbs_code) WHERE deleted_at IS NULL`。**先量后加**：100001 行 `OFFSET 0` 36.47→0.12ms、`OFFSET 50000` 456.41→18.89ms（外部归并落盘 3328kB → 索引直读），count 不变走 `idx_task_time`。**记录纠错**：原文档写的排序键 `sort_no` 与代码不符，实际是 `wbs_code`，索引按代码建。回归 `GanttWindowQueryIT.视窗取数走排序索引` 铺 3000 行后断言计划含该索引且无 `Sort Key`。`plan_finish` 刻意不入索引——只用于 WHERE，回表不可避免）

- D-13 计划列表接口 —— ✅（2026-12-16 实现并真机验证；**补而不滥**：只开 `GET /api/v1/plans`（按成员过滤+分页，`page` 默认 1、`size` 默认 20 上限 100，返回 `{total, items}`，每行带 `role`）与已有的 `GET /plans/{planId}`，不加计划写入口——写属于计划管理流程。**分层落地**：读模型端口 `PlanListRepository` 放 domain（`PlanRepository` 注释已声明不做条件查询，不硬塞）；`PlanListMapper` 的 `JOIN plan_member` + `LIMIT/OFFSET` 写在 SQL 里（查全表再内存筛会把不该看的计划读进 JVM）；infrastructure 实现 + `TaskWiring` 装配。**契约同步修前端**：`src/api/plan.ts` 改为按 `PlanPage{total,items}` 解包（原按裸数组，D-14 同款坑），`planStore` 增 `total`，mock 同步改形状。**实测**：成员 5001 → total=2；非成员 1 → total=0 空表；无身份头 → 403 `E10003`（消息用短名词「查看」，避免拼成半句话）。构建 575 例全绿（含 ArchUnit）。**同时抓出 E-4 部署脚本缺陷**：`switch.sh` 启动失败后不退出，继续跑探活，而 200 来自还占着端口的旧进程 → 谎报「全部实例探活通过」。已修（三分支 `|| exit 1`、healthcheck 加 pid 存活校验、start.sh 启动前 `lsof` 预检端口），负向测试退出码 1）

### 提交链（新→旧）
**2026-12-17 17:35（E 组续）**：`d64778b` E-05 甘特大数据 10/10 + **L-44 虚拟列表滚动不换行**（功能阻断级，已修 + 3 例回归单测）→ `d9b7208` E-06 越权矩阵 64/64 + **L-41 查询参数授权兜底**（安全，已修）
**2026-12-17 16:12（E 组）**：`b5b7cb8` E-02 导入导出彩排 8/8 + L-37 导出存储绝对化 → `64c5594` 记忆回填 → `52fac95` E-01 撤销演练 16/16 → `8f78477` verify_host.sh → `e4e48f3` L-14 文档`
2026-12-17 08:15 前端入口补齐四片：`d755386` A-06 公式值落树表 → `3285002` B 组差距报告 → `ba8f9cb` A-05 冒烟回填 → `630fb3b` 种子补成员(OWNER) → `c993268` 公式花括号示例 → `6d7472f` non_null 缺字段修正 → `235c93f` A-04 公式列面板 → `3380b8b` A-03 基线面板 → `1b65466` A-02 撤销入口 → `974f385` A-01 导出弹窗 mock 清零 → `827655c` 部署脚本自检 selftest_deploy.sh + Gate 7 收敛 → `9eaa0ad` 台账 V1.7/手册/记忆回填 → `931d955` D-26/D-27/D-28 导入导出分时精度与自读（后端）→ `346efab` 前端导入/导出弹窗 + 甘特入口→ 之前：`af05b4d` D-25 探活、`ad3f9fc` 台账 V1.6、`22f094f` 详细设计口径、`ead21c8` D-24 shell 变量 + Gate 7
S6（2026-12-16）：`56f8250` CR-8 重归档 + 解包验证 → `be14f41` D-23 改进项 1（默认值单点 + SecurityDefaultsTest，687 例）→ `4e606a5` 复盘 + 值守脚本 + 陪跑方案 → `9fca720` 交接清单与 S6-04 记录 → `b3a6583` S6-04 归档与从零拉起验证（D-23 默认 fail-closed + L-23 首计划脚本）
**归档基线**：`be14f41` → `交付归档/cutplan-be14f41-src.tar.gz`（SHA256 `1c2a827c…6845a`，1.1MB/852 文件）+ zip 备选；从归档包解出跑 `mvn -o verify -DskipITs=false` = 687 例全绿。归档只在里程碑重打，校验和见 `交付归档/SHA256SUMS`。
S5（2026-12-16 上线形态）：`2612bcd` M6 验收单 + 项目总结 → `8b365e4` 迁移兼容演练 → `0705f5e` D-18 → `155c4e3` T-S5-10 前端独立发版 + nginx
S5（2026-12-15 第二批）：`155d9cf` 帧率真机实测 + 两份手册 + D-13 → `cacf261` 甘特前后端契约与视窗 → `f523723` 计划详情接口 + actuator + ops_check.sh → `d93d0f4` T-S5-07 → `a74976d` T-S5-03/04
S5：`c684637` T-S5-03/04 压测报告 + D-11/D-12 导出缺陷修复 + D-01/D-02 回归用例 + CI Gate 6 → `3b56549` docs T-S5-06 → `56fab55` T-S5-06 错误码占位参数 → `aff019a` T-S5-06 参数上限 IT → `1e049a6` T-S5-06 授权范围 → `c44acf3` T-S5-06 顶层任务与 10 万行列表 → `b5b4455` T-S5-06 路由错误 405/404 → `f564c8c` scripts/tools 归置 → `fca795a` T-S5-05 安全加固 → `9234a2b` T-S5-01 → `82f1b29` T-S5-02 应用层 → `928814b` T-S5-02 领域层 → `087867f` PR#1（public+保护） → `b3a63c4` 7 项决策 → `4fd9357` T-S5-02 前端（main 合并 `625abf3` PR#2）
S4：`5a271a3` T-S4-10 → `5bab302` T-S4-08 → `5477b53` docs T-S4-05 → `6fc8159` T-S4-05 → `c465845` T-S4-04 → `8fcc527` T-S4-03 → `edfaaff` T-S4-02 → `ce9e333` T-S4-01 → `e94b726` T-S4-07 → `6bdab7e` T-S4-09 → `9202561` T-S4-06 → `459cd46` T-S3-12 → `0c6db56` docs T-S3-11
S3：`33df23a` T-S3-11 → `570cf8e` T-S3-10 → `c4fe7b8` T-S3-09 → `657b4c4` T-S3-08 → `ee24f1c` T-S3-07 → `5b9a10e` T-S3-05 → `b6530a5` T-S3-04 → `c1e0ee3` T-S3-03 → `d51ce01` T-S3-02 → `168a8ff` T-S3-01
S2：`1d4e2fe` T-S2-13 → `91dc196` T-S2-12 → `70e5433` T-S2-11 → `de0ca64` T-S2-10 → `f9b3fb0` T-S2-09 → `18958bc` T-S2-08 → `976cae6` T-S2-07 → `8c9f851` T-S2-06 → `1581ad9` T-S2-04/05 → `ad9e078` T-S2-04 → `b94cbd7` T-S2-02/03 → `516611e` T-S2-01
S1 收尾提交见 `git log`；上一节点 `be0280b` T-S1-09 → `b5f5092` 工作空间迁移 → `295d4ce` T-S1-08 → `5d1fe34` T-S1-07 → `b20c412` 回填清单+记忆 → `8353c50` T-S1-06 → `7d7960a` T-S1-05 → `65641db` T-S1-04 → `f11b6eb` T-S1-03 → `fc4fd14` T-S1-02 补 I-3 → `adce4a8` T-S1-02 Task 聚合根 → `1ea6608` 包结构对齐+ArchUnit 修复 → `6eff5fd` T-S1-01 值对象 → `c7bf224` S0 骨架 → `08d90db` DD-2/6/7 → `d818778` 确认单 002 V1.0

---

## 8. 下一步（按序执行）

0. **2026-12-17 15:31 起：E 组「真实链路验证补强」（当前主线）**：剩余自研工作已无功能缺口，全部转到「只有单测/Mock 证据」的写路径上做真实环境验证，共 8 片（细化文档 §五）。
   - **E-01 ✅ 已完成（`52fac95`）**：`scripts/e2e/undo_execute_drill.py` 真库跑通撤销执行全链路 **16/16**（建计划→建任务→重算预览/应用→撤销预览/执行），并验证关键语义「撤销产物不入栈」（二次预览 `E30404`，连点撤销不会弹回）。记录见 `07-实施计划/投产分时计划系统_撤销执行路径真库演练_E-01_V1.0.md`。
   - **E-01 顺带暴露三个真问题**：L-34 首计划 `work_periods='[]'` 不可排程（已修闭环）；L-35 压测种子显式 id 压掉序列（已手工 setval，待脚本固化）；**L-36 部署包陈旧**——`current` 指向 `20261216-160118`，其 `AND AND` 使重算应用必 500，源码已在 `3bee0b3` 修但未重新发布；本次改用 07:33 最新构建起 **18082** 实例验证。
   - **E-02 ✅ 已完成（`b5b7cb8`）**：`scripts/e2e/ui_io_smoke.cjs` 真浏览器经 nginx 18090 **8/8**：导出 5012 行/164KB → 同文件回传导入（SKIP）忽略 5012、错误 0。记录见 `07-实施计划/投产分时计划系统_导入导出彩排_E-02_V1.0.md`。
   - **E-02 爆出 L-37（已修待发布验证）**：导出异步链路上 `storage-dir` 用相对路径，worker cwd 与实例 cwd 不同 → 下载 500（`NoSuchFileException: data/exports/exports/1/…`）；且 `systemd/env.sample` 的 `CUTPLAN_STORAGE_ROOT` 与代码读的 `cutplan.export.storage-dir` 从未接上。已改 yml/env.sh/start.sh/env.sample，本机 18080 已用 HEAD 新包 + 绝对路径重启验证。
   - **L-36 已在本机处置**：18080 已换 HEAD 新构建（16:05 起动），旧包导入必报 `E30601`的现象不再出现；E-10 仍需正式发布流程验证一次。
   - **E-03 ✅ 已完成（`863f0fa`）**：`scripts/e2e/lock_probe.py` 双身份（5001 OWNER / 5003 EDITOR）真库 **10/10**：幂等加锁、抢锁 409 `E30221`、非持有人直接 PATCH 被后端拦下（锁是服务端强制）、释放后立即接管、`mine` 标记正确、不存在任务 404 `E30222`。记录：`07-实施计划/投产分时计划系统_编辑锁双身份互斥验证_E-03_V1.0.md`。
   - **L-38（E-03 抓出，已修）**：`X-User-Name` 是 HTTP 头（latin-1），网关只能 URL 编码传中文，控制器原样拼进提示语 → 用户看到 `%E9%99%88... 正在编辑该任务`。修：`decodeName()` 带 `%` 才解码，解码失败原样返回；补 2 例单测，11/11。
   - **E-04 ✅ 已完成（`20b013f`）**：`scripts/e2e/ws_resume_probe.cjs`（Node 24 内置 WebSocket，无浏览器）**9/9**；顺带修 **L-39**（新建/移动/删除任务不发 `TASK_STRUCTURE_CHANGED`，只有 reorder 发 → 别的客户端看不到结构变化）与 **L-40**（改子模块后 `mvn package` BUILD SUCCESS 但 fat jar 时间戳不变，跑的还是旧代码——L-36 的成因）。
   - **E-06 ✅ 已完成（`d9b7208`）**：`scripts/tools/probe_authz.py` 29 条计划范围路由 × 陌生人/匿名 = **64/64** 全部 403 `E10003`。唯一真泄漏 **L-41**：`GET /tasks/locks?planId=` 的 planId 在查询串，拦截器认不出 → 陌生人拿到全量锁名单（含用户名）；修 `resolvePlanId()` 加查询参数兜底（只收紧不放宽）。另登记 **L-42**（CSV 上传 500，低危未修）、**L-43**（双实例各写本地盘，导出件互不可见 → 上线必须共享 `CUTPLAN_EXPORT_DIR`）。
   - **E-05 ✅ 已完成（`d64778b`）**：`scripts/e2e/gantt_bulk_probe.cjs` + `seed_gantt_bulk.py` 造 5010 任务（10×10×49，不动库）真浏览器 **10/10**；首屏 601ms / 全展开总行 5010 / 末行 `10.10.49` / 控制台 0 异常。**爆 L-44（功能阻断级）**：`VirtualList.vue` 的渲染区间写成 setup 阶段算一次的普通数组，挂载时 `clientHeight=0` → DOM 恒 6 行，滚下去空白；改 `computed` + 3 例回归单测，前端 199 例全绿。
   - **E-07 ✅ 已完成（`fbc2663`）**：`scripts/tools/probe_error_echo.py` 13/13——12 个码逐条真打接口，断言 HTTP 状态 / code / 中文文案 / 无 Java 异常痕迹。首轮 7/12，**3 条是探针自己写错**（version 写死 0 恰好等于真实版本、撤销被 Bean Validation 先拦、导入漏传 strategy），**2 条是产品缺陷**：**L-45**（计划不存在被 E10003 遮蔽 → 已删计划旧书签提示「去申请权限」；拦截器注入 `PlanRepository`，ENFORCE 下先判存在性抛 E20002）与 **L-46**（导入读文件失败卡 PARSING → 先置 FAILED 再抛）；顺带把 **L-42** 从「低危未修」翻成**已修**——根因是 §10.2 缺「整份文件读不出来」一档，设计补 **E30613**（V1.3-r3）后重生成 ErrorCode，坏文件从 500 变 400 人话。
   - **E-08 ✅ 已完成（`f1a4029` 起）**：`scripts/deploy/final_archive.sh` 一条命令完成「干净树校验 → tar.gz+zip → SHA256SUMS → MANIFEST → 解包自证 → 全量测试」，退出码=失败数。实跑：quick 10/10；故意脏树被拒（exit 1）；`--full` 首跑 18 个 IT 报 `relation plan already exists` → **L-48**（IT 只能跑空 schema，改为自建 `cutplan_arch_*` 临时库跑完即删）→ 终跑**解包+空库 698 例全绿**。另修 **L-47**（`$GOT）` 中文紧跟变量名在 UTF-8 locale 下被并进变量名，C locale 下不发作——只有真跑才现形）。
   - **E-05b ✅ 已完成（`0eca0e0`）**：`seed_gantt_deps.py` 给 plan 19 灌 **15000 条 FS 依赖**（叶子按 wbs 排名、只允许名次小→大，差 1/2/3 + 306 条差 4，天然无环）；`gantt_deps_formula_probe.cjs` 真机 **18/18**：依赖层（canvas）像素采样三次非零、滚动重绘 11ms、11 页分页 5010 行 451ms（依赖 14940 条带出）、3 个公式列首行/末行都有值、改工期 60→120 后 `fc_hours` 1.0→2.0、`/values` 5010 行 **0 失败格**。爆 **L-49**：手工对着 `target/*.jar` 起的 18081 实例被后续 `mvn package` 覆盖 jar 后「假活」，懒加载类 `NoClassDefFoundError` → 请求线程死亡 → nginx 504（直连 18080 正常，极易误判为接口慢）；已 kill 重启，规矩：起实例只指向版本目录/软链。
   - **E-09 ✅ 已完成（`53a9203`）**：`seed_perf_dataset.py` 补 `plan_id_seq` / `plan_calendar_id_seq` 的 `setval`；临时库 `cutplan_seedcheck` 从零建 schema 实灌整份种子（5010+100001 任务、15000 依赖），重播后普通 INSERT 拿到 plan=3 / calendar=3 / task=200003，**L-35 转已修**。
   - **E-10a ✅ 已完成（2026-12-17）**：`release.sh` 发布前 `find -newer` 拦旧 jar（L-40 入脚本）+ 写 `GIT_REV`；`ops_check.sh` 新增逐实例版本一致性（比 inode，避开中文路径转义假报）；current 切到 `8df3d24` 构建，双实例改由 `start.sh` 托管（pid 文件 + 绝对导出目录）；新包上 E-05b 18/18、E-03b 7/7 复跑通过。**L-36 已修、L-40 已入脚本**。遗留：本机磁盘 94%（ops_check 因此仍退出码 1）。
   - **E-10b ✅ 已完成（2026-12-17）**：在发布基线 `a9398b8` 上跑 `final_archive.sh --full` → **698 例 0 失败**，包 628 文件、SHA256 `d895b1fc…`。
   - **E-11 ✅ 已完成（2026-12-17）**：接入 JaCoCo 0.8.12——单测与 IT **共用一份 `jacoco.exec`**（分开写会把未覆盖行算两遍，infrastructure 被误算 47%，实际 94%）。首次有数：单测 **67.6%**、单测+IT **77.4%**（698 例全绿）；`scripts/tools/coverage_summary.py` 汇总 + CI 上传报告。顺带修 **L-50**（D-24 在 E-08/E-10a 新脚本里复发，Gate 7 实际红了一天）、**L-51**（`healthcheck.sh` 只认 403，E-07 后退出码 2 失效）。**更正**：`*IT` 早已在 CI（`7d4167f` 的 `integration-tests` 作业），此前「IT 没进 CI」说法错误。
   - **E-12 ✅ 已完成（2026-12-18）**：`final_archive.sh --full` 在 `51c1f05` 重打归档（632 文件、SHA256 `24b7682d…a6d3`、**698 例 0 失败**），交接清单升 V1.1；并拿**归档包本体**验全新环境：解包 → 离线 `mvn -o package` → 空库启动 health 200 → Flyway 23 表 → `seed_first_plan` → tree/gantt 200、无头 401。手册新增两个坑：`/gantt` 的 `viewStart` 必须带时区偏移（`+`→`%2B`）、`seed_first_plan.sh` 默认用户 `postgres` 需显式传 `DB_USER`。
   - **E-13 ✅ 已完成（2026-12-18）**：M6 验收单升 **V1.3**（T-S5-11b）——基线钉 `51c1f05`、后端 698（单测 605 + IT 93）/ 前端 199（28 文件）、新增行覆盖率 67.6%/77.4% 与 E-01~E-12 真机证据行；「从零拉起」改用归档包本体证据；补到期提醒（C-3/C-4/C-5/C-6 至 12-18 无回执 → 只能出「有条件通过」）。
   - **E-14 ✅ 已完成（2026-12-18，待推）**：发现**L-52**——`.github` 放在 `08-源代码/cutplan/` 下，GitHub 只看仓库根，故**托管 CI 从未运行过一次**（`gh workflow list`/`gh run list` 全空；叠加 develop ahead 69 未 push）。已 `git mv` 到根目录、三后端作业加 `defaults.run.working-directory: 08-源代码/cutplan`（不逐条改路径）、新增 `web-test`（Node20 + npm ci + vue-tsc + vitest 199 例 + vite build）。本地全验通（YAML 4 job、Gate6 29 码无漏参、Gate7 PASS、typecheck/build OK）。**结论口径更正**：以往「CI 绿」= 本机跑等价命令，push 前不能称「托管 CI 绿」。
   - **下一片**：E-10 主路径（发布验证）等准生产主机（L-08/L-05）；其余属等外部跟踪项（L-21 CVE、L-43 运维实现共享挂载）。

0. **2026-12-17 前端入口补齐（A 组四片已完成）**：撤销入口（AC-21）、基线面板（F-4.9.1）、公式列面板（F-4.5.3）均已接入甘特工具栏，前端 **190 例 + typecheck + build 全绿**；真实实例 HTTP 走查另修三处契约偏差（L-30）。**剩余可自主推进的下一组**：B-01 自定义列能力差距报告、B-02 基线对比视图差距报告（两者都只出报告，不直接开发），然后 C 组到期核对。
   - 单测覆盖：`UndoDialog.spec.ts` 5 例、`BaselinePanel.spec.ts` 7 例、`FormulaPanel.spec.ts` 6 例、`useFormulaValues.spec.ts` 4 例，树表新增 2 例（公式格里缺值显示「—」）；前端合计 **196 例**。
   - **A-06（补充片）**：公式列的**值**已渲染到甘特左侧任务树（最多前 3 列，设计 §5.8.5）；无公式列时零请求，求值失败只降级为「—」不拖垮甘特；配置保存后自动重取。
   - 真实接口冒烟证据：`07-实施计划/投产分时计划系统_前端真实接口冒烟记录_A-05_V1.0.md`；**撤销执行路径未跑真实库**，转 S6-02 陪跑首日验证（已在记录 §4 声明）。

1. **S5 当前进度（2026-12-16）**：S5-01 开发侧完成（待对端回执）、S5-02 ~ S5-09 全部完成、D-13 计划列表接口已完成并真机验证、**S5-10 上线形态已本机跑通并修掉 4 个部署/灰度缺陷**、**S5-11 两份交付物（验收单 + 总结报告）已出待签**。
   - **2026-12-16 已闭环三项自主优化**：R-03 锁查询对已删任务报 404（`0cc70fa`）；R-04/R-06 导出重试真正可重试 + 已成功的重复投递跳过（`0cc70fa`）；R-07 甘特排序索引 `idx_task_gantt_order(plan_id, plan_start, wbs_code)`（100001 行 `OFFSET 50000` 456ms→19ms，回归用例断言执行计划含该索引）。
   - **2026-12-16 下午（追加，`408365f`）**：T-S5-01 真实 HTTP 适配器落地（详 §7）；T-S5-10 灰度名单外置 + `canary.sh` 一键 promote/demote（带回读校验）；L-03/L-04 已闭环，L-02 CVE 扫描执行中。
   - **下一步**：①S6-01/02 值守与陪跑包；②S6-05 项目复盘；③S6-03 台账持续核对（等外部 12 项到期跟踪）；④ 仍需组织/R2 签字的前置项——systemd 实机、`rollback.sh --db`（需签字）、双机非同机、灰度种子用户、告警接收人。
   - **2026-12-16 22:45 S6-04 完成**：归档包 `交付归档/cutplan-b3a6583-src.zip`（1.6MB/844 文件，SHA256 `3d5c9645…6b8632`）；干净 clone 离线 `mvn -o verify` 685 例全绿（含真库 IT 93）；空库启动 → Flyway 5 版本/23 表 → 首计划脚本 → 授权冒烟全通过。**暴露并修掉 D-23（安全）**：`application.yml` 的 `plan-access` 默认 `audit` 与 `WebSecurityConfig` 的 `@Value` 默认 `enforce` 不一致，裸 `java -jar` 启动时非成员与匿名可读写任何计划（部署脚本一直设 enforce 才没暴露）；默认改 `enforce`，audit 只能显式打开。补 `scripts/deploy/seed_first_plan.sh`（L-23：系统无创建计划接口，空库前置步骤此前只存在口头说明里）。
2. **业务方签字确认排程口径**（M3 硬条件）：黄金用例数据在 `08-源代码/cutplan/cutplan-domain/src/test/resources/golden/`，逐条确认后归档；签字前 M3 不关闭。
3. M3 门禁前需补的两项（S1 报告 §8 已登记）：①**IT 容器化 —— ✅ 2026-12-16 完成**：CI 新增 `integration-tests` 作业，起 `postgres:15-alpine`（空库）+ `redis:7-alpine` 跑全量 `*IT`，本机同命令实测 93/93 通过；用 service 容器而非 Testcontainers（`it.db.*`/`it.redis.*` 已参数化，只需填值）；②性能在 M2 联调环境复测（待环境）。
4. 回写详细设计 §3.3：修 Infrastructure 层访问规则与 bootstrap 装配的矛盾，与 `ArchitectureTest` 对齐。**✅ 2026-12-16 完成**（MD + HTML 同步：§3.3 改为规则清单表 + L2/L3/L4 关键修正说明 + `@AnalyzeClasses` 不排 jar 的原因；§3.4 修正 Flyway 脚本路径在 `cutplan-infrastructure`、门禁口径改六道；修订记录加 V1.3-r2）
5. T-S0-02 已收尾：GitHub 远端 + 版本化 pre-push 钩子；**✅ 2026-12-16 补齐 CONTRIBUTING.md 与 `.github/pull_request_template.md`**，`docs/分支策略.md` 门禁口径改六道、第七节当前状态更新为远端已存在 public 仓并配保护。
6. 持久化 `JAVA_HOME` + `mvn` PATH（`~/.zshrc` 或项目 `env.sh`）。**✅ 2026-12-16 完成**：新增 `08-源代码/cutplan/scripts/env.sh`（自动探测 JDK17 / Maven / PG15 客户端，允许 `CP_JDK`/`CP_MAVEN_HOME` 覆盖，不写用户 `~/.zshrc`），README 与 CONTRIBUTING 的快速开始改为 `. ./scripts/env.sh`。实测回显 `JAVA_HOME=/opt/homebrew/opt/openjdk@17`、`mvn 3.9.9`。

---

### 8.1 S2 沉淀的硬约束（继续有效）

- **正推不改工期**：`Task.applySchedule(TimeRange, ChangeCause)` 只挪时间；`changeTime` 会把工期重置为区间自然长度，级联写回用它会让每个跨午休的任务工期被撑大，工作量凭空变大。
- **重算落库只写三列**：`plan_start` / `plan_finish` / `duration_minutes`，用 `ScheduleUpdate` 批量 UNNEST（1000 行/批）；名称、责任人等不碰——重算不该覆盖别人改的东西。
- **批量写必须带乐观锁条件**：每行 `WHERE id = ? AND version = ?`；返回行数少于入参条数即版本漂移，调用方抛 E30220 并整体回滚。
- **版本漂移双防线**：应用层先比对 `baseVersions`（早失败，不写库），数据库层再靠 `version` 条件（防竞态）。
- **预览结果放服务端**：令牌 `preview:{planId}:{token}`，TTL 5 分钟（`cutplan.schedule.preview-ttl-seconds`），`GETDEL` 原子取删防重放；撤销预览 TTL 3 分钟（`cutplan.undo.preview-ttl-seconds`）。
- **预览不落库**：`preview()` 只算不写；写库只在 `apply()`，单事务。
- **审计逐条记**：before_data/after_data 存 jsonb，记「哪个任务的哪个字段、旧值新值」，不写概括句。
- **审计与业务同事务**：审计写失败必须让业务回滚，不允许「业务成功但审计丢了」。
- **父 pom 必须开编译器的 `-parameters`**：Spring MVC 的 `@PathVariable` / `@RequestParam` 不写参数名时靠反射取参数名，取不到则**每个带路径变量的请求运行时全挂**（D13）。本项目用自有 parent 而非 spring-boot-starter-parent，这个开关得自己开。
- **控制器要有 HTTP 契约测试**：路径变量、错误码→状态码映射、请求体形状，这些只有真打一次 HTTP 才验得出来；编译与单测都发现不了。
- **MockMvc standaloneSetup 要显式给消息转换器**：默认转换器不注册 JavaTimeModule，`Instant` 字段解析失败会被当成 500。
- **npm 依赖走华为云镜像**：官方源在国内装一次要 9 分钟，`npm install --registry=https://repo.huaweicloud.com/repository/npm/` 只要 2 秒（Maven 镜像同理）。
- **前端 Mock 只在 dev 生效**（vite 插件）：生产构建里不存在这段代码，否则环境漏配后端时页面会安静地显示假数据。
- **前端错误类型必须分三类**：`ApiError` / `ValidationError`(400) / `ConflictError`(409)。冲突界面要给「用我的 / 用他的 / 取消」三种处理，不能退化成一句错误提示。
- **审计表只追加**：DDL 挂了触发器拦 UPDATE/DELETE，测试清表只能用 `TRUNCATE`。
- **拓扑序缓存按 `plan_version` 比对**，且**失败结果绝不缓存**（否则「修好依赖仍报环」）。
- **7×24 日历特判**：`isAlwaysOn` → 纯加减。`PlanCalendar.continuous()` 的时段只能写 `00:00–23:59`，按半开区间算每天少 1 分钟，几百天累计偏 1 小时。
- **全程 `ZonedDateTime` 在计划时区推进**，不用 `Instant.plus` 加片（跨零点/时区会把日历边界算错）。
- **FNLT 只告警绝不自动前移**（业务确认 2026-12-12）：自动前移会沿依赖链把一批任务整体拽前，现场无法解释。
- **Checkstyle 参数上限 7**：依赖多时用参数对象（`ReschedulePorts`），不要拆成多个互相搭配的构造函数。
- **撤销窗口按「原始变更集（cause≠UNDO）的倒数第 N 个」算**，不按「还没被撤销的有几个」算——后者随回退滑动，永远触发不了 `undo.max_steps` 上限。
- **撤销时区分「这一项没出现」与「这一项的值是 null」**：后者是首次排程的任务，回退要清空计划时间；用 `FieldValue(present, value)` 表达。
- **预览载荷按用途分型**：`PreviewStore<T>` 泛型化，重算预览装 `SchedulePreview`，撤销预览装 `UndoTicket`；两者语义不同，硬塞进一个类型只会得到一堆可空字段。
- **黄金用例以 JSON 数据文件交付**（`cutplan-domain/src/test/resources/golden/`）：签的是数据文件不是代码；规则变更必须先改数据再改实现。
- **5000 基准用例的输入用「生成规则」描述**（第 i 个任务顺延 i 个工期），不用 5000 行 JSON。
- **性能 IT 必断言「影响任务数」**：否则图没建对时耗时数字仍然漂亮，指标失去意义。

---

## 8.1 S1 阶段沉淀的硬约束（S2 起继续有效）

1. **移动响应必须回读 wbs**：`updateWbsBatch` 不递增 version，内存对象仍持中间态编码。
2. **`orderedPks` 必须与现有子节点集合完全一致**：漏传/多传/重复都抛 E10001（漏传会把未列节点挤到末尾）。
3. **重排必须两阶段**：先固 `sort_no` 再 `reindex` 级联重算；直接写最终 code 会在兄弟互换时撞码。
4. **hasChildren 只能批量算**：一层 200 节点逐条 count = 200 次往返，压在首屏关键路径上。
5. **派生标记不可当校验闸门**：`isLeaf()` 曾让深度闸空转（I-7）。
6. **IT 必须 `@AfterEach` 关 session**：否则只读事务持 ACCESS SHARE 锁，后续 TRUNCATE 无限等锁（I-9）。
7. **性能用例必须打真库**：内存仓储测出的毫秒数对 M2 门禁毫无意义。
8. **规则空转比失败更危险**：ArchUnit 假绿（I-10）、Checkstyle 只声明未绑定（I-8）都属此类，新规则接入必须先用「故意违规」验证能红。

## 9. 协作约定与流程

- **自主实施模式**：完成一项立即接下一项，不停顿；仅在需要业务决策/系统级变更时中断询问。
- **进度巡检**：每 4 小时（01/05/09/13/17/21 点）cron 检查；无进展则督促当前应执行而未执行的任务启动。cron 作业：日报 `85c6e0d1-d096-4001-9b47-71dd81cc8dfc`（`0 19 * * 1-5`）、4 小时巡检 `83f1b450-c839-4b9e-89aa-a2b4793f1e4d`（`0 */4 * * *`），tz Asia/Shanghai，delivery dingtalk-connector → `01490913594068`。cron 任务约束：isolated session、不用子代理、报告一屏内、不改清单文件。
- **不虚构进度**：Java 产物必须 `mvn install`/`mvn test` 实证；DDL 必须真实库执行验证后才可勾选。无法验证的项在记录表写「未在真实库验证」。
- **清单勾选格式**：`- [ ]` / `- [x]`；完成时行尾追加 `（完成 YYYY-MM-DD）`；**禁止删除已完成/已取消任务行**。
- **自动核对只提示、不代勾**；门禁是「不得进入下一阶段」；追赶优先级 `砍范围 > 加人 > 加班 > 降标准`。
- **详细设计自我标准**：出现「视情况」「酌情」「建议采用合适方式」即为设计缺陷，必须写死。
- **确认单设计原则**：每项给选项 + 标「推荐」+ 明写「选非推荐项的代价（人日）」+ 一句话回复模板；结案回填保留未采纳选项加删除线标【未采纳】。
- **文档发送链路**：md → `md2html.py`（`/Users/clzxr/Cework/MyWorkspace/md2html.py`，纯标准库，A4 + `@media print`）→ 钉钉附件。成功标志 `messageId: file-message-sent`。

---

## 10. 环境坑与错误档案（复用价值最高）

### exec / 写入
- **禁止复杂解释器组合**：`cd X && python3 y.py` 触发 `complex interpreter invocation detected`。正确做法：`write` 把含中文脚本（带 `# -*- coding: utf-8 -*-`）写到 `/Users/clzxr/Cework/MyWorkspace/*.py`，再单独执行 `python3 <绝对路径>.py`。
- heredoc 内联 python 含中文 → `SyntaxError: Non-UTF-8 code starting with '\xef'`。
- `write` 工具必须同时带 `path` 与 `content`；长文档分段写 `/tmp/xxx_pN.md`（7–15KB/次）再 `cat` 合并。
- `write` 返回字节数可能滞后，需 `wc -c` 复核。
- 批量替换脚本用 `rep(old,new)` 断言范式：`assert old in s` 可提前拦截标题漂移。
- `edit` 的 `oldText` 多行替换易错位；先 `read` 定位再精确替换，不盲改。
- 沙箱：`pkill -f` 硬阻断；`rm -rf` 被拒（走废纸篓）；`rm -f` 单文件可用。read/write 工具不能读沙箱外路径（memory 实际在 `/Users/clzxr/Cework/MyWorkspace/memory/`）。

### 构建
- `Unable to locate a Java Runtime` → 未设 `JAVA_HOME`。
- `brew install maven` 会连带拉 openjdk 27 卡死 → 用 `/tmp/apache-maven-3.9.9` + 华为云镜像。
- Checkstyle `ConstantName` 报 `log` → 已在 `config/checkstyle.xml` 只放开 `log`/`logger`，不整体放宽。
- SpotBugs 全绿标准：`BugInstance size is 0`。

### ArchUnit（教训最深）
- 症状：`Rule 'L1_domain_is_framework_free' failed to check any classes.` / `Layer 'Adapter' is empty`。
- 根因：`ImportOption.DoNotIncludeJars` 把 bootstrap 测试类路径上**本项目其余模块的 jar** 一并排除 → 规则 0 类可校验却报通过（假绿）。
- 修复：移除 `DoNotIncludeJars`，靠 `packages="com.bank.cutplan"` 限定范围；L1 与 layeredArchitecture 的 Domain 需覆盖 `..domain..` 与 `..shared..`；确无必要用例才 `.allowEmptyShould(true)`。
- **原则：「规则空转通过」比「规则失败」更危险，任何「0 类可校验」的绿都视为红灯。**
- **inet / jsonb 列必须显式 CAST**：PG 不做 varchar→inet、varchar→jsonb 的隐式转换，`column "operator_ip" is of type inet but expression is of type character varying` 就是漏了 CAST。
- **MyBatis 传 null 参数没有类型信息**：PG 会报「could not determine data type of parameter」。写 `WHERE (#{planId} IS NULL AND ...) OR ...` 这种「参数为 null 就走另一分支」的 SQL 必踩，拆成两个方法。
- **SXSSF 不能写模板已有行**：`SXSSFWorkbook(XSSFWorkbook)` 会把模板行标记成「已写到磁盘」，往其上写值抛 `Attempting to write a row[N] in the range [...] that is already written to disk`。正确姿势：XSSF 读模板 → 复制表头/合并区/列宽/样式 → 新建干净 SXSSF 写数据。
- **POI 5.2.x 的 SXSSFWorkbook 只有单参构造器**（`(int rowAccessWindowSize)`）；带压缩临时文件的 `(int, boolean, boolean)` 是 5.3 才有的。
- **`Map.copyOf` 不允许 null 值**：业务数据里「字段为空」是常态，用它包装会在构造阶段 NPE；要防结构性修改就用 `Collections.unmodifiableMap(new LinkedHashMap<>(...))`。
- **NOT NULL + DEFAULT 的列不能显式传 null**：仓储层的 insert 会把数据库默认值覆盖成 null；要么在领域对象里用 `ClockSupport.instant()` 填上，要么就不写这一列。
- **MyBatis 一级缓存会骗人**：同一 session 内相同语句 + 相同参数直接返回上次结果，第二次根本没打到数据库。测「函数幂等」这类要连打两次的场景，中间必须 `session.clearCache()`，否则看起来像逻辑 bug 其实是缓存。
- **包名决定分层判定（2026-12-14 踩）**：`ArchitectureTest` 按包名匹配层（`..application..`/`..domain..`/`..infrastructure..`/`..adapter..`），包名放错就等于掉出分层。写 `com.bank.cutplan.messaging`（既不含 application 也不含 domain）时 L6「@Transactional 只能在 application 层」直接判违规。**新模块的类必须放在 `com.bank.cutplan.application.*` / `com.bank.cutplan.<能力>.domain.*` 这样的路径下**，且 domain 放在 `…domain` 子包（否则 L1 框架无关规则也管不到它）。

### 数据库
- `FATAL: postmaster became multithreaded during startup` → 必须 `LC_ALL=en_US.UTF-8`。
- `role "postgres" does not exist` → 本地超级用户是 `clzxr`。

### 已修代码缺陷
- `WbsCode.of` 超深误抛格式错 E30223 → 按 I-4 改抛 E30202（`segs.length > MAX_DEPTH`，MAX_DEPTH=8）。
- `Duration` 误用 E30105 → 统一 **E30501**。
- `TaskTest` 中 `java.time.Duration` 与领域 `Duration` 同名冲突 → 删 import，用全限定名。
- **`TaskIdGenerator.assignManual` off-by-one（2026-12-13 修）**：原循环 `while (current < target) { gap = nextValue(); void(gap); }` 把 target 自身也登记作废，且测试期望只作废 6..9。改为 `if (gap < target)` 才登记作废，循环仍把序列推到 target（保证下一个自动号不撞手工号）。
- 已知遗留：`Task.changeTime` 里 `Duration.ofMinutes((int) range.durationMinutes())` 存在 long→int 强转（当前量级不触及）；`Task.ensureEditable(String what)` 的 `what` 参数暂未使用。
- **D-23 默认不鉴权（2026-12-16 修，`b3a6583`）**：`application.yml` 的 `plan-access` 默认 `audit`，`WebSecurityConfig` 的 `@Value` 兜底 `enforce`，两处不一致 → 裸 `java -jar` 启动全系统不鉴权。默认改 `enforce`。
- **D-23 改进项 1 落地（2026-12-16 同日）**：`WebSecurityConfig` 的 `@Value` 去掉默认值（默认值只允许在 yml 定义一处，缺失即启动失败）；`user-header` 改 `${USER_HEADER:X-User-Id}`；新增回归用例 `SecurityDefaultsTest` 钉住这两条。`mvn -o clean verify` BUILD SUCCESS，bootstrap 用例 10→12、全量 685→687。
- **D-26/D-27/D-28 导入导出时间精度三连（2026-12-17 修，`931d955`）**：同一根因——io 链路把时间当日期。① 导入 `plan_start/plan_finish` 截成 `LocalDate`，同行开始/结束都变 00:00 → 恒报「开始必须早于结束」，且落库全掉零点；② `ImportController` 的 `errorCount` 只算解析错误、`diff.errors()` 含业务校验错误，**两套口径导致前端放行后后端 E30612**；③ 导出写 `yyyy-mm-dd` 单元格格式，导回后时间全丢（导出→改→导回是最常用批量改期路径）；④ `SheetData.CANDIDATE_ROWS=3` 而默认模板表头在第 4 行 → **系统自己导出的文件自己读不回来**（E30601）。修法：新增 `CellType.DATETIME`（只填日期仍按零点、回写仍是纯日期，旧模板行为不变）+ `toInstant` 双写法 + 导出 `yyyy-mm-dd hh:mm` + `CANDIDATE_ROWS` 3→10 + `errorCount` 与 `errors` 同源。实测：导入 `creates=2/errors=0`、库内 20:00→21:00 与 21:00→21:30；导出 5012 行 164KB 带分钟；**导出文件回传导入 `ignores=5012 / errors=0`**。全量 `mvn test` BUILD SUCCESS。
- **L-34 首计划 `work_periods='[]'` 不可排程（2026-12-17 修，`52fac95`）**：`seed_first_plan.sh` 给 7×24 日历写空工作时段，预览报 `E10001 工作时段不能为空`。全新环境拉起后第一个计划「建得出来、算不出来」，实施人员会误判成部署失败。已改为 `[{"start":"00:00:00","end":"23:59:00"}]`。教训：**任何「从零拉起」脚本必须跑一次真实业务动作才算验证过**。
- **L-36 部署包陈旧 → `AND AND` 500（2026-12-17 发现）**：`TaskMapper.xml` 的 `notDeletedOfT` 自带 `AND`、调用处又拼一个，`3bee0b3` 已修；但 `deploy-drill/current` 仍指 `releases/20261216-160118`，实跑 `/reschedule/apply` 必 500。教训：**验证前先确认实例版本 vs HEAD**，否则可能在验一个已修缺陷。本次改用 07:33 最新构建起 18082 验证。E-10 处置。
- **L-35 压测种子未 setval（2026-12-17 发现）**：显式 id 灌 plan/plan_calendar/plan_member 却不推序列，重播后再建计划必撞 `plan_pkey`（`plan_id_seq.last_value=1`）。已手工 setval（plan=2/calendar=2/member=6），E-09 固化到种子脚本。
- **写 E2E 脚本会踩的真库表名坑**：task 主键列是 `id`（不是 `pk`）；变更集表是 `sch_change_set`（无 `undoable` 列，可撤销 = `undone_by IS NULL AND cause <> 'UNDO'`）；创建任务返回 **201** 不是 200；预览/应用路径是 `/api/v1/plans/{id}/reschedule/preview|apply`、`/undo/preview|undo`。
- **L-38 X-User-Name 中文名未解码（2026-12-17 修，`863f0fa`）**：HTTP 头只能 latin-1，网关传中文必 URL 编码，后端原样并入提示语 → 用户看到百分号串。旧单测直接塞中文字面量（MockMvc 不做真实编码）所以一直绿。教训：**凡是 HTTP 头里的非 ASCII 值，先问谁编码、谁解码**；单测直接塞中文等于没测。
- **L-37 导出存储相对路径 → 下载 500（2026-12-17 修，`b5b7cb8`）**：导出是异步链路（HTTP 入队 → worker 渲染写文件 → 收请求的实例读文件）。storage-dir 用 `./data/exports`，worker cwd 与实例 cwd 不同就变成两个目录，下载 `NoSuchFileException`。叠加第二个坑：`systemd/env.sample` 写的 `CUTPLAN_STORAGE_ROOT` 与代码 `cutplan.export.storage-dir` **从未接上**，按运维样板配置等于没配。修法：yml 嵌套占位兼容两名字、`env.sh` 导出绝对路径、`start.sh` 启动前 `cd "$DEPLOY_ROOT"`。教训：**异步链路的存储路径必须是绝对路径**，任何依赖 cwd 的相对路径在双实例/独立 worker 形态下必炸。

---

## 11. 关键设计细节速查

- 不变式：I-1 编号唯一/格式（E30101/E30103）、I-2 WBS 格式、I-3 子父同计划（E30201）、I-4 深度 ≤8（E30202）、I-5 父不能是自身子孙（E30203，由 HierarchyValidator 判）、I-6 汇总不可改工期/时间（E30204）、I-7 里程碑工期恒 0 且区间零长（E30205）、I-12 终态改时间需 `confirmFinished`（E30208）。
- `Task` 常量：`NAME_MAX_LEN=200`；`sortNo ≥ 1`（E30211）；进度 0–100 且 DONE 必须 100；ASAP 不许多余日期。
- `TaskId` 格式 `^\d{6}$`，上限 `MAX_SEQ = 999_999`（已 `public` 供生成器复用），耗尽报 E30102。
- 排程：FS 正推，前置完成 + lag 取 max；负 lag 不产生负工期；锁定节点作基准；FNLT 只告警不前移；全图拓扑 <3ms，有环抛 E30301。
- 性能目标：5000/15000 建图 <5ms、闭包 <2ms；1000 任务甘特 <3s；导出 10 万行 ≤60s；首屏 ≤2s；可用性 99.9%、窗口 99.95%；RPO ≤15min、RTO ≤30min。
- 错误码零手抄：改错误码先改详细设计 §10.2，再跑 `scripts/gen_errorcode.py`。

---

## 12. 未决与风险

- **阻塞已解（2026-12-14）**：T-S0-01 环境审批已获批（单套开发环境、仅演示用途，不建双节点/高可用）；T-S0-02 仓库已转 public 并启用服务端保护（强制 PR、禁直推、`enforce_admins`）。**MinIO 不再列入计划**：上游归档停发（410），用 `LocalObjectStorage` 打通对象存储链路。Docker daemon 未运行，CI ddl-check 与 Testcontainers 用例暂以本地 PG 替代。
- 风险 R3：排程规则需真实案例回归集，双方签字；R6：系统单点需 Excel 导出兜底；AR-1 Canvas 维护成本；AR-4 公式列性能（≤10 列）；AR-7 双运行时运维面；AR-8 Qdrant 第二副本治理。
- 人力假设：后端 A（domain/排程/编号/WBS）、后端 B（接口/持久化/导入导出）、前端 1、测试 1、架构兼 0.5、PM 兼 0.3。

---

## 13. 决策记录（2026-12-14，用户拍板，7 项）

| # | 决策 | 对代码/流程的影响 |
| --- | --- | --- |
| 1 | **环境**：组织已签批，只有一套开发环境；目标是跑到可演示级别，后续当演示环境用，不建生产双节点/PG 高可用 | T-S0-01 勾选；S5-10「上线」按演示交付口径执行；压测只能出准环境基线报告 |
| 2 | **仓库**：本地工作区开发，远端 GitHub（`cl13918279087-code/Plan`），main/develop/feature 三分支 | T-S0-02 勾选；**仓库已转 public**（用户 21:37 授权）→ 服务端分支保护已生效（强制 PR、禁直推、禁强推）；本地 pre-push 钩子保留作为第二道防线 |
| 3 | **接口约定**：授权起草《四类接口约定确认单》，用户转给对接方 | 已交付 `07-实施计划/投产分时计划系统_外部接口约定确认单_V1.0.md` |
| 4 | **适配层**：允许按设计假设接口先写防腐层 + Mock + 契约测试，真实地址到位只换配置 | S5-01 可在无对接方情况下推进到「Mock 可跑 + 契约测试绿」 |
| 5 | **压测口径**：环境未就绪期间接受准环境单机基线报告 | T-S5-03 拆为「脚本+基线报告（准环境）」与「正式环境复测」两段，验收不卡后者 |
| 6 | **对象存储**：允许本地 brew 装 MinIO 替代 | **不执行**（用户 21:37 确认「装不上就暂不用」）：MinIO 上游已归档停止分发（dl.min.io 410）；复用 `LocalObjectStorage` 满足同一 `ObjectStorage` 端口，S5-01 只打通该链路，S3 适配等真实 endpoint |
| 7 | **排期**：重排压缩基线，修 `progress_check.py` 起始日，「尽快」原则 | W1=2026-12-07；S5 压到 W2–W6、S6 压到 W7；脚本 `start=date(2026,12,7)`、`TOTAL_WEEKS=7`（由 PHASES 推导）；M6 目标 2027-01-15 前后 |

**新基线的人日投放**：约 11 人日/周（沿用原 227 人日 / 20 周的投放强度），剩余 56 人日 → 5 周，不新增加班假设。

---

## 14. 紧凑重排（2026-12-16，用户「完成一项即开展下一项」指令）

> 权威文档：`07-实施计划/投产分时计划系统_紧凑重排实施计划_V1.0.md`。本节只记结论，细节看那份。

**问题**：原把剩余 8 项排成一条纯串行链（S5-01 回执 → S5-10 灰度 → S5-11 签字 → S6-01 观察 → S6-02 陪跑 → S6-03 收口 → S6-04 归档 → S6-05 复盘）。两处结构性浪费：前三环都等外部输入，我方节奏被对方邮件时间决定；S6 各项前置是「有结论」而非「有上线」，准备物本可今天做却被排到上线后。

**改法**：拆双轨。轨道 A = 我方交付（一天一项，等签字的日子不空转）；轨道 B = 需方动作（定时催办，卡死走降级路径，写清降级后失去什么）。S6-03/04/05 准备物前移到上线前，上线后只做增量与定稿；S6-01 值守与 S6-02 陪跑在观察期内并行。

**新日期**：M6 原 2027-01-15 → 冲刺 2026-12-24 / 兜底 2026-12-31；项目收口 2027-01-09。冲刺成立的前提只有一个——轨道 B 的 12-17（接口回执）、12-19（跨机主机）到位，一滑则整链顺延同样天数，不设缓冲吸收。

**明确不做**（沿用 12-14 决策）：双机高可用、MinIO、准生产性能重测、容器化部署。

**配套脚本改动**（`07-实施计划/progress_check.py`，已在 `eadf386`）：S6 起始周 7→2；`TOTAL_WEEKS` 改常量 6（S6 提前后 `max(PHASES)` 会算成 2 周）；任务正则接受 `[~]`——原先这种「已开工未完成」被静默丢弃，导致 T-S5-01 这类关键路径项从未出现在关键路径里。

**新增交付物**：`…_紧凑重排实施计划_V1.0.md`、`…_M6六项门禁证据包_V1.0.md`（六项门禁各一页 + 当场可复现命令与实测输出 + C-1~C-8 现状表）。提交 `eadf386`。

### 验收口径关键决策（2026-12-17）

- 业务方定调：**AC-07（自定义列）/ AC-13（基线对比）两项 P1 可选能力转二期，验收单记「条件通过」**。落地：验收单升 **V1.2**（新增 C-9/C-10，前端 153→196 例，代码基线拆为「门禁证据 `be14f41` + S6 前端增量 `974f385`→`d755386`」两层）、差距报告升 V1.1（补决策与四项落地）、台账 V1.11（L-31/L-32 结为已确认转二期）。提交 `9854c22`。
- 硬约束留档：**「条件通过」≠ 二期开发授权**，二期需单独立项与预算；C-8（磁盘 ≥30%）仍是硬上线条件。

**新风险 CR-1~CR-4**：签字集中一天，一人缺席即全线停（拆两批签：技术门禁 12-18 前、业务门禁 12-23 前）；灰度降级为「陪跑即灰度」后问题混在真实业务里（出 P1 立即中止陪跑）；观察期与陪跑重叠致定责不清（台账强制双标签：来源/阶段）；归档包在代码冻结前做会失效（标注 commit hash，收口日按最终 hash 重打）。

