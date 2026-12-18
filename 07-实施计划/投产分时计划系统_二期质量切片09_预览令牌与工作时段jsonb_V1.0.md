# 投产分时计划系统 · 二期质量切片 09：预览令牌存储与工作时段 jsonb（T-S7-01）

- 文档版本：**V1.0**
- 日期：2026-12-18
- 代码基线：切片 08 收口 `6a77f63`
- 结论：新增 **20 例**（两个类各 10 例），全量 **775 例 0 失败**；`cutplan-infrastructure` 行覆盖 **43.4% → 46.1%**（645/1400），全项目单测口径 **74.8% → 75.3%**（4915/6523）；`RedisPreviewStore` 缺口 **23 → 0**，`WorkPeriodListJsonTypeHandler` 缺口 **15 → 2**

---

## 一、为什么这两块先补

按切片 08 后的缺口分布，刨掉 A 类（MyBatis 薄封装）与 B 类（Row record），剩下的真实逻辑缺口里，这两块是**错了不报错、只出错数**的类型：

- `RedisPreviewStore`：预览令牌与撤销令牌都靠它。`take` 若不是原子的「取即删」，同一份变更会被提交两次；
- `WorkPeriodListJsonTypeHandler`：工作时段决定一天里哪几个小时能排活。读空了不会抛异常，只会把工期算少，而且算出的是「看起来合理」的数字。

两块都只有 60~90 行，一个测试类能说清，合为一片。

## 二、`RedisPreviewStoreTest`（10 例）

| 场景 | 断言要点 |
|---|---|
| put 基本行为 | 键 `scope:token`、值 JSON 含 `planId`/`changeCount`、TTL 原样交给 Redis |
| scope 隔离 | `preview:9001:tok` 与 `undo:9001:tok` 不是同一个键——撤销与重算的令牌不会互相顶掉 |
| put 前置校验 | null 载荷 / null TTL 当场 NPE 并点名参数，不写进无主令牌 |
| **take 走 GETDEL** | `getAndDelete` 调用 1 次、`get` 0 次。拆成 GET+DEL 就会重放 |
| take 缺令牌 | 返回 empty，不抛 |
| take 空白值 | `"   "` 当不存在（Redis 里可能有空占位键） |
| peek 只读 | `get` 1 次、`getAndDelete` 0 次，令牌仍可用 |
| 坏正文 | 截断 JSON → `IllegalStateException("预览反序列化失败")`，**不静默返回 empty**（静默会让用户以为预览过期，实际是数据坏了） |
| 不可序列化载荷 | 自引用 Map → `IllegalStateException("预览序列化失败")`，不让半个 JSON 写进 Redis |
| 时间格式 | 共享 mapper 输出 ISO 文本 `2026-12-18T10:00:00Z`，不是数字数组 |

**缺口清零**：原 23 行未覆盖（`put`/`take`/`peek`/`read`/`write` 全路径 + 两个异常分支）→ 0。

## 三、`WorkPeriodListJsonTypeHandlerTest`（10 例）

| 场景 | 断言要点 |
|---|---|
| 写入类型 | `setObject(i, json, Types.OTHER)`。用 `setString` PG 会判「column is of type jsonb but expression is of type character varying」 |
| JSON 键名 | `start`/`end`，带秒（`20:00:00`）——库里人眼可读，读回不必猜精度 |
| 顺序保持 | 多时段的先后不能乱，乱了工时会算成负数 |
| 空列表 | 写 `[]` 而不是 `null`（`null` 落进 jsonb 列会变 JSON null） |
| 三个读入口 | 列名 / 下标 / `CallableStatement` 结果一致 |
| null 列 | 读成**空列表**而非 null——上层直接 `for` 它 |
| 空白串 | 历史数据里的 `''` 也读成空列表 |
| 坏 JSON | 以 `ResultMapException` 上报，报文带原文片段，能定位是哪一行 |
| 违反业务约束 | `start 12:00 > end 09:00` 时根因保留 `BusinessException`，不被吞成 null |
| 多时段顺序 | 按库里顺序读出 |

### 3.1 实测暴露的两点认知（不是缺陷，但值得记）

1. **MyBatis 会把 `SQLException` 包成 `ResultMapException`**：测试若直接断言 `SQLException` 会失败。中间层（Repository → 应用服务）看到的是 `ResultMapException`，全局异常处理器按「数据访问失败」处理是合理的。
2. **业务异常被包进反序列化失败**：`parse()` 的 `catch (Exception)` 把 `WorkPeriod` 构造器抛的 `E20004` 一起兜住，转成 `SQLException("工作时段反序列化失败：" + json)`。**判断：保持现状**——库里出现非法时段属于数据损坏，报「反序列化失败 + 原文」比报「工作时段不合法」更能让运维定位；且 cause 链保留，排障不受影响。记入 **L-64**（观察项，不修）。

## 四、实测

| 项 | 切片 08 后 | 切片 09 后 |
|---|---|---|
| 全量单测 | 755 例 | **775 例，0 失败** |
| `cutplan-infrastructure` | 43.4%（608/1400） | **46.1%（645/1400）** |
| 全项目单测口径 | 74.8%（4878/6523） | **75.3%（4915/6523）** |
| `RedisPreviewStore` 缺口 | 23 行 | **0** |
| `WorkPeriodListJsonTypeHandler` 缺口 | 15 行 | **2**（`setNonNullParameter` 的 catch，需构造序列化失败，收益不足） |

## 五、下一步

1. **切片 10**：`JacksonBaselineSnapshotWriter`（20 行）+ `MyBatisMessageTable`（18 行）——前者是快照序列化，后者是 MQ 消息表，都能用替身测；
2. 之后剩 `PoiTemplateRenderer` 残余 18 行（多为不可达）与零散小类，收口后 `cutplan-infrastructure` 单测口径预计 48%~50%；
3. 收口后回主线：复核二期剩余功能项、「等外部」13 项推进条件。

## 六、变更记录

| 版本 | 日期 | 变更 |
|---|---|---|
| V1.0 | 2026-12-18 | 首版：预览令牌存储 + 工作时段 jsonb 共 20 例，infra 46.1%，两个类缺口分别清零 / 剩 2 行 |
