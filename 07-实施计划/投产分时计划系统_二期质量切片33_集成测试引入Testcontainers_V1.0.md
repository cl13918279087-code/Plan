# 投产分时计划系统 · 二期质量切片 33：集成测试引入 Testcontainers（T-S7-02）

- 文档版本：**V1.0**
- 编制/执行：Cework（受陈黎委托）
- 日期：2026-12-23
- 决策来源：陈黎 2026-12-23 08:25「集成测试要引 Testcontainers」
- 代码基线：切片 32 提交（已推送）

---

## 一、本片结论

集成测试从「依赖本机装了一个 PostgreSQL + Redis」改为**测试自己拉起容器**。
改动后 **93 个 IT 全绿、0 跳过**（此前 9 个因本机无 Redis 长期静默跳过），
infrastructure 行覆盖 **84.1%**（1177/1400）；单测 + 集成合计 **92.7%**（6066/6541）。

## 二、为什么要改（三条硬理由）

1. **仓储层的价值只在真库上成立。** `timestamptz` / `bigint[]` / 自增回填 /
   `version` 条件更新 / 部分唯一索引 / `ON CONFLICT` —— 换 H2 或内存库，测的是另一套方言，
   等于把这几类缺陷留给生产。
2. **「本机装没装库」不该决定「仓储层有没有被测」。** 原来 `skipITs` 默认 true、
   Redis 连不上就 `Assumptions.assumeTrue` 跳过。后果是 CI 上 9 个 Redis 用例**长期报 Green 却一个没跑**
   ——「没有测」看起来像「测过了」，这是最危险的一种假绿。
3. **版本一致。** 容器固定 `postgres:16-alpine`，开发机、CI、演示机跑的是同一个 16.x，
   不会出现「本地能过、构建机不过」。

## 三、交付内容

### 3.1 `PostgresTestSupport`（新建，infrastructure 测试支持）

- 首次调用时决定数据库来源：**显式 `-Dit.db.url` → 用它；否则起容器**；
- 两者都不可用时**明确失败并说明原因**，不再悄悄跳过；
- 容器只起一次，18 个 `*IT` 共用；每个类自己 `TRUNCATE ... RESTART IDENTITY CASCADE` 清场
  （重置自增很重要：大量断言依赖「首个插入 id=1」）；
- 提供 `migrate()` 统一跑 Flyway，避免新加测试类忘了建表跑出一堆假失败。

`18 个 IT` 的数据库常量全部改为从 support 取，行为不变、位置可变。

### 3.2 `RedisTestSupport`（新建）

同样的策略（容器优先、外部实例次之、都没有则失败）。`RedisEditLockStoreIT`(5) 与
`RedisPreviewStoreIT`(4) 去掉 `Assumptions` 跳过逻辑与 `redisReachable()` 探测方法——
容器保证可用，跳过就是自欺。

### 3.3 `cutplan-infrastructure/pom.xml`

- 加 `org.testcontainers:postgresql`、`org.testcontainers:junit-jupiter`（test 作用域，版本由父 pom 管理）；
- **`skipITs` 默认 `true → false`**：`mvn verify` 默认跑集成测试。没有 Docker 的环境用
  `-DskipITs=true`，或 `-Dit.db.url/-Dit.db.user/-Dit.db.password`、`-Dit.redis.host/-Dit.redis.port` 指向外部实例；
- 移除 `it.db.*` 的写死默认值与 `systemPropertyVariables`——否则容器永远被「外部库」分支短路。

## 四、实测结果

```
mvn -pl cutplan-infrastructure -am verify -DskipITs=false
[INFO] Tests run: 93, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

关键验证点：Flyway 日志显示连的是 `jdbc:postgresql://localhost:62520/cutplan_test`（随机映射端口，
即容器）、PostgreSQL **16.16**；Redis 两个 IT 各 4/5 例全部实际执行（此前 4+5 全跳过）。

| 模块 | 行覆盖 | 说明 |
|---|---|---|
| cutplan-domain | 99.5%（2485/2497） | 切片 32 收口 |
| cutplan-application | 87.7%（1481/1689） | 待切片 34 |
| cutplan-infrastructure | **84.1%（1177/1400）** | **含 IT 数据** |
| cutplan-adapter-web | 96.1%（757/788） | — |
| cutplan-adapter-job | 100%（63/63） | — |
| cutplan-bootstrap | 99.0%（103/104） | — |
| **合计** | **92.7%（6066/6541）** | 单测 + 集成 |

## 五、infrastructure 缺口盘点（223 行）

| 文件 | 缺口 | 处置 |
|---|---|---|
| `MyBatisFormulaColumnRepository` | 44/44（**零覆盖**） | 切片 34 补 IT |
| `FormulaColumnMapper` | 25/25（**零覆盖**） | 同上（随仓储一起驱动） |
| `MyBatisPlanListRepository` | 13/13（**零覆盖**） | 切片 34 补 IT |
| `MyBatisPatrolRepository` | 12/12（**零覆盖**） | 切片 34 补 IT |
| `PoiTemplateRenderer` | 19/203 | 模板渲染分支，切片 35 |
| `JsonHttpClient` | 12/52 | 需 HTTP 桩，切片 35 |
| `MyBatisTaskRepository` | 11/124 | 补未覆盖的查询分支 |
| `MappingConfigMapper` / `TaskIdMapper` / `BaselineMapper` 等 Mapper | 合计 32 | Mapper 接口本身无逻辑，跟着仓储 IT 走 |

**四个零覆盖仓储是下一片的第一优先级**：公式列、计划列表、巡检三个仓储至今没有任何测试，
而它们都在生产路径上（公式列决定导出列、计划列表决定首页、巡检决定告警）。

## 六、变更记录

| 版本 | 日期 | 变更 |
|---|---|---|
| V1.0 | 2026-12-23 | 首版：Testcontainers 落地，93 个 IT 全绿 0 跳过；infrastructure 84.1%，合计 92.7% |