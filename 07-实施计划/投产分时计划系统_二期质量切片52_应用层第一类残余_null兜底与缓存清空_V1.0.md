# 二期质量切片 52：应用层第一类残余——null 兜底与缓存清空（V1.0）

- 日期：2026-12-23
- 基线：切片 51（HEAD `f8ec2be`），1483 例，98.75%
- 范围：`TopoOrderCache#clear`、`TaskQueryService#toNode` 的 null 兜底、`GanttQueryService` 的
  `planTime == null` 映射与「计划不存在」分支
- 结果：**+6 例**（1489 例 0 失败 0 跳过），合计 **98.79%**（6475/6554）

## 一、本片目标与口径

切片 49 把 application 残余缺口分成三类，本片只做**第一类：判定错方向也不会报错**的三处：

1. **`TopoOrderCache#clear` 此前零覆盖**。它只给运维/测试用，但语义错了后果很重：
   清完缓存若还命中旧条目，改完依赖后重算会继续用旧拓扑序，算出的日期与依赖矛盾且不抛异常。
2. **`TaskQueryService#toNode` 的 null 兜底**：任务没排期（`planTime == null`）时，
   起止时间必须是 `null` 而不是被填成 1970；工期/单位缺失时给 0 与默认单位，不能把 null 漏给前端（会显示 NaN）。
3. **`GanttQueryService` 的 `planTime == null` 与「计划不存在」**：脏数据不该让甘特出 NPE，
   计划不存在要报 E20002 而不是拿空计划继续查。

口径：只补这三处；校验类、薄封装类分支不碰，不写凑覆盖率的假测试。

## 二、本片实际改动（只改测试）

| 文件 | 变化 | 钉住的分支 |
|---|---|---|
| `TopoOrderCacheTest` | 6 → **8 例（+2）** | ①`clear()` 后同版本号必须重算（`size()==0`、`contains==false`、loader 计数 2）；②`maxPlans < 1` 直接拒绝（0 容量缓存在运行期等于每取必算） |
| `TaskQueryServiceTest` | 10 → **12 例（+2）** | ①任务从未排期：`planStart/planFinish` 为 null、`durationMinutes==0`、单位为 `MINUTE`；②`TaskList.items` 为 null 归一到空列表 |
| `GanttQueryServiceTest` | 6 → **8 例（+2）** | ①计划不存在 → E20002；②窗口仓储返回无 `planTime` 的任务时，甘特条起止为 null、工期 0，不 NPE |

新增测试替身：`GanttQueryServiceTest` 里以匿名子类覆写 `findByPlanWindow`/`countByPlanWindow`，
构造「窗口内返回一条无 planTime 任务」的脏数据场景——真实仓储在 SQL/内存两层都会过滤 null，
只有替身能把这个防御分支走到。

## 三、不可达登记

- `TopoOrderCache:59-60`（`if (!eldest.hasNext()) return;`）：`while (entries.size() > maxPlans)` 且
  构造器强制 `maxPlans >= 1`，进入循环时 map 至少有一条，迭代器必有元素。**若将来允许 0 容量或改成
  非阻塞淘汰（先删后判空），此支变可达，须回来补测**。
- `TaskQueryService:100`（`wbsCode == null ? null`）：`Task` 构造与快照还原都要求 WbsCode，
  聚合根层面不存在 null。**若将来允许「草稿任务无编号」，此支变可达**。
- `TaskQueryService:104` / `GanttQueryService:98`（`duration == null ? 0`）：`Task` 的字段初始化与
  快照还原都把 null 归成 `Duration.zero()`，域内恒非 null。**若将来工期改为可空表示「未估」，两处
  都会变成真分支**。

## 四、遗留问题

- 本片未发现新的产品缺陷。
- L-80 / L-81 / L-82 三条仍待业务决策（队列 #53），决策前不动代码。
- 队列内已无其他 `TODO`；后续要么人工决策上述三条，要么按新证据补充切片。
